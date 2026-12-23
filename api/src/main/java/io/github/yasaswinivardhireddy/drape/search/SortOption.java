package io.github.yasaswinivardhireddy.drape.search;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.Locale;

/** Sort orders. Every one ends with {@code style_id} so the order is total, which search_after requires. */
public enum SortOption {
    RELEVANCE("_score", "desc", "popularity", "desc"),
    PRICE_ASC("price", "asc"),
    PRICE_DESC("price", "desc"),
    DISCOUNT("discount_pct", "desc", "popularity", "desc"),
    NEWEST("created_at", "desc"),
    POPULARITY("popularity", "desc");

    private final String[] fieldsAndOrders;

    SortOption(String... fieldsAndOrders) {
        this.fieldsAndOrders = fieldsAndOrders;
    }

    public ArrayNode toJson(JsonNodeFactory f) {
        ArrayNode sort = f.arrayNode();
        for (int i = 0; i < fieldsAndOrders.length; i += 2) {
            sort.addObject().putObject(fieldsAndOrders[i]).put("order", fieldsAndOrders[i + 1]);
        }
        sort.addObject().putObject("style_id").put("order", "asc");
        return sort;
    }

    /** Number of values in each hit's sort array (one per clause, including the tie-breaker). */
    public int sortValues() {
        return fieldsAndOrders.length / 2 + 1;
    }

    public static SortOption parse(String s) {
        if (s == null || s.isBlank()) {
            return RELEVANCE;
        }
        try {
            return valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown sort '" + s + "'");
        }
    }
}
