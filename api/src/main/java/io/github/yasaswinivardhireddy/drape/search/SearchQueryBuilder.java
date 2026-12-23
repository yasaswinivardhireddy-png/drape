package io.github.yasaswinivardhireddy.drape.search;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;

/** Translates a {@link SearchRequest} into an Elasticsearch query (pure function; unit tested). */
public final class SearchQueryBuilder {

    /** Price facet buckets in rupees: [from, to). */
    static final long[][] PRICE_BUCKETS = {{0, 500}, {500, 1000}, {1000, 2000}, {2000, 5000}, {5000, -1}};
    static final int[] DISCOUNT_BUCKETS = {10, 30, 50, 70};

    private final JsonNodeFactory f = JsonNodeFactory.instance;

    public ObjectNode build(SearchRequest r, ArrayNode searchAfter) {
        ObjectNode body = f.objectNode();
        body.put("size", r.pageSize());
        body.put("track_total_hits", true);
        body.set("_source", f.arrayNode().add("style_id").add("name").add("brand").add("category").add("gender")
                .add("mrp").add("price").add("discount_pct").add("sizes").add("colours").add("in_stock"));

        ObjectNode bool = body.putObject("query").putObject("bool");
        if (r.hasText()) {
            // every word must match somewhere (name, brand, category, colour, gender), with typo tolerance:
            // stemmed text catches plurals ("dresses"), unstemmed text catches typos the stemmer would
            // distort further ("dres" stems to "dre", two edits from "dress")
            ArrayNode either = bool.putArray("must").addObject().putObject("bool").put("minimum_should_match", 1)
                    .putArray("should");
            for (String field : new String[] {"search_text", "search_text.plain"}) {
                either.addObject().putObject("match").putObject(field)
                        .put("query", r.q().trim())
                        .put("operator", "and")
                        .put("fuzziness", "AUTO")
                        .put("prefix_length", 1)
                        .put("max_expansions", 50);
            }
            ArrayNode should = bool.putArray("should");
            should.addObject().putObject("match_phrase").putObject("name").put("query", r.q().trim()).put("boost", 3);
            should.addObject().putObject("match").putObject("brand.text").put("query", r.q().trim()).put("boost", 2);
            should.addObject().putObject("match").putObject("category.text").put("query", r.q().trim())
                    .put("boost", 2);
        } else {
            bool.putArray("must").addObject().putObject("match_all");
        }

        ArrayNode filter = bool.putArray("filter");
        bool.putArray("must_not").addObject().putObject("term").put("deleted", true);
        terms(filter, "brand", r.brands());
        terms(filter, "category", r.categories());
        terms(filter, "gender", r.genders());
        if (r.minPrice() != null || r.maxPrice() != null) {
            ObjectNode range = filter.addObject().putObject("range").putObject("price");
            if (r.minPrice() != null) {
                range.put("gte", r.minPrice() * 100);
            }
            if (r.maxPrice() != null) {
                range.put("lte", r.maxPrice() * 100);
            }
        }
        if (r.minDiscount() != null) {
            filter.addObject().putObject("range").putObject("discount_pct").put("gte", r.minDiscount());
        }
        if (!r.sizes().isEmpty() || !r.colours().isEmpty()) {
            // only in-stock SKUs are indexed in "skus", so this also means "available in that size/colour"
            ObjectNode nested = filter.addObject().putObject("nested");
            nested.put("path", "skus");
            ArrayNode skuFilter = nested.putObject("query").putObject("bool").putArray("filter");
            terms(skuFilter, "skus.size", r.sizes());
            terms(skuFilter, "skus.colour", r.colours());
        } else if (!r.includeOutOfStock()) {
            filter.addObject().putObject("term").put("in_stock", true);
        }

        body.set("sort", r.sort().toJson(f));
        if (searchAfter != null) {
            body.set("search_after", searchAfter);
        }
        body.set("aggs", aggregations());
        return body;
    }

    private ObjectNode aggregations() {
        ObjectNode aggs = f.objectNode();
        aggs.putObject("brand").putObject("terms").put("field", "brand").put("size", 30);
        aggs.putObject("category").putObject("terms").put("field", "category").put("size", 30);
        aggs.putObject("gender").putObject("terms").put("field", "gender").put("size", 5);

        ObjectNode skus = aggs.putObject("skus");
        skus.putObject("nested").put("path", "skus");
        ObjectNode skuAggs = skus.putObject("aggs");
        ObjectNode size = skuAggs.putObject("size");
        size.putObject("terms").put("field", "skus.size").put("size", 40);
        size.putObject("aggs").putObject("styles").putObject("reverse_nested");
        ObjectNode colour = skuAggs.putObject("colour");
        colour.putObject("terms").put("field", "skus.colour").put("size", 40);
        colour.putObject("aggs").putObject("styles").putObject("reverse_nested");

        ArrayNode priceRanges = aggs.putObject("price").putObject("range").put("field", "price").putArray("ranges");
        for (long[] b : PRICE_BUCKETS) {
            ObjectNode range = priceRanges.addObject().put("key", b[1] < 0 ? b[0] + "+" : b[0] + "-" + b[1]);
            range.put("from", b[0] * 100);
            if (b[1] >= 0) {
                range.put("to", b[1] * 100);
            }
        }
        ArrayNode discountRanges = aggs.putObject("discount").putObject("range").put("field", "discount_pct")
                .putArray("ranges");
        for (int d : DISCOUNT_BUCKETS) {
            discountRanges.addObject().put("key", d + "+").put("from", d);
        }
        return aggs;
    }

    private void terms(ArrayNode filter, String field, List<String> values) {
        if (!values.isEmpty()) {
            ArrayNode a = filter.addObject().putObject("terms").putArray(field);
            values.forEach(a::add);
        }
    }
}
