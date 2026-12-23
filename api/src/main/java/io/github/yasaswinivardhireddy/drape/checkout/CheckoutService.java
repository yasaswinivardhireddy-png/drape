package io.github.yasaswinivardhireddy.drape.checkout;

import io.github.yasaswinivardhireddy.drape.catalog.CatalogService;
import io.github.yasaswinivardhireddy.drape.checkout.OrderStateMachine.Event;
import io.github.yasaswinivardhireddy.drape.checkout.payment.PaymentGateway;
import io.github.yasaswinivardhireddy.drape.checkout.payment.PaymentGateway.PaymentResult;
import io.github.yasaswinivardhireddy.drape.common.ApiException;
import io.github.yasaswinivardhireddy.drape.inventory.StockReservations;
import io.github.yasaswinivardhireddy.drape.pricing.CartItem;
import io.github.yasaswinivardhireddy.drape.pricing.CartPricer;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Flash-sale checkout.
 *
 * <ol>
 *   <li>Validate the cart and apply the per-user rate limit.</li>
 *   <li>Claim the idempotency key by inserting the order (unique on user and key). A retry with the same key
 *       gets the existing order back; the same key with a different cart is rejected.</li>
 *   <li>Price the cart, then hold stock for every line in one Redis Lua call (all lines or none).</li>
 *   <li>Charge the payment (idempotent by order id). Approved: PAID, then CONFIRMED with the sale recorded in
 *       the catalog. Declined: CANCELLED and the hold released. Pending: the order stays RESERVED and the
 *       sweeper releases the hold when it expires.</li>
 * </ol>
 */
@Service
public class CheckoutService {

    private static final Logger log = LoggerFactory.getLogger(CheckoutService.class);

    private final CartValidator validator;
    private final CheckoutRateLimiter rateLimiter;
    private final OrderRepository orders;
    private final CartPricer pricer;
    private final StockReservations reservations;
    private final PaymentGateway payments;
    private final CatalogService catalog;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Duration holdTtl;
    private final MeterRegistry meters;

    public CheckoutService(CheckoutRateLimiter rateLimiter, OrderRepository orders, CartPricer pricer,
                           StockReservations reservations, PaymentGateway payments, CatalogService catalog,
                           TransactionTemplate tx, Clock clock, MeterRegistry meters,
                           @Value("${drape.checkout.reservation-ttl:5m}") Duration holdTtl,
                           @Value("${drape.checkout.max-lines:10}") int maxLines,
                           @Value("${drape.checkout.max-qty-per-line:5}") int maxQty) {
        this.validator = new CartValidator(maxLines, maxQty);
        this.rateLimiter = rateLimiter;
        this.orders = orders;
        this.pricer = pricer;
        this.reservations = reservations;
        this.payments = payments;
        this.catalog = catalog;
        this.tx = tx;
        this.clock = clock;
        this.holdTtl = holdTtl;
        this.meters = meters;
    }

    public Result checkout(String userId, String idempotencyKey, CheckoutRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 100) {
            throw ApiException.badRequest("invalid_idempotency_key", "Idempotency-Key must be 1-100 characters");
        }
        CartValidator.ValidCart cart = validator.validate(request);
        String hash = cart.hash();

        var existing = orders.findByKey(userId, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), hash);
        }
        if (!rateLimiter.tryAcquire(userId)) {
            count("rate_limited");
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate_limited", "too many checkout attempts");
        }
        CartPricer.Priced priced = pricer.price(cart.lines(), cart.couponCode(), cart.bank());
        var created = orders.insertIfAbsent(userId, idempotencyKey, hash);
        if (created.isEmpty()) {
            // a concurrent request with the same key won the insert
            return replay(orders.findByKey(userId, idempotencyKey).orElseThrow(), hash);
        }
        long orderId = created.get();
        orders.savePricing(orderId, lines(priced.items()), priced.breakdown());

        Instant deadline = clock.instant().plus(holdTtl);
        StockReservations.ReserveOutcome hold = reservations.reserve(orderId, cart.lines(), deadline);
        if (!hold.ok()) {
            orders.transition(orderId, OrderState.CREATED, Event.CANCEL, "out_of_stock:" + hold.shortSku());
            return done(orderId, HttpStatus.CONFLICT, "out_of_stock");
        }
        orders.setReservedUntil(orderId, deadline);
        if (!orders.transition(orderId, OrderState.CREATED, Event.RESERVE, null)) {
            // the sweeper expired the order while we were holding stock; give the stock back
            reservations.release(orderId);
            return done(orderId, HttpStatus.CONFLICT, "expired");
        }

        PaymentResult pay = payments.charge("order-" + orderId, priced.breakdown().payable(), cart.paymentToken());
        switch (pay.status()) {
            case DECLINED -> {
                if (orders.transition(orderId, OrderState.RESERVED, Event.CANCEL, "payment_declined")) {
                    reservations.release(orderId);
                }
                return done(orderId, HttpStatus.PAYMENT_REQUIRED, "declined");
            }
            case PENDING -> {
                return done(orderId, HttpStatus.ACCEPTED, "payment_pending");
            }
            case APPROVED -> {
                return confirm(orderId, cart.lines());
            }
            default -> throw new IllegalStateException("unknown payment status " + pay.status());
        }
    }

    private Result confirm(long orderId, Map<String, Integer> lines) {
        if (!orders.transition(orderId, OrderState.RESERVED, Event.PAY, null)) {
            // the hold expired between reserving and capturing: the units may already be resold
            payments.refund("order-" + orderId);
            return done(orderId, HttpStatus.CONFLICT, "expired");
        }
        try {
            tx.executeWithoutResult(s -> {
                if (!orders.transition(orderId, OrderState.PAID, Event.CONFIRM, null)) {
                    throw new IllegalStateException("order " + orderId + " left PAID unexpectedly");
                }
                catalog.recordSale(lines);
            });
        } catch (RuntimeException e) {
            // stays PAID (still counted as sold); the sweeper commits the hold
            log.error("order {} paid but not confirmed: {}", orderId, e.toString());
        }
        reservations.commit(orderId);
        return done(orderId, HttpStatus.CREATED, "confirmed");
    }

    private Result replay(OrderRepository.KeyedOrder existing, String hash) {
        if (!existing.requestHash().equals(hash)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "idempotency_key_reused",
                    "this Idempotency-Key was used for a different cart");
        }
        count("replayed");
        return new Result(orders.find(existing.id()).orElseThrow(), HttpStatus.OK, true);
    }

    private Result done(long orderId, HttpStatus status, String outcome) {
        count(outcome);
        return new Result(orders.find(orderId).orElseThrow(), status, false);
    }

    private void count(String outcome) {
        meters.counter("drape.checkout", "outcome", outcome).increment();
    }

    private static List<OrderView.Line> lines(List<CartItem> items) {
        Map<String, OrderView.Line> out = new LinkedHashMap<>();
        for (CartItem i : items) {
            out.put(i.skuId(), new OrderView.Line(i.skuId(), i.qty(), i.unitPrice().paise()));
        }
        return List.copyOf(out.values());
    }

    public record Result(OrderView order, HttpStatus status, boolean replayed) {
    }
}
