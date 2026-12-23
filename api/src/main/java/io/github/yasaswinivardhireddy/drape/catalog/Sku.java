package io.github.yasaswinivardhireddy.drape.catalog;

import java.util.Locale;

/** One sellable unit of a style: a size in a colour, with its stock. */
public record Sku(String skuId, long styleId, String size, String colour, int stock) {

    public static String idFor(long styleId, String colour, String size) {
        String c = colour.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        String s = size.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        return styleId + "-" + c + "-" + s;
    }

    public boolean inStock() {
        return stock > 0;
    }
}
