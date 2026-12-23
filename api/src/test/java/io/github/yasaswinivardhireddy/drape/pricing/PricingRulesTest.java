package io.github.yasaswinivardhireddy.drape.pricing;

import static io.github.yasaswinivardhireddy.drape.pricing.Carts.cart;
import static io.github.yasaswinivardhireddy.drape.pricing.Carts.item;
import static io.github.yasaswinivardhireddy.drape.pricing.Carts.jeans;
import static io.github.yasaswinivardhireddy.drape.pricing.Carts.rs;
import static io.github.yasaswinivardhireddy.drape.pricing.Carts.tee;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.yasaswinivardhireddy.drape.pricing.rules.BankOfferRule;
import io.github.yasaswinivardhireddy.drape.pricing.rules.BuyXGetYFreeRule;
import io.github.yasaswinivardhireddy.drape.pricing.rules.CouponRule;
import io.github.yasaswinivardhireddy.drape.pricing.rules.StyleDiscountRule;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Each discount strategy on its own. */
class PricingRulesTest {

    private static PricingState after(PricingRequest req, PricingRule... rules) {
        return new PricingChain(List.of(rules)).run(req).orElseThrow();
    }

    @Nested
    class StyleDiscount {
        @Test
        void grantsMrpMinusSellingPricePerUnit() {
            PricingRequest req = cart(null, null, jeans("J", 2999, 1799, 2), tee("T", 500, 1));
            assertThat(new StyleDiscountRule().evaluate(req, PricingState.start(req)).orElseThrow().amount())
                    .isEqualTo(rs(1200 * 2 + 500));
        }

