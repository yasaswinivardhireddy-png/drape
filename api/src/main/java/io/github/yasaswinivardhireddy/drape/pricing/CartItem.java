package io.github.yasaswinivardhireddy.drape.pricing;

import io.github.yasaswinivardhireddy.drape.common.Money;

/** One cart line as the pricing engine sees it. {@code unitPrice} is the style's selling price. */
public record CartItem(String skuId, long styleId, String brand, String category, Money mrp, Money unitPrice,
                       int qty) {

    public CartItem {
        if (qty <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
        if (unitPrice.compareTo(mrp) > 0) {
            throw new IllegalArgumentException("selling price above MRP for " + skuId);
        }
    }

    public Money mrpTotal() {
        return mrp.times(qty);
    }

    public Money total() {
        return unitPrice.times(qty);
    }
}
