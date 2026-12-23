package io.github.yasaswinivardhireddy.drape.pricing;

import io.github.yasaswinivardhireddy.drape.common.Money;
import io.github.yasaswinivardhireddy.drape.pricing.rules.BankOfferRule;
import io.github.yasaswinivardhireddy.drape.pricing.rules.BuyXGetYFreeRule;
import io.github.yasaswinivardhireddy.drape.pricing.rules.CouponRule;
import io.github.yasaswinivardhireddy.drape.pricing.rules.StyleDiscountRule;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class PricingConfig {

    @Bean
    PricingEngine pricingEngine(PromotionProperties promotions) {
        return new PricingEngine(rules(promotions));
    }

    static List<PricingRule> rules(PromotionProperties p) {
        List<PricingRule> rules = new ArrayList<>();
        rules.add(new StyleDiscountRule());
        for (PromotionProperties.Coupon c : p.coupons()) {
            Money min = Money.ofPaise(c.minCartPaise());
            rules.add(c.percent() > 0
                    ? CouponRule.percent(c.code(), c.percent(),
                            c.maxDiscountPaise() == null ? null : Money.ofPaise(c.maxDiscountPaise()), min, c.group())
                    : CouponRule.flat(c.code(), Money.ofPaise(c.flatOffPaise()), min, c.group()));
        }
        for (PromotionProperties.BankOffer b : p.bankOffers()) {
            rules.add(new BankOfferRule(b.id(), b.bank(), b.percent(), Money.ofPaise(b.capPaise()),
                    Money.ofPaise(b.minCartPaise())));
        }
        for (PromotionProperties.Bundle b : p.bundles()) {
            rules.add(new BuyXGetYFreeRule(b.id(), b.buy(), b.free(),
                    new HashSet<>(b.brands() == null ? List.of() : b.brands()),
                    new HashSet<>(b.categories() == null ? List.of() : b.categories()), b.group()));
        }
        return rules;
    }
}