        @Test
        void sellingPriceAboveMrpIsRejectedAtTheCart() {
            assertThatThrownBy(() -> jeans("J", 1000, 1200, 1)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void isMandatory() {
            assertThat(new StyleDiscountRule().mandatory()).isTrue();
        }
    }

    @Nested
    class BuyXGetYFree {
        BuyXGetYFreeRule b2g1 = new BuyXGetYFreeRule("b2g1", 2, 1, Set.of(), Set.of("T-Shirts"), null);

        @Test
        void cheapestUnitOfEachFullGroupIsFree() {
            PricingRequest req = cart(null, null, tee("A", 1000, 1), tee("B", 800, 1), tee("C", 600, 1),
                    tee("D", 500, 1), tee("E", 400, 1), tee("F", 300, 1), tee("G", 200, 1));
            // groups (1000, 800, 600) and (500, 400, 300): 600 + 300 free; 200 is left over
            assertThat(b2g1.evaluate(req, after(req, new StyleDiscountRule())).orElseThrow().amount())
                    .isEqualTo(rs(900));
        }

        @Test
        void quantitiesCountAsUnits() {
            PricingRequest req = cart(null, null, tee("A", 700, 6));
            assertThat(b2g1.evaluate(req, PricingState.start(req)).orElseThrow().amount()).isEqualTo(rs(1400));
        }

        @Test
        void notACandidateBelowGroupSize() {
            assertThat(b2g1.isCandidate(cart(null, null, tee("A", 700, 2)))).isFalse();
            assertThat(b2g1.isCandidate(cart(null, null, tee("A", 700, 3)))).isTrue();
        }

        @Test
        void onlyEligibleCategoriesAndBrandsCount() {
            BuyXGetYFreeRule brandOnly = new BuyXGetYFreeRule("x", 1, 1, Set.of("Denimora"), Set.of(), null);
            PricingRequest req = cart(null, null, jeans("J1", 3000, 2000, 1), tee("T", 900, 1),
                    item("J2", "Denimora", "Jeans", 2000, 1500, 1));
            assertThat(b2g1.isCandidate(req)).isFalse();
            assertThat(brandOnly.evaluate(req, PricingState.start(req)).orElseThrow().amount()).isEqualTo(rs(1500));
        }

        @Test
        void rejectsNonsenseConfiguration() {
            assertThatThrownBy(() -> new BuyXGetYFreeRule("x", 0, 1, Set.of(), Set.of(), null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class Coupon {
        CouponRule flat = CouponRule.flat("FLASH200", rs(200), rs(1499), null);
        CouponRule pct = CouponRule.percent("STYLE10", 10, rs(300), rs(999), null);

        @Test
        void codeMatchIsCaseInsensitive() {
            assertThat(flat.isCandidate(cart("flash200", null, jeans("J", 2000, 2000, 1)))).isTrue();
            assertThat(flat.isCandidate(cart(null, null, jeans("J", 2000, 2000, 1)))).isFalse();
        }

        @Test
        void minimumAppliesToTheCurrentPayableNotMrp() {
            // MRP 3000 but selling price 1400: below the 1499 minimum once the style discount is applied
            PricingRequest req = cart("FLASH200", null, jeans("J", 3000, 1400, 1));
            assertThat(flat.evaluate(req, after(req, new StyleDiscountRule()))).isEmpty();
            assertThat(flat.evaluate(req, PricingState.start(req))).isPresent();
        }

        @Test
        void percentIsCapped() {
            PricingRequest small = cart("STYLE10", null, jeans("J", 1500, 1500, 1));
            PricingRequest big = cart("STYLE10", null, jeans("J", 9000, 9000, 1));
            assertThat(pct.evaluate(small, PricingState.start(small)).orElseThrow().amount()).isEqualTo(rs(150));
            assertThat(pct.evaluate(big, PricingState.start(big)).orElseThrow().amount()).isEqualTo(rs(300));
        }

        @Test
        void idIsNamespaced() {
            assertThat(flat.id()).isEqualTo("coupon:FLASH200");
        }
    }

    @Nested
    class BankOffer {
        BankOfferRule hdfc = new BankOfferRule("hdfc10", "HDFC", 10, rs(150), rs(1999));

        @Test
        void onlyForThatBank() {
            assertThat(hdfc.isCandidate(cart(null, "ICICI", jeans("J", 3000, 3000, 1)))).isFalse();
            assertThat(hdfc.isCandidate(cart(null, null, jeans("J", 3000, 3000, 1)))).isFalse();
            assertThat(hdfc.isCandidate(cart(null, "hdfc", jeans("J", 3000, 3000, 1)))).isTrue();
        }

        @Test
        void percentOfPayableCappedAndMinimumEnforced() {
            PricingRequest under = cart(null, "HDFC", jeans("J", 1998, 1998, 1));
            PricingRequest mid = cart(null, "HDFC", jeans("J", 1999, 1999, 1));
            PricingRequest over = cart(null, "HDFC", jeans("J", 5000, 5000, 1));
            assertThat(hdfc.evaluate(under, PricingState.start(under))).isEmpty();
            assertThat(hdfc.evaluate(mid, PricingState.start(mid)).orElseThrow().amount()).isEqualTo(rs(150));
            BankOfferRule highCap = new BankOfferRule("x", "HDFC", 10, rs(1000), rs(0));
            assertThat(highCap.evaluate(mid, PricingState.start(mid)).orElseThrow().amount().paise()).isEqualTo(19_990);
            assertThat(hdfc.evaluate(over, PricingState.start(over)).orElseThrow().amount()).isEqualTo(rs(150));
        }

        @Test
        void runsAtThePaymentStage() {
            assertThat(hdfc.stage()).isEqualTo(Stage.PAYMENT);
        }
    }

    @Nested
    class Chain {
        @Test
        void runsInStageOrderWhateverTheInputOrder() {
            BankOfferRule bank = new BankOfferRule("bank", "HDFC", 10, rs(1000), rs(0));
            CouponRule coupon = CouponRule.flat("C", rs(100), rs(0), null);
            PricingRequest req = cart("C", "HDFC", jeans("J", 2000, 1000, 1));
            PricingState s = new PricingChain(List.of(bank, coupon, new StyleDiscountRule())).run(req).orElseThrow();
            assertThat(s.adjustments()).extracting(Adjustment::stage)
                    .containsExactly(Stage.STYLE, Stage.COUPON, Stage.PAYMENT);
            // the bank offer is 10% of what is left after the coupon: (1000 - 100) * 10%
            assertThat(s.adjustments().getLast().amount()).isEqualTo(rs(90));
            assertThat(s.payable()).isEqualTo(rs(810));
        }

        @Test
        void optionalRuleThatDoesNotApplyInvalidatesTheCombination() {
            CouponRule needs5k = CouponRule.flat("C", rs(100), rs(5000), null);
            PricingRequest req = cart("C", null, jeans("J", 2000, 1000, 1));
            assertThat(new PricingChain(List.of(new StyleDiscountRule(), needs5k)).run(req)).isEmpty();
        }

        @Test
        void mandatoryRuleThatGrantsNothingIsFine() {
            PricingRequest req = cart(null, null, jeans("J", 1000, 1000, 1));
            assertThat(new PricingChain(List.of(new StyleDiscountRule())).run(req)).isPresent();
        }
    }

    @Test
    void emptyCartCannotBePriced() {
        assertThatThrownBy(() -> new PricingRequest(List.of(), null, null)).isInstanceOf(IllegalArgumentException.class);
    }
}
