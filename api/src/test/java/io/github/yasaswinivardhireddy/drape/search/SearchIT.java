package io.github.yasaswinivardhireddy.drape.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.yasaswinivardhireddy.drape.support.IntegrationTest;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

/**
 * Search against a real Elasticsearch using the exact index mapping the Go indexer creates
 * ({@code indexer/internal/es/styles-mapping.json}); documents are written in the indexer's document shape.
 */
class SearchIT extends IntegrationTest {

    private static final HttpClient ES = HttpClient.newHttpClient();
    private static boolean indexed;

    @Autowired
    ObjectMapper json;

    record S(long id, String name, String brand, String category, String gender, long mrp, long price,
             List<K> skus, boolean deleted) {
    }

    record K(String size, String colour, int stock) {
    }

    private static K k(String size, String colour, int stock) {
        return new K(size, colour, stock);
    }

    private static List<S> catalog() {
        List<S> out = new ArrayList<>(List.of(
                new S(1, "Slim Fit Jeans", "Denimora", "Jeans", "Men", 2999, 1799,
                        List.of(k("30", "Blue", 2), k("32", "Blue", 0)), false),
                new S(2, "Skinny Jeans", "Denimora", "Jeans", "Women", 1999, 1499,
                        List.of(k("28", "Black", 5)), false),
                new S(3, "Relaxed Jeans", "Urbanic", "Jeans", "Men", 2499, 2499,
                        List.of(k("34", "Blue", 0)), false),
                new S(4, "Graphic Tee", "Northloom", "T-Shirts", "Men", 999, 499,
                        List.of(k("M", "Black", 3), k("L", "White", 0)), false),
                new S(5, "Linen Shirt", "Northloom", "Shirts", "Men", 1999, 1299,
                        List.of(k("M", "White", 4)), false),
                new S(6, "Floral Wrap Dress", "Urbanic", "Dresses", "Women", 3999, 1999,
                        List.of(k("S", "Red", 1)), false),
                new S(7, "Ghost Jeans", "Denimora", "Jeans", "Men", 1999, 999,
                        List.of(k("32", "Blue", 9)), true)));
        for (int i = 0; i < 25; i++) {
            out.add(new S(100 + i, "Basic Crew Tee " + i, "Northloom", "T-Shirts", "Men", 999, 300 + (i * 7 % 25) * 10L,
                    List.of(k("M", "Grey", 10)), false));
        }
        return out;
    }

    @BeforeEach
    void index() throws Exception {
        if (indexed) {
            return;
        }
        String url = elasticUrl() + "/styles";
        ES.send(HttpRequest.newBuilder(URI.create(url)).DELETE().build(), HttpResponse.BodyHandlers.discarding());
        String mapping;
        try (InputStream in = getClass().getResourceAsStream("/styles-mapping.json")) {
            mapping = new String(in.readAllBytes());
        }
        var created = ES.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(mapping)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);

