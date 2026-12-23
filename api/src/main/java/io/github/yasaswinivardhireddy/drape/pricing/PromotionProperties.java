package io.github.yasaswinivardhireddy.drape.pricing;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Offers that are live, from configuration ({@code drape.promotions.*}). */
@ConfigurationProperties("drape.promotions")
public record PromotionProperties(List<Coupon> coupons, List<BankOffer> bankOffers, List<Bundle> bundles) {

    public PromotionProperties {
        coupons = coupons == null ? List.of() : coupons;
        bankOffers = bankOffers == null ? List.of() : bankOffers;
        bundles = bundles == null ? List.of() : bundles;
    }

    /** Either {@code flatOffPaise} or {@code percent} (with optional {@code maxDiscountPaise}). */
    public record Coupon(String code, long flatOffPaise, int percent, Long maxDiscountPaise, long minCartPaise,
                         String group) {
    }

    public record BankOffer(String id, String bank, int percent, long capPaise, long minCartPaise) {
    }

    public record Bundle(String id, int buy, int free, List<String> brands, List<String> categories, String group) {
    }
}
