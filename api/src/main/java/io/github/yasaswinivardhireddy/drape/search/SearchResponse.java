package io.github.yasaswinivardhireddy.drape.search;

import java.util.List;
import java.util.Map;

/**
 * @param nextCursor pass as {@code cursor} for the next page; null on the last page
 */
public record SearchResponse(long total, long tookMs, List<Hit> hits, Map<String, Map<String, Long>> facets,
                             String nextCursor) {

    /** Prices in paise. {@code sizes} lists only sizes that are in stock. */
    public record Hit(long styleId, String name, String brand, String category, String gender, long mrpPaise,
                      long pricePaise, int discountPercent, List<String> sizes, List<String> colours,
                      boolean inStock) {
    }
}
