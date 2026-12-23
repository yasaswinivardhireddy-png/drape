package io.github.yasaswinivardhireddy.drape.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class SearchService {

    private final EsClient es;
    private final SearchQueryBuilder builder = new SearchQueryBuilder();
    private final CursorCodec cursors;

    public SearchService(EsClient es, ObjectMapper json) {
        this.es = es;
        this.cursors = new CursorCodec(json);
    }

    public SearchResponse search(SearchRequest r) {
        ArrayNode after = r.cursor() == null || r.cursor().isBlank() ? null : cursors.decode(r.cursor(), r.sort());
        JsonNode res = es.search(builder.build(r, after));
        return toResponse(r, res);
    }

    SearchResponse toResponse(SearchRequest r, JsonNode res) {
        List<SearchResponse.Hit> hits = new ArrayList<>();
        JsonNode lastSort = null;
        for (JsonNode h : res.path("hits").path("hits")) {
            JsonNode s = h.path("_source");
            hits.add(new SearchResponse.Hit(s.path("style_id").asLong(), s.path("name").asText(),
                    s.path("brand").asText(), s.path("category").asText(), s.path("gender").asText(),
                    s.path("mrp").asLong(), s.path("price").asLong(), s.path("discount_pct").asInt(),
                    strings(s.path("sizes")), strings(s.path("colours")), s.path("in_stock").asBoolean()));
            lastSort = h.path("sort");
        }
        String next = hits.size() == r.pageSize() && lastSort != null ? cursors.encode(r.sort(), lastSort) : null;
        JsonNode aggs = res.path("aggregations");
        Map<String, Map<String, Long>> facets = new LinkedHashMap<>();
        facets.put("brand", buckets(aggs.path("brand"), false));
        facets.put("category", buckets(aggs.path("category"), false));
        facets.put("gender", buckets(aggs.path("gender"), false));
        facets.put("size", buckets(aggs.path("skus").path("size"), true));
        facets.put("colour", buckets(aggs.path("skus").path("colour"), true));
        facets.put("price", buckets(aggs.path("price"), false));
        facets.put("discount", buckets(aggs.path("discount"), false));
        return new SearchResponse(res.path("hits").path("total").path("value").asLong(), res.path("took").asLong(),
                hits, facets, next);
    }

    /** Nested facets count styles (via reverse_nested), not SKUs. */
    private static Map<String, Long> buckets(JsonNode agg, boolean reverseNested) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (JsonNode b : agg.path("buckets")) {
            long n = reverseNested ? b.path("styles").path("doc_count").asLong() : b.path("doc_count").asLong();
            out.put(b.path("key").asText(), n);
        }
        return out;
    }

    private static List<String> strings(JsonNode arr) {
        List<String> out = new ArrayList<>();
        arr.forEach(n -> out.add(n.asText()));
        return out;
    }
}
