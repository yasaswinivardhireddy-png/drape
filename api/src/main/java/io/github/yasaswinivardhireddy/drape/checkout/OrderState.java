package io.github.yasaswinivardhireddy.drape.checkout;

import java.util.Set;

/** Lifecycle of an order. */
public enum OrderState {
    /** Row written, idempotency key claimed, stock not yet held. */
    CREATED,
    /** Stock held in Redis until {@code reserved_until}; waiting for payment. */
    RESERVED,
    /** Payment captured; stock is sold. */
    PAID,
    /** Sale recorded in the catalog. Terminal. */
    CONFIRMED,
    /** Out of stock or payment declined. Terminal. */
    CANCELLED,
    /** The hold timed out before payment. Terminal. */
    EXPIRED;

    public boolean terminal() {
        return this == CONFIRMED || this == CANCELLED || this == EXPIRED;
    }

    /** States whose units count as sold. */
    public static final Set<OrderState> SOLD = Set.of(PAID, CONFIRMED);
}
