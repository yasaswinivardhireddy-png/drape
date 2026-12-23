package io.github.yasaswinivardhireddy.drape.pricing;

import static io.github.yasaswinivardhireddy.drape.pricing.Carts.cart;
import static io.github.yasaswinivardhireddy.drape.pricing.Carts.item;
import static io.github.yasaswinivardhireddy.drape.pricing.Carts.jeans;
import static io.github.yasaswinivardhireddy.drape.pricing.Carts.rs;
import static io.github.yasaswinivardhireddy.drape.pricing.Carts.tee;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.yasaswinivardhireddy.drape.common.Money;
import io.github.yasaswinivardhireddy.drape.pricing.rules.BankOfferRule;
import io.github.yasaswinivardhireddy.drape.pricing.rules.BuyXGetYFreeRule;
import io.github.yasaswinivardhireddy.drape.pricing.rules.CouponRule;
import io.github.yasaswinivardhireddy.drape.pricing.rules.StyleDiscountRule;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class PricingEngineTest {

    static final BuyXGetYFreeRule TEES_B2G1 =
            new BuyXGetYFreeRule("tees-b2g1", 2, 1, Set.of(), Set.of("T-Shirts"), "cart-promo");
    static final CouponRule FLASH200 = CouponRule.flat("FLASH200", rs(200), rs(1499), "cart-promo");
    static final CouponRule STYLE10 = CouponRule.percent("STYLE10", 10, rs(300), rs(999), "cart-promo");
    static final BankOfferRule HDFC10 = new BankOfferRule("hdfc10", "HDFC", 10, rs(150), rs(1999));

    static List<PricingRule> storeRules() {
        return List.of(new StyleDiscountRule(), TEES_B2G1, FLASH200, STYLE10, HDFC10);
    }

    PricingEngine engine = new PricingEngine(storeRules());

    @Test
    void noOffersMeansListedPrice() {
        PriceBreakdown p = engine.price(cart(null, null, jeans("J-32", 2999, 1799, 1)));
        assertThat(p.mrpTotal()).isEqualTo(rs(2999));
        assertThat(p.payable()).isEqualTo(rs(1799));
        assertThat(p.savings()).isEqualTo(rs(1200));
        assertThat(p.appliedRules()).containsExactly(StyleDiscountRule.ID);
    }

    @Test
    void fullPriceItemHasNoAdjustments() {
        PriceBreakdown p = engine.price(cart(null, null, jeans("J-32", 1500, 1500, 1)));
        assertThat(p.payable()).isEqualTo(rs(1500));
        assertThat(p.adjustments()).isEmpty();
    }

    @Test
    void couponAndBankOfferStackInStageOrder() {
        // 2 x 1500 = 3000 -> FLASH200 -> 2800 -> HDFC 10% = 280, capped at 150 -> 2650
        PriceBreakdown p = engine.price(cart("FLASH200", "hdfc", jeans("J-32", 3000, 1500, 2)));
        assertThat(p.payable()).isEqualTo(rs(2650));
        assertThat(p.appliedRules()).containsExactly(StyleDiscountRule.ID, "coupon:FLASH200", "hdfc10");
        assertThat(p.adjustments()).extracting(Adjustment::amount).containsExactly(rs(3000), rs(200), rs(150));
    }

    @Test
    void bankOfferIsCappedAndNeedsMinimumValue() {
        PriceBreakdown capped = engine.price(cart(null, "HDFC", jeans("J-32", 4999, 2999, 1)));
        assertThat(capped.payable()).isEqualTo(rs(2849));
        PriceBreakdown tooSmall = engine.price(cart(null, "HDFC", jeans("J-32", 2999, 1500, 1)));
        assertThat(tooSmall.payable()).isEqualTo(rs(1500));
        assertThat(tooSmall.appliedRules()).doesNotContain("hdfc10");
    }

    @Test
    void picksTheCheaperOfTwoConflictingCombinations() {
        // 2099: coupon -> 1899 (below the bank minimum of 1999, so no bank offer after it)
        //       bank alone -> 2099 - 150 = 1949. Coupon alone wins.
        PriceBreakdown p = engine.price(cart("FLASH200", "HDFC", jeans("J-32", 2999, 2099, 1)));
        assertThat(p.payable()).isEqualTo(rs(1899));
        assertThat(p.appliedRules()).containsExactly(StyleDiscountRule.ID, "coupon:FLASH200");
    }

    @Test
    void couponMinimumIsCheckedAfterTheBundleDiscount() {
        CouponRule bigCoupon = CouponRule.flat("BIG300", rs(300), rs(1500), null);
        PricingEngine e = new PricingEngine(List.of(new StyleDiscountRule(), TEES_B2G1, bigCoupon));
        // 3 tees at 600 = 1800. Bundle: 1200. Coupon: 1500. Bundle then coupon: 1200 < 1500 so not allowed.
        PriceBreakdown p = e.price(cart("BIG300", null, tee("T1", 600, 3)));
        assertThat(p.payable()).isEqualTo(rs(1200));
        assertThat(p.appliedRules()).containsExactly(StyleDiscountRule.ID, "tees-b2g1");
    }

    @Test
    void exclusiveOffersAreNeverCombined() {
        // tees qualify for the bundle and the cart for FLASH200; both are "cart-promo", so only one applies
        PriceBreakdown p = engine.price(cart("FLASH200", null, tee("T1", 999, 3)));
        assertThat(p.appliedRules()).containsExactly(StyleDiscountRule.ID, "tees-b2g1");
        assertThat(p.payable()).isEqualTo(rs(999 * 2));
    }

    @Test
    void percentCouponIsCapped() {
        PriceBreakdown p = engine.price(cart("style10", null, jeans("J-32", 6000, 5000, 1)));
        assertThat(p.payable()).isEqualTo(rs(4700));
    }

    @Test
    void unknownCouponIsIgnored() {
        PriceBreakdown p = engine.price(cart("NOPE", null, jeans("J-32", 3000, 2000, 1)));
        assertThat(p.payable()).isEqualTo(rs(2000));
    }

    @Test
    void resultDoesNotDependOnRuleRegistrationOrder() {
        PricingRequest req = cart("FLASH200", "HDFC", tee("T1", 799, 2), tee("T2", 499, 1),
                jeans("J-32", 3999, 2399, 1));
        PriceBreakdown expected = engine.price(req);
        List<List<PricingRule>> perms = permutations(storeRules());
        assertThat(perms).hasSize(120);
        for (List<PricingRule> order : perms) {
            assertThat(new PricingEngine(order).price(req)).isEqualTo(expected);
        }
    }

    @Test
    void payableNeverNegative() {
        CouponRule huge = CouponRule.flat("HUGE", rs(100_000), rs(0), null);
        PriceBreakdown p = new PricingEngine(List.of(new StyleDiscountRule(), huge))
                .price(cart("HUGE", null, jeans("J-32", 1000, 900, 1)));
        assertThat(p.payable()).isEqualTo(Money.ZERO);
        assertThat(p.adjustments().getLast().amount()).isEqualTo(rs(900));
    }

    @Test
    void duplicateRuleIdsAreRejected() {
        assertThatThrownBy(() -> new PricingEngine(List.of(FLASH200, FLASH200)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tooManyCandidateRulesIsRefusedRatherThanSlow() {
        List<PricingRule> rules = new ArrayList<>();
        IntStream.range(0, PricingEngine.MAX_OPTIONAL_RULES + 1).forEach(i -> rules.add(new Flat("r" + i, null, 1)));
        assertThatThrownBy(() -> new PricingEngine(rules).price(cart(null, null, jeans("J", 100, 100, 1))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Nested
    class TieBreaks {

        @Test
        void fewestRulesWinsWhenPayableTies() {
            // all three reach zero on a 100 cart; {c} uses one rule
            PricingEngine e = new PricingEngine(List.of(new Flat("a", null, 50), new Flat("b", null, 50),
                    new Flat("c", null, 100)));
            PriceBreakdown p = e.price(cart(null, null, jeans("J", 100, 100, 1)));
            assertThat(p.payable()).isEqualTo(Money.ZERO);
            assertThat(p.appliedRules()).containsExactly("c");
        }

        @Test
        void smallestRuleIdWinsWhenPayableAndCountTie() {
            PricingEngine e = new PricingEngine(List.of(new Flat("zeta", "g", 10), new Flat("alpha", "g", 10)));
            assertThat(e.price(cart(null, null, jeans("J", 100, 100, 1))).appliedRules()).containsExactly("alpha");
        }
    }

    /** A flat discount at the COUPON stage, for engine-level tests. */
    record Flat(String id, String exclusivityGroup, long rupees) implements PricingRule {
        @Override
        public Stage stage() {
            return Stage.COUPON;
        }

        @Override
        public Optional<Adjustment> evaluate(PricingRequest request, PricingState state) {
            return Optional.of(new Adjustment(id, Stage.COUPON, id, rs(rupees)));
        }
    }

    static <T> List<List<T>> permutations(List<T> items) {
        if (items.isEmpty()) {
            return List.of(List.of());
        }
        List<List<T>> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            List<T> rest = new ArrayList<>(items);
            T head = rest.remove(i);
            for (List<T> p : permutations(rest)) {
                List<T> l = new ArrayList<>();
                l.add(head);
                l.addAll(p);
                out.add(l);
            }
        }
        return out;
    }

    @Test
    void permutationHelperCoversEveryOrder() {
        assertThat(new HashSet<>(permutations(List.of(1, 2, 3)))).hasSize(6);
    }

    @Test
    void mixedCartOnlyDiscountsEligibleItemsInBundle() {
        // jeans are not eligible; 3 tees (799, 799, 499) -> 499 free
        PriceBreakdown p = new PricingEngine(List.of(new StyleDiscountRule(), TEES_B2G1))
                .price(cart(null, null, tee("T1", 799, 2), tee("T2", 499, 1), item("J", "Denimora", "Jeans", 3000, 2000, 1)));
        assertThat(p.payable()).isEqualTo(rs(799 * 2 + 2000));
    }
}
