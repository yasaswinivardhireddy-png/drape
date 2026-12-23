package io.github.yasaswinivardhireddy.drape.pricing;

import java.util.List;

/**
 * @param couponCode  coupon the shopper entered, or null
 * @param paymentBank bank of the card the shopper pays with, or null
 */
public record PricingRequest(List<CartItem> items, String couponCode, String paymentBank) {

    public PricingRequest {
        items = List.copyOf(items);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("cannot price an empty cart");
        }
    }
}
