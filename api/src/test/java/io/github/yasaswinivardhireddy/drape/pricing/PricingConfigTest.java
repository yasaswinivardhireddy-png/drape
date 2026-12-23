package io.github.yasaswinivardhireddy.drape.pricing;

import static io.github.yasaswinivardhireddy.drape.pricing.Carts.cart;
import static io.github.yasaswinivardhireddy.drape.pricing.Carts.rs;
import static io.github.yasaswinivardhireddy.drape.pricing.Carts.tee;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class PricingConfigTest {

    @Test
    void buildsOneRulePerConfiguredOfferPlusTheStyleDiscount() {
        PromotionProperties p = new PromotionProperties(
                List.of(new PromotionProperties.Coupon("FLASH200", 20_000, 0, null, 149_900, "cart-promo"),
                        new PromotionProperties.Coupon("STYLE10", 0, 10, 30_000L, 99_900, "cart-promo")),
                List.of(new PromotionProperties.BankOffer("HDFC10", "HDFC", 10, 15_000, 199_900)),
                List.of(new PromotionProperties.Bundle("TEES_B2G1", 2, 1, null, List.of("T-Shirts"), "cart-promo")));
        List<PricingRule> rules = PricingConfig.rules(p);
        assertThat(rules).extracting(PricingRule::id)
                .containsExactly("style-discount", "coupon:FLASH200", "coupon:STYLE10", "HDFC10", "TEES_B2G1");

        PriceBreakdown b = new PricingEngine(rules).price(cart("STYLE10", null, tee("T", 1000, 3)));
        // bundle (1000 off) beats STYLE10 (300 cap); they share a group
        assertThat(b.payable()).isEqualTo(rs(2000));
    }

    @Test
    void missingSectionsMeanNoOffers() {
        assertThat(PricingConfig.rules(new PromotionProperties(null, null, null))).hasSize(1);
    }
}
