package io.github.yasaswinivardhireddy.drape.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Encodes the last hit's sort values as an opaque, URL-safe cursor for search_after. The cursor records the
 * sort it was made for; using it with another sort is rejected rather than returning a wrong page.
 */
public final class CursorCodec {

    private final ObjectMapper json;

    public CursorCodec(ObjectMapper json) {
        this.json = json;
    }

    public String encode(SortOption sort, JsonNode sortValues) {
        ObjectNode c = json.createObjectNode();
        c.put("s", sort.name());
        c.set("v", sortValues);
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(c));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public ArrayNode decode(String cursor, SortOption sort) {
        JsonNode c;
        try {
            c = json.readTree(new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalArgumentException("malformed cursor");
        }
        if (!sort.name().equals(c.path("s").asText()) || !c.path("v").isArray()
                || c.path("v").size() != sort.sortValues()) {
            throw new IllegalArgumentException("cursor does not belong to this sort");
        }
        for (JsonNode v : c.path("v")) {
            if (!v.isNumber() && !v.isTextual()) {
                throw new IllegalArgumentException("malformed cursor");
            }
        }
        return (ArrayNode) c.path("v");
    }
}
