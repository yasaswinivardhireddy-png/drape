package io.github.yasaswinivardhireddy.drape.pricing;

import java.util.Optional;

/**
 * A discount strategy. Rules are stateless; the engine decides which ones to combine and runs them in
 * {@link Stage} order through a {@link PricingChain}.
 */
public interface PricingRule {

    /** Stable id; also the final tie-breaker between equally good combinations. */
    String id();

    Stage stage();

    /** Rules in the same non-null group are mutually exclusive (for example: a coupon or a bundle offer). */
    default String exclusivityGroup() {
        return null;
    }

    /** Mandatory rules always run and may grant nothing; optional rules are chosen by the engine. */
    default boolean mandatory() {
        return false;
    }

    /** Cheap pre-check on the request alone (coupon code entered, bank matches), before any combination. */
    default boolean isCandidate(PricingRequest request) {
        return true;
    }

    /** The discount this rule grants on {@code state}, or empty if it does not apply at this point. */
    Optional<Adjustment> evaluate(PricingRequest request, PricingState state);
}
