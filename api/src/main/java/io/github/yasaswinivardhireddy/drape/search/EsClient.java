package io.github.yasaswinivardhireddy.drape.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** A thin JSON-over-HTTP Elasticsearch client: the query DSL is built as JSON by {@link SearchQueryBuilder}. */
@Component
public class EsClient {

    private final RestClient http;
    private final String index;
    private final ObjectMapper json;

    public EsClient(@Value("${drape.search.es-url:http://localhost:9200}") String url,
                    @Value("${drape.search.index:styles}") String index,
                    @Value("${drape.search.timeout:2s}") Duration timeout,
                    ObjectMapper json) {
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(timeout);
        rf.setReadTimeout(timeout);
        this.http = RestClient.builder().baseUrl(url).requestFactory(rf).build();
        this.index = index;
        this.json = json;
    }

    public JsonNode search(JsonNode body) {
        return http.post().uri("/{index}/_search", index).contentType(MediaType.APPLICATION_JSON)
                .body(body.toString()).retrieve().body(JsonNode.class);
    }

    public JsonNode count() {
        return http.get().uri("/{index}/_count", index).retrieve().body(JsonNode.class);
    }

    /**
     * Live documents and the sum of their {@code version}: compared with PostgreSQL to prove the index has
     * converged. Deleted styles stay in the index as tombstones (so a late, older event cannot resurrect them)
     * and are excluded here.
     */
    public JsonNode checksum() {
        var body = json.createObjectNode().put("size", 0).put("track_total_hits", true);
        body.putObject("query").putObject("bool").putArray("must_not").addObject().putObject("term")
                .put("deleted", true);
        body.putObject("aggs").putObject("versions").putObject("sum").put("field", "version");
        return search(body);
    }

    public JsonNode docVersions(Iterable<Long> ids) {
        var body = json.createObjectNode();
        var arr = body.putArray("ids");
        ids.forEach(id -> arr.add(String.valueOf(id)));
        return http.post().uri("/{index}/_mget?_source_includes=version,price,deleted", index)
                .contentType(MediaType.APPLICATION_JSON).body(body.toString()).retrieve().body(JsonNode.class);
    }
}
