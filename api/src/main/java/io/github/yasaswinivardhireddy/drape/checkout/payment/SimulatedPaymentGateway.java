package io.github.yasaswinivardhireddy.drape.checkout.payment;

import io.github.yasaswinivardhireddy.drape.common.Money;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * In-process payment provider for development and load tests. Keeps a ledger keyed by idempotency key, so a
 * double charge would be visible in {@link #stats()}.
 *
 * <p>Tokens: {@code tok_decline...} is declined, {@code tok_abandon...} stays pending (the shopper never
 * finishes paying, so the hold must expire), anything else is approved, except for a configurable random
 * decline rate.
 */
@Component
public class SimulatedPaymentGateway implements PaymentGateway {

    private final Map<String, CompletableFuture<PaymentResult>> ledger = new ConcurrentHashMap<>();
    private final Map<String, Long> amounts = new ConcurrentHashMap<>();
    private final AtomicLong captures = new AtomicLong();
    private final AtomicLong refunds = new AtomicLong();
    private final AtomicLong calls = new AtomicLong();
    private final double declineRate;
    private final Duration latency;

    public SimulatedPaymentGateway(@Value("${drape.payments.decline-rate:0}") double declineRate,
                                   @Value("${drape.payments.latency:0ms}") Duration latency) {
        this.declineRate = declineRate;
        this.latency = latency;
    }

    @Override
    public PaymentResult charge(String idempotencyKey, Money amount, String token) {
        calls.incrementAndGet();
        // claim the key first and decide outside any lock (no virtual-thread pinning while "calling" the bank)
        CompletableFuture<PaymentResult> mine = new CompletableFuture<>();
        CompletableFuture<PaymentResult> first = ledger.putIfAbsent(idempotencyKey, mine);
        if (first != null) {
            return first.join();
        }
        sleep();
        PaymentResult r;
        if (token.startsWith("tok_decline") || ThreadLocalRandom.current().nextDouble() < declineRate) {
            r = new PaymentResult(PaymentResult.Status.DECLINED, null, "card declined");
        } else if (token.startsWith("tok_abandon")) {
            r = new PaymentResult(PaymentResult.Status.PENDING, null, "awaiting customer authentication");
        } else {
            captures.incrementAndGet();
            amounts.put(idempotencyKey, amount.paise());
            r = new PaymentResult(PaymentResult.Status.APPROVED, "pay_" + UUID.randomUUID(), "captured");
        }
        mine.complete(r);
        return r;
    }

    @Override
    public void refund(String idempotencyKey) {
        if (amounts.remove(idempotencyKey) != null) {
            refunds.incrementAndGet();
        }
    }

    public Stats stats() {
        return new Stats(calls.get(), ledger.size(), captures.get(), refunds.get(),
                amounts.values().stream().mapToLong(Long::longValue).sum());
    }

    private void sleep() {
        if (!latency.isZero()) {
            try {
                Thread.sleep(latency);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * @param calls      charge calls received (including retries)
     * @param keys       distinct idempotency keys seen
     * @param captures   payments captured; a double charge would make this exceed paid orders
     * @param refunds    captures returned
     * @param netPaise   money held after refunds
     */
    public record Stats(long calls, long keys, long captures, long refunds, long netPaise) {
    }
}
