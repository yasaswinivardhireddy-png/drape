package io.github.yasaswinivardhireddy.drape.catalog;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * A style is what a shopper sees as one product (one product page), for example "Indigo Loom Men Slim Fit
 * Jeans". It is sold as SKUs, one per size and colour. {@code version} increases on every change and orders
 * all events about the style.
 */
public record Style(
        long id,
        String name,
        String brand,
        String category,
        String gender,
        String description,
        long mrpPaise,
        long pricePaise,
        Map<String, String> attributes,
        int popularity,
        long version,
        Instant createdAt,
        Instant updatedAt,
        List<Sku> skus) {

    public int discountPercent() {
        return (int) ((mrpPaise - pricePaise) * 100 / mrpPaise);
    }

    public Style withSkus(List<Sku> newSkus) {
        return new Style(id, name, brand, category, gender, description, mrpPaise, pricePaise, attributes, popularity,
                version, createdAt, updatedAt, newSkus);
    }
}
