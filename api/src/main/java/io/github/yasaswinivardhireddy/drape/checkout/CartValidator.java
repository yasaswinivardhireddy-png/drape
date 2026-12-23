package io.github.yasaswinivardhireddy.drape.checkout;

import io.github.yasaswinivardhireddy.drape.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Checks a cart before anything is written and produces its canonical form (lines sorted by SKU), so that
 * the same cart always hashes the same way for idempotency checks.
 */
public final class CartValidator {

    private final int maxLines;
    private final int maxQtyPerLine;

    public CartValidator(int maxLines, int maxQtyPerLine) {
        this.maxLines = maxLines;
        this.maxQtyPerLine = maxQtyPerLine;
    }

    public ValidCart validate(CheckoutRequest req) {
        List<String> errors = new ArrayList<>();
        if (req == null || req.items() == null || req.items().isEmpty()) {
            throw ApiException.badRequest("empty_cart", "cart has no items");
        }
        if (req.items().size() > maxLines) {
            errors.add("at most " + maxLines + " different items per order");
        }
        Map<String, Integer> lines = new TreeMap<>();
        for (CheckoutRequest.Line l : req.items()) {
            if (l == null || l.skuId() == null || l.skuId().isBlank()) {
                errors.add("every item needs a skuId");
                continue;
            }
            if (l.qty() < 1 || l.qty() > maxQtyPerLine) {
                errors.add(l.skuId() + ": quantity must be between 1 and " + maxQtyPerLine);
            }
            if (lines.put(l.skuId(), l.qty()) != null) {
                errors.add(l.skuId() + ": listed more than once");
            }
        }
        if (req.payment() == null || req.payment().token() == null || req.payment().token().isBlank()) {
            errors.add("payment token is required");
        }
        if (!errors.isEmpty()) {
            throw ApiException.badRequest("invalid_cart", String.join("; ", errors));
        }
        String coupon = blankToNull(req.couponCode());
        String bank = blankToNull(req.payment().bank());
        return new ValidCart(new LinkedHashMap<>(lines), coupon, bank, req.payment().token());
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** @param lines SKU to quantity, sorted by SKU */
    public record ValidCart(Map<String, Integer> lines, String couponCode, String bank, String paymentToken) {

        /** SHA-256 of the canonical cart; a reused idempotency key with a different cart is rejected. */
        public String hash() {
            StringBuilder sb = new StringBuilder();
            lines.forEach((k, v) -> sb.append(k).append('=').append(v).append(';'));
            sb.append("coupon=").append(couponCode).append(";bank=").append(bank).append(";token=")
                    .append(paymentToken);
            try {
                byte[] d = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(d);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
