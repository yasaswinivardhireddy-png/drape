package io.github.yasaswinivardhireddy.drape.checkout.payment;

import io.github.yasaswinivardhireddy.drape.common.Money;

/**
 * A payment provider. Implementations must be idempotent by {@code idempotencyKey}: charging the same key
 * twice returns the first result and never captures money twice.
 */
public interface PaymentGateway {

    PaymentResult charge(String idempotencyKey, Money amount, String token);

    /** Returns a captured payment (used when the order expired while the payment was being captured). */
    void refund(String idempotencyKey);

    record PaymentResult(Status status, String reference, String message) {
        public enum Status { APPROVED, DECLINED, PENDING }
    }
}
