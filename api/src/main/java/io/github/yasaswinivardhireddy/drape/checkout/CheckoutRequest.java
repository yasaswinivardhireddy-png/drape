package io.github.yasaswinivardhireddy.drape.checkout;

import java.util.List;

/** Body of {@code POST /v1/checkout}. Validated by {@link CartValidator}. */
public record CheckoutRequest(List<Line> items, String couponCode, Payment payment) {

    public record Line(String skuId, int qty) {
    }

    /** @param bank issuing bank (for bank offers), optional; @param token tokenised card, required */
    public record Payment(String bank, String token) {
    }
}
