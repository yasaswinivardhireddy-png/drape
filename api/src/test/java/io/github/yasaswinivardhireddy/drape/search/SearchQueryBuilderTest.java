package io.github.yasaswinivardhireddy.drape.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchQueryBuilderTest {

    SearchQueryBuilder builder = new SearchQueryBuilder();
    ObjectMapper json = new ObjectMapper();

    static SearchRequest req(String q) {
        return new SearchRequest(q, null, null, null, null, null, null, null, null, null, 24, null, false);
    }

    @Test
    void textQueryIsFuzzyAndRequiresEveryWord() {
        JsonNode body = builder.build(req("blue jeens"), null);
        JsonNode either = body.at("/query/bool/must/0/bool");
        assertThat(either.path("minimum_should_match").asInt()).isEqualTo(1);
        // stemmed and unstemmed copies of the same text
        for (int i = 0; i < 2; i++) {
            JsonNode match = either.at("/should/" + i + "/match/" + (i == 0 ? "search_text" : "search_text.plain"));
            assertThat(match.path("query").asText()).isEqualTo("blue jeens");
            assertThat(match.path("fuzziness").asText()).isEqualTo("AUTO");
            assertThat(match.path("operator").asText()).isEqualTo("and");
            assertThat(match.path("prefix_length").asInt()).isEqualTo(1);
        }
        assertThat(body.at("/query/bool/should")).hasSize(3);
    }

    @Test
    void noTextMeansMatchAllAndInStockOnly() {
        JsonNode body = builder.build(req(" "), null);
        assertThat(body.at("/query/bool/must/0/match_all").isObject()).isTrue();
        assertThat(body.at("/query/bool/filter/0/term/in_stock").asBoolean()).isTrue();
    }

    @Test
    void outOfStockCanBeIncludedExplicitly() {
        SearchRequest r = new SearchRequest(null, null, null, null, null, null, null, null, null, null, 24, null, true);
        assertThat(builder.build(r, null).at("/query/bool/filter").toString()).doesNotContain("in_stock");
    }

    @Test
    void filtersTranslateToTermsRangesAndNestedSku() {
        SearchRequest r = new SearchRequest("shirt", List.of("Northloom", "Denimora"), List.of("Shirts"),
                List.of("Men"), List.of("M"), List.of("Black"), 500L, 1500L, 30, SortOption.PRICE_ASC, 10, null,
                false);
        JsonNode filter = builder.build(r, null).at("/query/bool/filter");
        assertThat(filter.toString()).contains("{\"terms\":{\"brand\":[\"Northloom\",\"Denimora\"]}}")
                .contains("{\"terms\":{\"category\":[\"Shirts\"]}}")
                .contains("{\"terms\":{\"gender\":[\"Men\"]}}")
                .contains("{\"range\":{\"price\":{\"gte\":50000,\"lte\":150000}}}")
                .contains("{\"range\":{\"discount_pct\":{\"gte\":30}}}");
        JsonNode nested = filter.findValue("nested");
        assertThat(nested.path("path").asText()).isEqualTo("skus");
        // size and colour are matched on the same in-stock SKU, not anywhere in the style
        assertThat(nested.at("/query/bool/filter").toString())
                .isEqualTo("[{\"terms\":{\"skus.size\":[\"M\"]}},{\"terms\":{\"skus.colour\":[\"Black\"]}}]");
    }

    @Test
    void everySortEndsWithTheStyleIdTieBreaker() {
        for (SortOption s : SortOption.values()) {
            SearchRequest r = new SearchRequest("x", null, null, null, null, null, null, null, null, s, 24, null,
                    false);
            ArrayNode sort = (ArrayNode) builder.build(r, null).path("sort");
            assertThat(sort.get(sort.size() - 1).toString()).isEqualTo("{\"style_id\":{\"order\":\"asc\"}}");
            assertThat(sort.size()).isEqualTo(s.sortValues());
        }
    }

    @Test
    void priceSortsUseThePriceField() {
        SearchRequest r = new SearchRequest(null, null, null, null, null, null, null, null, null,
                SortOption.PRICE_DESC, 24, null, false);
        assertThat(builder.build(r, null).at("/sort/0").toString()).isEqualTo("{\"price\":{\"order\":\"desc\"}}");
    }

    @Test
    void searchAfterIsPassedThrough() {
        ArrayNode after = json.createArrayNode().add(129900).add(17);
        JsonNode body = builder.build(req("x"), after);
        assertThat(body.path("search_after")).isEqualTo(after);
        assertThat(body.has("from")).isFalse();
    }

    @Test
    void facetsAreRequested() {
        JsonNode aggs = builder.build(req("x"), null).path("aggs");
        assertThat(aggs.fieldNames()).toIterable()
                .containsExactly("brand", "category", "gender", "skus", "price", "discount");
        assertThat(aggs.at("/skus/aggs/size/aggs/styles/reverse_nested").isObject()).isTrue();
        assertThat(aggs.at("/price/range/ranges/0").toString())
                .isEqualTo("{\"key\":\"0-500\",\"from\":0,\"to\":50000}");
        assertThat(aggs.at("/price/range/ranges/4").toString()).isEqualTo("{\"key\":\"5000+\",\"from\":500000}");
        assertThat(aggs.at("/discount/range/ranges/2").toString()).isEqualTo("{\"key\":\"50+\",\"from\":50}");
    }

    @Test
    void requestValidation() {
        assertThatThrownBy(() -> new SearchRequest(null, null, null, null, null, null, null, null, null, null, 0,
                null, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SearchRequest(null, null, null, null, null, null, null, null, null, null, 101,
                null, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SearchRequest(null, null, null, null, null, null, 900L, 100L, null, null, 10,
                null, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SearchRequest(null, null, null, null, null, null, null, null, 101, null, 10,
                null, false)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void blankFilterValuesAreDropped() {
        SearchRequest r = new SearchRequest(null, List.of(" ", "Denimora "), null, null, null, null, null, null,
                null, null, 10, null, false);
        assertThat(r.brands()).containsExactly("Denimora");
    }

    @Test
    void sortParsing() {
        assertThat(SortOption.parse(null)).isEqualTo(SortOption.RELEVANCE);
        assertThat(SortOption.parse("price_asc")).isEqualTo(SortOption.PRICE_ASC);
        assertThat(SortOption.parse(" Newest ")).isEqualTo(SortOption.NEWEST);
        assertThatThrownBy(() -> SortOption.parse("cheapest")).isInstanceOf(IllegalArgumentException.class);
    }
}
