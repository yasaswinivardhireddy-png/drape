package io.github.yasaswinivardhireddy.drape.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.yasaswinivardhireddy.drape.catalog.CatalogService;
import io.github.yasaswinivardhireddy.drape.checkout.OrderStateMachine.Event;
import io.github.yasaswinivardhireddy.drape.checkout.payment.PaymentGateway;
import io.github.yasaswinivardhireddy.drape.checkout.payment.PaymentGateway.PaymentResult;
import io.github.yasaswinivardhireddy.drape.common.ApiException;
import io.github.yasaswinivardhireddy.drape.common.Money;
import io.github.yasaswinivardhireddy.drape.inventory.StockReservations;
import io.github.yasaswinivardhireddy.drape.inventory.StockReservations.ReserveOutcome;
import io.github.yasaswinivardhireddy.drape.pricing.CartItem;
import io.github.yasaswinivardhireddy.drape.pricing.CartPricer;
import io.github.yasaswinivardhireddy.drape.pricing.PriceBreakdown;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** Checkout orchestration with every collaborator mocked: which side effects happen on which path. */
class CheckoutServiceTest {

    static final Instant NOW = Instant.parse("2025-01-01T10:00:00Z");
    static final long ORDER = 42;

    CheckoutRateLimiter limiter = mock(CheckoutRateLimiter.class);
    OrderRepository orders = mock(OrderRepository.class);
    CartPricer pricer = mock(CartPricer.class);
    StockReservations reservations = mock(StockReservations.class);
    PaymentGateway payments = mock(PaymentGateway.class);
    CatalogService catalog = mock(CatalogService.class);
    TransactionTemplate tx = mock(TransactionTemplate.class);
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    CheckoutService service;

