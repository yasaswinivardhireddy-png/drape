package io.github.yasaswinivardhireddy.drape.pricing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Picks the best combination of discount rules for a cart.
 *
 * <p>Mandatory rules (the style discount) always apply. Every subset of the optional rules that are
 * candidates for this request and that respects exclusivity groups is run through a {@link PricingChain};
 * the winner is the lowest payable amount, then the fewest rules, then the lexicographically smallest list
 * of rule ids. The result therefore does not depend on the order rules were registered in. With at most
 * {@value #MAX_OPTIONAL_RULES} candidate rules this is at most 2^12 short chains per cart.
 */
public final class PricingEngine {

    static final int MAX_OPTIONAL_RULES = 12;

    private final List<PricingRule> mandatory;
    private final List<PricingRule> optional;

    public PricingEngine(List<PricingRule> rules) {
        Set<String> ids = new HashSet<>();
        for (PricingRule r : rules) {
            if (!ids.add(r.id())) {
                throw new IllegalArgumentException("duplicate rule id " + r.id());
            }
        }
        this.mandatory = rules.stream().filter(PricingRule::mandatory).sorted(PricingChain.ORDER).toList();
        this.optional = rules.stream().filter(r -> !r.mandatory()).sorted(PricingChain.ORDER).toList();
    }

    public PriceBreakdown price(PricingRequest request) {
        List<PricingRule> candidates = optional.stream().filter(r -> r.isCandidate(request)).toList();
        if (candidates.size() > MAX_OPTIONAL_RULES) {
            throw new IllegalStateException("too many applicable offers: " + candidates.size());
        }
        Candidate best = null;
        for (int mask = 0; mask < (1 << candidates.size()); mask++) {
            List<PricingRule> chosen = pick(candidates, mask);
            if (!exclusive(chosen)) {
                continue;
            }
            List<PricingRule> all = new ArrayList<>(mandatory);
            all.addAll(chosen);
            Optional<PricingState> out = new PricingChain(all).run(request);
            if (out.isPresent()) {
                Candidate c = new Candidate(out.get(), chosen);
                if (best == null || BETTER.compare(c, best) < 0) {
                    best = c;
                }
            }
        }
        // the empty selection always succeeds, so best is never null
        PricingState s = best.state();
        return new PriceBreakdown(s.mrpTotal(), s.payable(), s.adjustments());
    }

    private static List<PricingRule> pick(List<PricingRule> rules, int mask) {
        List<PricingRule> out = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            if ((mask & (1 << i)) != 0) {
                out.add(rules.get(i));
            }
        }
        return out;
    }

    static boolean exclusive(List<PricingRule> rules) {
        Set<String> groups = new HashSet<>();
        for (PricingRule r : rules) {
            if (r.exclusivityGroup() != null && !groups.add(r.exclusivityGroup())) {
                return false;
            }
        }
        return true;
    }

    private record Candidate(PricingState state, List<PricingRule> rules) {
        String key() {
            return rules.stream().map(PricingRule::id).sorted().collect(Collectors.joining(","));
        }
    }

    private static final Comparator<Candidate> BETTER = Comparator
            .comparing((Candidate c) -> c.state().payable())
            .thenComparingInt(c -> c.rules().size())
            .thenComparing(Candidate::key);
}
