package io.github.yasaswinivardhireddy.drape.pricing;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Chain of responsibility over a chosen set of rules: each rule, in stage order, sees the state the previous
 * ones produced. A combination is invalid if one of its optional rules does not apply at its turn (for
 * example a coupon whose minimum cart value is no longer met after a bundle discount).
 */
public final class PricingChain {

    static final Comparator<PricingRule> ORDER =
            Comparator.comparing(PricingRule::stage).thenComparing(PricingRule::id);

    private final List<PricingRule> rules;

    public PricingChain(List<PricingRule> rules) {
        this.rules = rules.stream().sorted(ORDER).toList();
    }

    public Optional<PricingState> run(PricingRequest request) {
        PricingState state = PricingState.start(request);
        for (PricingRule rule : rules) {
            Optional<Adjustment> a = rule.evaluate(request, state);
            if (a.isPresent() && !a.get().amount().isZero()) {
                state = state.apply(a.get());
            } else if (!rule.mandatory()) {
                return Optional.empty();
            }
        }
        return Optional.of(state);
    }

    public List<PricingRule> rules() {
        return rules;
    }
}
