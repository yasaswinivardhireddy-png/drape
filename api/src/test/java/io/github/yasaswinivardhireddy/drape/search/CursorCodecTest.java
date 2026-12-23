package io.github.yasaswinivardhireddy.drape.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.Test;

class CursorCodecTest {

    ObjectMapper json = new ObjectMapper();
    CursorCodec codec = new CursorCodec(json);

    @Test
    void roundTrips() {
        ArrayNode values = json.createArrayNode().add(12.5).add(90).add(1234567L);
        String c = codec.encode(SortOption.RELEVANCE, values);
        assertThat(c).matches("[A-Za-z0-9_-]+");
        assertThat(codec.decode(c, SortOption.RELEVANCE)).hasToString(values.toString());
    }

    @Test
    void cursorFromAnotherSortIsRejected() {
        String c = codec.encode(SortOption.PRICE_ASC, json.createArrayNode().add(100).add(1));
        assertThatThrownBy(() -> codec.decode(c, SortOption.PRICE_DESC)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void wrongArityIsRejected() {
        String c = codec.encode(SortOption.PRICE_ASC, json.createArrayNode().add(100));
        assertThatThrownBy(() -> codec.decode(c, SortOption.PRICE_ASC)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void garbageIsRejected() {
        assertThatThrownBy(() -> codec.decode("!!!", SortOption.PRICE_ASC))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("malformed cursor");
        String objects = codec.encode(SortOption.PRICE_ASC, json.createArrayNode().add(json.createObjectNode())
                .add(1));
        assertThatThrownBy(() -> codec.decode(objects, SortOption.PRICE_ASC))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
