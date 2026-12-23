package io.github.yasaswinivardhireddy.drape.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

class SearchServiceTest {

    ObjectMapper json = new ObjectMapper();
    EsClient es = mock(EsClient.class);
    SearchService service = new SearchService(es, json);

    static final String RESPONSE = """
            {"took": 7, "hits": {"total": {"value": 2},
              "hits": [
                {"_source": {"style_id": 5, "name": "Slim Jeans", "brand": "Denimora", "category": "Jeans",
                             "gender": "Men", "mrp": 299900, "price": 179900, "discount_pct": 40,
                             "sizes": ["30", "32"], "colours": ["Blue"], "in_stock": true},
                 "sort": [179900, 5]},
                {"_source": {"style_id": 9, "name": "Skinny Jeans", "brand": "Denimora", "category": "Jeans",
                             "gender": "Women", "mrp": 199900, "price": 199900, "discount_pct": 0,
                             "sizes": ["28"], "colours": ["Black"], "in_stock": true},
                 "sort": [199900, 9]}]},
             "aggregations": {
               "brand": {"buckets": [{"key": "Denimora", "doc_count": 2}]},
               "category": {"buckets": [{"key": "Jeans", "doc_count": 2}]},
               "gender": {"buckets": []},
               "skus": {"doc_count": 9,
                        "size": {"buckets": [{"key": "32", "doc_count": 4, "styles": {"doc_count": 1}}]},
                        "colour": {"buckets": [{"key": "Blue", "doc_count": 3, "styles": {"doc_count": 1}}]}},
               "price": {"buckets": [{"key": "1000-2000", "doc_count": 2}]},
               "discount": {"buckets": [{"key": "30+", "doc_count": 1}]}}}""";

    static SearchRequest req(int pageSize, String cursor) {
        return new SearchRequest("jeens", null, null, null, null, null, null, null, null, SortOption.PRICE_ASC,
                pageSize, cursor, false);
    }

    @Test
    void mapsHitsAndFacetsAndCountsStylesNotSkus() throws Exception {
        when(es.search(any())).thenReturn(json.readTree(RESPONSE));
        SearchResponse r = service.search(req(10, null));
        assertThat(r.total()).isEqualTo(2);
        assertThat(r.tookMs()).isEqualTo(7);
        assertThat(r.hits()).extracting(SearchResponse.Hit::styleId).containsExactly(5L, 9L);
        assertThat(r.hits().getFirst().sizes()).containsExactly("30", "32");
        assertThat(r.facets().get("size")).containsEntry("32", 1L);
        assertThat(r.facets().get("brand")).containsEntry("Denimora", 2L);
        assertThat(r.nextCursor()).as("short page is the last page").isNull();
    }

    @Test
    void fullPageGetsACursorThatResumesAfterTheLastHit() throws Exception {
        when(es.search(any())).thenReturn(json.readTree(RESPONSE));
        SearchResponse first = service.search(req(2, null));
        assertThat(first.nextCursor()).isNotNull();

        ArgumentCaptor<JsonNode> sent = ArgumentCaptor.forClass(JsonNode.class);
        service.search(req(2, first.nextCursor()));
        Mockito.verify(es, Mockito.times(2)).search(sent.capture());
        assertThat(sent.getValue().path("search_after").toString()).isEqualTo("[199900,9]");
    }
}
