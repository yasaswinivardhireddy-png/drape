package io.github.yasaswinivardhireddy.drape.search;

import java.util.List;

/**
 * A catalog search. Prices are in whole rupees; lists are OR-ed within a facet and AND-ed across facets.
 *
 * @param sizes   with {@code colours}, matched against in-stock SKUs only: size M in Black means one SKU
 *                that is both M and Black and has stock
 * @param cursor  opaque value from the previous page's {@code nextCursor}
 */
public record SearchRequest(String q, List<String> brands, List<String> categories, List<String> genders,
                            List<String> sizes, List<String> colours, Long minPrice, Long maxPrice,
                            Integer minDiscount, SortOption sort, int pageSize, String cursor,
                            boolean includeOutOfStock) {

    public static final int MAX_PAGE_SIZE = 100;

    public SearchRequest {
        brands = nonNull(brands);
        categories = nonNull(categories);
        genders = nonNull(genders);
        sizes = nonNull(sizes);
        colours = nonNull(colours);
        sort = sort == null ? SortOption.RELEVANCE : sort;
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("pageSize must be between 1 and " + MAX_PAGE_SIZE);
        }
        if (minPrice != null && maxPrice != null && minPrice > maxPrice) {
            throw new IllegalArgumentException("minPrice is above maxPrice");
        }
        if (minDiscount != null && (minDiscount < 0 || minDiscount > 100)) {
            throw new IllegalArgumentException("minDiscount must be between 0 and 100");
        }
    }

    private static List<String> nonNull(List<String> l) {
        return l == null ? List.of() : l.stream().filter(s -> s != null && !s.isBlank()).map(String::trim).toList();
    }

    public boolean hasText() {
        return q != null && !q.isBlank();
    }
}
