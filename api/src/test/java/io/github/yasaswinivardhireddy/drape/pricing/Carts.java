package io.github.yasaswinivardhireddy.drape.pricing;

import io.github.yasaswinivardhireddy.drape.common.Money;
import java.util.List;

/** Builders for pricing tests. Prices are in rupees for readability. */
final class Carts {

    private Carts() {
    }

    static CartItem item(String sku, String brand, String category, long mrpRupees, long priceRupees, int qty) {
        return new CartItem(sku, sku.hashCode(), brand, category, Money.ofRupees(mrpRupees),
                Money.ofRupees(priceRupees), qty);
    }

    static CartItem tee(String sku, long priceRupees, int qty) {
        return item(sku, "Northloom", "T-Shirts", priceRupees * 2, priceRupees, qty);
    }

    static CartItem jeans(String sku, long mrpRupees, long priceRupees, int qty) {
        return item(sku, "Denimora", "Jeans", mrpRupees, priceRupees, qty);
    }

    static PricingRequest cart(String coupon, String bank, CartItem... items) {
        return new PricingRequest(List.of(items), coupon, bank);
    }

    static Money rs(long rupees) {
        return Money.ofRupees(rupees);
    }
}
