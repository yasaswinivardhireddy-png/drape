package io.github.yasaswinivardhireddy.drape.pricing.rules;

import io.github.yasaswinivardhireddy.drape.common.Money;
import io.github.yasaswinivardhireddy.drape.pricing.Adjustment;
import io.github.yasaswinivardhireddy.drape.pricing.CartItem;
import io.github.yasaswinivardhireddy.drape.pricing.PricingRequest;
import io.github.yasaswinivardhireddy.drape.pricing.PricingRule;
import io.github.yasaswinivardhireddy.drape.pricing.PricingState;
import io.github.yasaswinivardhireddy.drape.pricing.Stage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Buy {@code buy}, get {@code free} free, on eligible items (by brand and/or category). Eligible units are
 * sorted from most to least expensive and cut into groups of {@code buy + free}; the cheapest {@code free}
 * units of each full group are free. This is the standard "cheapest item free" reading and cannot be gamed
 * by adding one expensive item to make an expensive one free.
 */
public final class BuyXGetYFreeRule implements PricingRule {

    private final String id;
    private final int buy;
    private final int free;
    private final Set<String> brands;
    private final Set<String> categories;
    private final String group;

    /** Empty {@code brands} or {@code categories} means "any". */
    public BuyXGetYFreeRule(String id, int buy, int free, Set<String> brands, Set<String> categories, String group) {
        if (buy < 1 || free < 1) {
            throw new IllegalArgumentException("buy and free must be at least 1");
        }
        this.id = id;
        this.buy = buy;
        this.free = free;
        this.brands = Set.copyOf(brands);
        this.categories = Set.copyOf(categories);
        this.group = group;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public Stage stage() {
        return Stage.BUNDLE;
    }

    @Override
    public String exclusivityGroup() {
        return group;
    }

    @Override
    public boolean isCandidate(PricingRequest request) {
        return request.items().stream().filter(this::eligible).mapToInt(CartItem::qty).sum() >= buy + free;
    }

    @Override
    public Optional<Adjustment> evaluate(PricingRequest request, PricingState state) {
        List<Money> units = new ArrayList<>();
        for (CartItem i : request.items()) {
            if (eligible(i)) {
                for (int q = 0; q < i.qty(); q++) {
                    units.add(i.unitPrice());
                }
            }
        }
        units.sort(Comparator.reverseOrder());
        int groupSize = buy + free;
        Money off = Money.ZERO;
        for (int start = 0; start + groupSize <= units.size(); start += groupSize) {
            for (int k = start + buy; k < start + groupSize; k++) {
                off = off.plus(units.get(k));
            }
        }
        if (off.isZero()) {
            return Optional.empty();
        }
        return Optional.of(new Adjustment(id, Stage.BUNDLE, "buy " + buy + " get " + free + " free", off));
    }

    private boolean eligible(CartItem i) {
        return (brands.isEmpty() || brands.contains(i.brand()))
                && (categories.isEmpty() || categories.contains(i.category()));
    }
}
