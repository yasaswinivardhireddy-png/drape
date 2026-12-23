package io.github.yasaswinivardhireddy.drape.pricing.rules;

import io.github.yasaswinivardhireddy.drape.common.Money;
import io.github.yasaswinivardhireddy.drape.pricing.Adjustment;
import io.github.yasaswinivardhireddy.drape.pricing.CartItem;
import io.github.yasaswinivardhireddy.drape.pricing.PricingRequest;
import io.github.yasaswinivardhireddy.drape.pricing.PricingRule;
import io.github.yasaswinivardhireddy.drape.pricing.PricingState;
import io.github.yasaswinivardhireddy.drape.pricing.Stage;
import java.util.Optional;

/** MRP to selling price: the discount each style is listed at. Always applies. */
public final class StyleDiscountRule implements PricingRule {

    public static final String ID = "style-discount";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Stage stage() {
        return Stage.STYLE;
    }

    @Override
    public boolean mandatory() {
        return true;
    }

    @Override
    public Optional<Adjustment> evaluate(PricingRequest request, PricingState state) {
        Money off = Money.ZERO;
        for (CartItem i : request.items()) {
            off = off.plus(i.mrpTotal().minusFloorZero(i.total()));
        }
        return off.isZero() ? Optional.empty() : Optional.of(new Adjustment(ID, Stage.STYLE, "listed discount", off));
    }
}
