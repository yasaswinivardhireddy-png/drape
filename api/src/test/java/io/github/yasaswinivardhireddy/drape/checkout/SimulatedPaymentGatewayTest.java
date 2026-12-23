package io.github.yasaswinivardhireddy.drape.checkout;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.yasaswinivardhireddy.drape.checkout.payment.PaymentGateway.PaymentResult;
import io.github.yasaswinivardhireddy.drape.checkout.payment.SimulatedPaymentGateway;
import io.github.yasaswinivardhireddy.drape.common.Money;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class SimulatedPaymentGatewayTest {

    @Test
    void sameKeyIsChargedOnceEvenConcurrently() throws Exception {
        SimulatedPaymentGateway g = new SimulatedPaymentGateway(0, Duration.ofMillis(20));
        List<Callable<PaymentResult>> calls = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            calls.add(() -> g.charge("order-1", Money.ofRupees(100), "tok_ok"));
        }
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<String> refs = new ArrayList<>();
            for (Future<PaymentResult> f : pool.invokeAll(calls)) {
                refs.add(f.get().reference());
            }
            assertThat(refs).allMatch(r -> r.equals(refs.getFirst()));
        }
        assertThat(g.stats().captures()).isEqualTo(1);
        assertThat(g.stats().calls()).isEqualTo(50);
        assertThat(g.stats().netPaise()).isEqualTo(10_000);
    }

    @Test
    void tokensSelectOutcome() {
        SimulatedPaymentGateway g = new SimulatedPaymentGateway(0, Duration.ZERO);
        assertThat(g.charge("a", Money.ofRupees(1), "tok_decline_1").status()).isEqualTo(PaymentResult.Status.DECLINED);
        assertThat(g.charge("b", Money.ofRupees(1), "tok_abandon_1").status()).isEqualTo(PaymentResult.Status.PENDING);
        assertThat(g.charge("c", Money.ofRupees(1), "tok_ok").status()).isEqualTo(PaymentResult.Status.APPROVED);
        assertThat(g.stats().captures()).isEqualTo(1);
    }

    @Test
    void refundIsIdempotent() {
        SimulatedPaymentGateway g = new SimulatedPaymentGateway(0, Duration.ZERO);
        g.charge("a", Money.ofRupees(5), "tok_ok");
        g.refund("a");
        g.refund("a");
        g.refund("never-charged");
        assertThat(g.stats().refunds()).isEqualTo(1);
        assertThat(g.stats().netPaise()).isZero();
    }
}
