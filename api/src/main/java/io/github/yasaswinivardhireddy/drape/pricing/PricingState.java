package io.github.yasaswinivardhireddy.drape.pricing;

import io.github.yasaswinivardhireddy.drape.common.Money;
import java.util.ArrayList;
import java.util.List;

/** Immutable running total passed along the rule chain. Starts at the cart's MRP total. */
public final class PricingState {

    private final Money mrpTotal;
    private final Money payable;
    private final List<Adjustment> adjustments;

    private PricingState(Money mrpTotal, Money payable, List<Adjustment> adjustments) {
        this.mrpTotal = mrpTotal;
        this.payable = payable;
        this.adjustments = List.copyOf(adjustments);
    }

    public static PricingState start(PricingRequest request) {
        Money mrp = request.items().stream().map(CartItem::mrpTotal).reduce(Money.ZERO, Money::plus);
        return new PricingState(mrp, mrp, List.of());
    }

    /** Applies a discount; the payable amount never goes below zero, and never by more than what is left. */
    public PricingState apply(Adjustment a) {
        Money granted = a.amount().min(payable);
        List<Adjustment> next = new ArrayList<>(adjustments);
        next.add(new Adjustment(a.ruleId(), a.stage(), a.description(), granted));
        return new PricingState(mrpTotal, payable.minusFloorZero(granted), next);
    }

    public Money mrpTotal() {
        return mrpTotal;
    }

    public Money payable() {
        return payable;
    }

    public List<Adjustment> adjustments() {
        return adjustments;
    }
}
