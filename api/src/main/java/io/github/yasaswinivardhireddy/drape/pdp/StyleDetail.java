package io.github.yasaswinivardhireddy.drape.pdp;

import io.github.yasaswinivardhireddy.drape.catalog.Style;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** What the product page shows; this is the value cached in Redis. */
public record StyleDetail(
        long id,
        String name,
        String brand,
        String category,
        String gender,
        String description,
        long mrpPaise,
        long pricePaise,
        int discountPercent,
        Map<String, String> attributes,
        long version,
        Instant createdAt,
        List<SizeAvailability> sizes) {

    public record SizeAvailability(String skuId, String size, String colour, int stock, boolean inStock) {
    }

    public static StyleDetail from(Style s) {
        return new StyleDetail(s.id(), s.name(), s.brand(), s.category(), s.gender(), s.description(), s.mrpPaise(),
                s.pricePaise(), s.discountPercent(), s.attributes(), s.version(), s.createdAt(),
                s.skus().stream().map(k -> new SizeAvailability(k.skuId(), k.size(), k.colour(), k.stock(),
                        k.inStock())).toList());
    }
}