    CheckoutRequest request = new CheckoutRequest(List.of(new CheckoutRequest.Line("S1-BLACK-M", 2)), null,
            new CheckoutRequest.Payment(null, "tok_ok"));
    OrderView view = new OrderView(ORDER, "u1", OrderState.CONFIRMED, List.of(), 0L, 0L, List.of(), null, null, NOW);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        service = new CheckoutService(limiter, orders, pricer, reservations, payments, catalog, tx,
                Clock.fixed(NOW, ZoneOffset.UTC), meters, Duration.ofMinutes(5), 10, 5);
        when(limiter.tryAcquire(anyString())).thenReturn(true);
        CartItem item = new CartItem("S1-BLACK-M", 1, "B", "Jeans", Money.ofRupees(2000), Money.ofRupees(1000), 2);
        when(pricer.price(anyMap(), isNull(), isNull())).thenReturn(new CartPricer.Priced(List.of(item),
                new PriceBreakdown(Money.ofRupees(4000), Money.ofRupees(2000), List.of())));
        when(orders.findByKey("u1", "k1")).thenReturn(Optional.empty());
        when(orders.insertIfAbsent(eq("u1"), eq("k1"), anyString())).thenReturn(Optional.of(ORDER));
        when(orders.find(ORDER)).thenReturn(Optional.of(view));
        when(orders.transition(anyLong(), any(), any(), any())).thenReturn(true);
        when(reservations.reserve(eq(ORDER), anyMap(), any()))
                .thenReturn(new ReserveOutcome(ReserveOutcome.Status.RESERVED, null));
        doAnswer(inv -> {
            ((Consumer<TransactionStatus>) inv.getArgument(0)).accept(null);
            return null;
        }).when(tx).executeWithoutResult(any());
    }

    private void payment(PaymentResult.Status status) {
        when(payments.charge(eq("order-" + ORDER), any(), eq("tok_ok")))
                .thenReturn(new PaymentResult(status, null, null));
    }

    @Test
    void happyPathHoldsStockChargesAndConfirms() {
        payment(PaymentResult.Status.APPROVED);
        CheckoutService.Result r = service.checkout("u1", "k1", request);
        assertThat(r.status()).isEqualTo(HttpStatus.CREATED);
        assertThat(r.replayed()).isFalse();
        verify(reservations).reserve(ORDER, Map.of("S1-BLACK-M", 2), NOW.plus(Duration.ofMinutes(5)));
        verify(orders).transition(ORDER, OrderState.CREATED, Event.RESERVE, null);
        verify(payments).charge("order-" + ORDER, Money.ofRupees(2000), "tok_ok");
        verify(orders).transition(ORDER, OrderState.RESERVED, Event.PAY, null);
        verify(orders).transition(ORDER, OrderState.PAID, Event.CONFIRM, null);
        verify(catalog).recordSale(Map.of("S1-BLACK-M", 2));
        verify(reservations).commit(ORDER);
        verify(reservations, never()).release(anyLong());
    }

    @Test
    void outOfStockCancelsWithoutCharging() {
        when(reservations.reserve(eq(ORDER), anyMap(), any()))
                .thenReturn(new ReserveOutcome(ReserveOutcome.Status.INSUFFICIENT, "S1-BLACK-M"));
        CheckoutService.Result r = service.checkout("u1", "k1", request);
        assertThat(r.status()).isEqualTo(HttpStatus.CONFLICT);
        verify(orders).transition(ORDER, OrderState.CREATED, Event.CANCEL, "out_of_stock:S1-BLACK-M");
        verify(payments, never()).charge(any(), any(), any());
    }

    @Test
    void declinedPaymentCancelsAndReleasesTheHold() {
        payment(PaymentResult.Status.DECLINED);
        CheckoutService.Result r = service.checkout("u1", "k1", request);
        assertThat(r.status()).isEqualTo(HttpStatus.PAYMENT_REQUIRED);
        verify(orders).transition(ORDER, OrderState.RESERVED, Event.CANCEL, "payment_declined");
        verify(reservations).release(ORDER);
        verify(catalog, never()).recordSale(any());
    }

    @Test
    void pendingPaymentKeepsTheHoldForTheSweeper() {
        payment(PaymentResult.Status.PENDING);
        CheckoutService.Result r = service.checkout("u1", "k1", request);
        assertThat(r.status()).isEqualTo(HttpStatus.ACCEPTED);
        verify(reservations, never()).release(anyLong());
        verify(reservations, never()).commit(anyLong());
    }

    @Test
    void holdExpiredBeforeCaptureRefunds() {
        payment(PaymentResult.Status.APPROVED);
        when(orders.transition(ORDER, OrderState.RESERVED, Event.PAY, null)).thenReturn(false);
        CheckoutService.Result r = service.checkout("u1", "k1", request);
        assertThat(r.status()).isEqualTo(HttpStatus.CONFLICT);
        verify(payments).refund("order-" + ORDER);
        verify(catalog, never()).recordSale(any());
    }

    @Test
    void sweeperWinningTheRaceToReserveReturnsTheStock() {
        when(orders.transition(ORDER, OrderState.CREATED, Event.RESERVE, null)).thenReturn(false);
        CheckoutService.Result r = service.checkout("u1", "k1", request);
        assertThat(r.status()).isEqualTo(HttpStatus.CONFLICT);
        verify(reservations).release(ORDER);
        verify(payments, never()).charge(any(), any(), any());
    }

    @Test
    void retryWithSameKeyAndCartReplaysWithoutSideEffects() {
        String hash = new CartValidator(10, 5).validate(request).hash();
        when(orders.findByKey("u1", "k1")).thenReturn(Optional.of(new OrderRepository.KeyedOrder(ORDER, hash)));
        CheckoutService.Result r = service.checkout("u1", "k1", request);
        assertThat(r.status()).isEqualTo(HttpStatus.OK);
        assertThat(r.replayed()).isTrue();
        assertThat(r.order()).isSameAs(view);
        verify(orders, never()).insertIfAbsent(any(), any(), any());
        verify(reservations, never()).reserve(anyLong(), anyMap(), any());
        verify(limiter, never()).tryAcquire(any());
    }

    @Test
    void sameKeyWithDifferentCartIsRejected() {
        when(orders.findByKey("u1", "k1")).thenReturn(Optional.of(new OrderRepository.KeyedOrder(ORDER, "other")));
        assertThatThrownBy(() -> service.checkout("u1", "k1", request)).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).status()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
    }

    @Test
    void losingTheInsertRaceReplaysTheWinner() {
        String hash = new CartValidator(10, 5).validate(request).hash();
        when(orders.insertIfAbsent(eq("u1"), eq("k1"), anyString())).thenReturn(Optional.empty());
        when(orders.findByKey("u1", "k1")).thenReturn(Optional.empty(),
                Optional.of(new OrderRepository.KeyedOrder(ORDER, hash)));
        CheckoutService.Result r = service.checkout("u1", "k1", request);
        assertThat(r.replayed()).isTrue();
        verify(reservations, never()).reserve(anyLong(), anyMap(), any());
    }

    @Test
    void rateLimitedBeforeAnyWrite() {
        when(limiter.tryAcquire("u1")).thenReturn(false);
        assertThatThrownBy(() -> service.checkout("u1", "k1", request)).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        verify(orders, never()).insertIfAbsent(any(), any(), any());
    }

    @Test
    void idempotencyKeyIsRequired() {
        assertThatThrownBy(() -> service.checkout("u1", " ", request)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.checkout("u1", "x".repeat(101), request)).isInstanceOf(ApiException.class);
    }

    @Test
    void confirmFailureLeavesOrderPaidAndStillCommitsHold() {
        payment(PaymentResult.Status.APPROVED);
        doAnswer(inv -> {
            throw new IllegalStateException("db down");
        }).when(catalog).recordSale(any());
        CheckoutService.Result r = service.checkout("u1", "k1", request);
        assertThat(r.status()).isEqualTo(HttpStatus.CREATED);
        verify(reservations).commit(ORDER);
    }

    @Test
    void outcomesAreCounted() {
        payment(PaymentResult.Status.APPROVED);
        service.checkout("u1", "k1", request);
        assertThat(meters.counter("drape.checkout", "outcome", "confirmed").count()).isEqualTo(1.0);
    }
}
