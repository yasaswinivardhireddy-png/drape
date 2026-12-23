package io.github.yasaswinivardhireddy.drape.pricing;

import io.github.yasaswinivardhireddy.drape.common.Money;
import java.util.List;

/** The priced cart: what was charged and why. */
public record PriceBreakdown(Money mrpTotal, Money payable, List<Adjustment> adjustments) {

    public Money savings() {
        return mrpTotal.minusFloorZero(payable);
    }

    public List<String> appliedRules() {
        return adjustments.stream().map(Adjustment::ruleId).toList();
    }
}
