package io.github.yasaswinivardhireddy.drape.pricing.rules;

import io.github.yasaswinivardhireddy.drape.common.Money;
import io.github.yasaswinivardhireddy.drape.pricing.Adjustment;
import io.github.yasaswinivardhireddy.drape.pricing.PricingRequest;
import io.github.yasaswinivardhireddy.drape.pricing.PricingRule;
import io.github.yasaswinivardhireddy.drape.pricing.PricingState;
import io.github.yasaswinivardhireddy.drape.pricing.Stage;
import java.util.Optional;

/**
 * A coupon code: either a flat amount or a percentage (with an optional cap), on the cart value after item
 * discounts, if that value meets the coupon's minimum.
 */
public final class CouponRule implements PricingRule {

    private final String code;
    private final Money flatOff;
    private final int percent;
    private final Money maxDiscount;
    private final Money minCartValue;
    private final String group;

    private CouponRule(String code, Money flatOff, int percent, Money maxDiscount, Money minCartValue, String group) {
        this.code = code;
        this.flatOff = flatOff;
        this.percent = percent;
        this.maxDiscount = maxDiscount;
        this.minCartValue = minCartValue;
        this.group = group;
    }

    public static CouponRule flat(String code, Money off, Money minCartValue, String group) {
        return new CouponRule(code, off, 0, null, minCartValue, group);
    }

    /** @param maxDiscount cap, or null for none */
    public static CouponRule percent(String code, int percent, Money maxDiscount, Money minCartValue, String group) {
        if (percent <= 0 || percent > 100) {
            throw new IllegalArgumentException("percent out of range");
        }
        return new CouponRule(code, Money.ZERO, percent, maxDiscount, minCartValue, group);
    }

    @Override
    public String id() {
        return "coupon:" + code;
    }

    @Override
    public Stage stage() {
        return Stage.COUPON;
    }

    @Override
    public String exclusivityGroup() {
        return group;
    }

    @Override
    public boolean isCandidate(PricingRequest request) {
        return request.couponCode() != null && request.couponCode().equalsIgnoreCase(code);
    }

    @Override
    public Optional<Adjustment> evaluate(PricingRequest request, PricingState state) {
        if (!isCandidate(request) || !state.payable().isAtLeast(minCartValue)) {
            return Optional.empty();
        }
        Money off = percent > 0 ? state.payable().percent(percent) : flatOff;
        if (maxDiscount != null) {
            off = off.min(maxDiscount);
        }
        return Optional.of(new Adjustment(id(), Stage.COUPON, "coupon " + code, off));
    }
}