        StringBuilder bulk = new StringBuilder();
        for (S s : catalog()) {
            bulk.append(json.writeValueAsString(Map.of("index", Map.of("_id", String.valueOf(s.id()), "version", 1,
                    "version_type", "external")))).append('\n');
            bulk.append(json.writeValueAsString(doc(s))).append('\n');
        }
        var res = ES.send(HttpRequest.newBuilder(URI.create(url + "/_bulk?refresh=true"))
                .header("Content-Type", "application/x-ndjson")
                .POST(HttpRequest.BodyPublishers.ofString(bulk.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(json.readTree(res.body()).path("errors").asBoolean()).as(res.body()).isFalse();
        indexed = true;
    }

    /** Mirrors {@code event.ToDoc} in the Go indexer. */
    private static Map<String, Object> doc(S s) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("style_id", s.id());
        d.put("version", 1);
        d.put("deleted", s.deleted());
        d.put("name", s.name());
        d.put("brand", s.brand());
        d.put("category", s.category());
        d.put("gender", s.gender());
        d.put("description", "Everyday " + s.name().toLowerCase());
        d.put("mrp", s.mrp() * 100);
        d.put("price", s.price() * 100);
        d.put("discount_pct", (int) ((s.mrp() - s.price()) * 100 / s.mrp()));
        d.put("popularity", (int) (s.id() % 13));
        d.put("created_at", "2025-01-%02dT00:00:00Z".formatted(1 + s.id() % 28));
        List<Map<String, Object>> skus = new ArrayList<>();
        Set<String> sizes = new java.util.TreeSet<>();
        Set<String> colours = new java.util.TreeSet<>();
        for (K k : s.skus()) {
            colours.add(k.colour());
            if (k.stock() > 0) {
                sizes.add(k.size());
                skus.add(Map.of("sku_id", s.id() + "-" + k.colour() + "-" + k.size(), "size", k.size(),
                        "colour", k.colour(), "stock", k.stock()));
            }
        }
        d.put("in_stock", !skus.isEmpty());
        d.put("sizes", List.copyOf(sizes));
        d.put("colours", List.copyOf(colours));
        d.put("skus", skus);
        return d;
    }

    private SearchResponse search(String query) {
        var res = http.getForEntity("/v1/search?" + query, SearchResponse.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        return res.getBody();
    }

    private static List<String> names(SearchResponse r) {
        return r.hits().stream().map(SearchResponse.Hit::name).toList();
    }

    @Test
    void typoTolerantFullTextOnlyShowsInStockLiveStyles() {
        SearchResponse r = search("q=jeens");
        assertThat(names(r)).containsExactlyInAnyOrder("Slim Fit Jeans", "Skinny Jeans");
        assertThat(search("q=jeens&includeOutOfStock=true").hits()).extracting(SearchResponse.Hit::name)
                .contains("Relaxed Jeans").doesNotContain("Ghost Jeans");
        assertThat(names(search("q=florl%20dres"))).containsExactly("Floral Wrap Dress");
    }

    @Test
    void sizeAndColourFiltersMatchTheSameInStockSku() {
        assertThat(names(search("q=jeans&size=30"))).containsExactly("Slim Fit Jeans");
        assertThat(search("q=jeans&size=32").hits()).isEmpty(); // 32 is sold out
        assertThat(names(search("category=T-Shirts&size=M&colour=Black"))).containsExactly("Graphic Tee");
        assertThat(search("category=T-Shirts&size=L&colour=White").hits()).isEmpty();
    }

    @Test
    void priceDiscountBrandAndGenderFilters() {
        assertThat(names(search("minDiscount=40&category=Jeans"))).containsExactly("Slim Fit Jeans");
        assertThat(names(search("minDiscount=50&brand=Urbanic"))).containsExactly("Floral Wrap Dress");
        assertThat(names(search("brand=Denimora&brand=Urbanic&gender=Women")))
                .containsExactlyInAnyOrder("Skinny Jeans", "Floral Wrap Dress");
        assertThat(search("minPrice=1300&maxPrice=2000").hits()).extracting(SearchResponse.Hit::pricePaise)
                .allSatisfy(p -> assertThat(p).isBetween(1300_00L, 2000_00L)).hasSize(3);
    }

    @Test
    void facetsCountMatchingStyles() {
        SearchResponse r = search("q=jeens");
        assertThat(r.facets().get("brand")).containsEntry("Denimora", 2L);
        assertThat(r.facets().get("gender")).containsEntry("Men", 1L).containsEntry("Women", 1L);
        assertThat(r.facets().get("size")).containsEntry("30", 1L).containsEntry("28", 1L).doesNotContainKey("32");
        SearchResponse tees = search("category=T-Shirts");
        assertThat(tees.total()).isEqualTo(26);
        assertThat(tees.facets().get("colour")).containsEntry("Grey", 25L).containsEntry("Black", 1L);
    }

    @Test
    void searchAfterPaginationVisitsEveryResultOnceInOrder() {
        List<Long> prices = new ArrayList<>();
        Set<Long> ids = new HashSet<>();
        String cursor = null;
        int pages = 0;
        do {
            SearchResponse page = search("category=T-Shirts&sort=price_asc&pageSize=7"
                    + (cursor == null ? "" : "&cursor=" + cursor));
            page.hits().forEach(h -> {
                prices.add(h.pricePaise());
                assertThat(ids.add(h.styleId())).as("duplicate %d", h.styleId()).isTrue();
            });
            cursor = page.nextCursor();
            pages++;
        } while (cursor != null);
        assertThat(ids).hasSize(26);
        assertThat(pages).isEqualTo(4);
        assertThat(prices).isSorted();
    }

    @Test
    void sortsAndBadInput() {
        assertThat(search("category=Jeans&sort=price_desc").hits()).extracting(SearchResponse.Hit::name)
                .containsExactly("Slim Fit Jeans", "Skinny Jeans");
        assertThat(search("sort=discount&pageSize=2").hits()).extracting(SearchResponse.Hit::discountPercent)
                .containsExactly(69, 68);
        assertThat(http.getForEntity("/v1/search?cursor=garbage", String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.getForEntity("/v1/search?sort=cheapest", String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
