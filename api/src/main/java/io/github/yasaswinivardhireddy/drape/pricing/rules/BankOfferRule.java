package io.github.yasaswinivardhireddy.drape.pricing.rules;

import io.github.yasaswinivardhireddy.drape.common.Money;
import io.github.yasaswinivardhireddy.drape.pricing.Adjustment;
import io.github.yasaswinivardhireddy.drape.pricing.PricingRequest;
import io.github.yasaswinivardhireddy.drape.pricing.PricingRule;
import io.github.yasaswinivardhireddy.drape.pricing.PricingState;
import io.github.yasaswinivardhireddy.drape.pricing.Stage;
import java.util.Optional;

/** Instant discount for paying with a given bank's card: a percentage of the amount charged, capped. */
public final class BankOfferRule implements PricingRule {

    private final String id;
    private final String bank;
    private final int percent;
    private final Money cap;
    private final Money minValue;

    public BankOfferRule(String id, String bank, int percent, Money cap, Money minValue) {
        if (percent <= 0 || percent > 100) {
            throw new IllegalArgumentException("percent out of range");
        }
        this.id = id;
        this.bank = bank;
        this.percent = percent;
        this.cap = cap;
        this.minValue = minValue;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public Stage stage() {
        return Stage.PAYMENT;
    }

    @Override
    public boolean isCandidate(PricingRequest request) {
        return request.paymentBank() != null && request.paymentBank().equalsIgnoreCase(bank);
    }

    @Override
    public Optional<Adjustment> evaluate(PricingRequest request, PricingState state) {
        if (!isCandidate(request) || !state.payable().isAtLeast(minValue)) {
            return Optional.empty();
        }
        Money off = state.payable().percent(percent).min(cap);
        return Optional.of(new Adjustment(id, Stage.PAYMENT, bank + " card offer", off));
    }
}
