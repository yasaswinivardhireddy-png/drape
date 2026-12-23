package io.github.yasaswinivardhireddy.drape.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.yasaswinivardhireddy.drape.support.IntegrationTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxRelayIT extends IntegrationTest {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper json;

    @Autowired
    TransactionTemplate tx;

    @Test
    void everyCatalogWriteReachesKafkaOnceKeyedByStyleInVersionOrder() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(newStyle(999, 5).id());
        }
        // interleave writes across styles: per-style order must survive the 6 partitions
        for (int round = 0; round < 10; round++) {
            for (long id : ids) {
                catalog.patch(id, new StylePatch(null, null, null, (900L - round) * 100, round, null));
            }
        }
        catalog.setStock(Sku.idFor(ids.get(0), "Black", "M"), 0);
        catalog.delete(ids.get(1));

        Map<Long, List<Long>> versionsByStyle = consumeUntil(ids, Duration.ofSeconds(60));
        for (long id : ids) {
            List<Long> versions = versionsByStyle.get(id);
            long expected = id == ids.get(0) || id == ids.get(1) ? 12 : 11;
            assertThat(versions).as("style %d", id).hasSize((int) expected);
            for (int i = 0; i < versions.size(); i++) {
                assertThat(versions.get(i)).as("style %d event %d", id, i).isEqualTo(i + 1L);
            }
        }
        await(Duration.ofSeconds(10), "outbox drained", () ->
                jdbc.queryForObject("select count(*) from outbox where published_at is null", Long.class) == 0);
    }

    @Test
    void writeAndEventCommitOrRollBackTogether() {
        long id = newStyle(999, 5).id();
        long events = jdbc.queryForObject("select count(*) from outbox where aggregate_id = ?", Long.class, id);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            catalog.patch(id, new StylePatch("Renamed", null, null, null, null, null));
            throw new IllegalStateException("boom after the write");
        })).hasMessageContaining("boom");
        assertThat(jdbc.queryForObject("select name from style where id = ?", String.class, id))
                .doesNotContain("Renamed");
        assertThat(jdbc.queryForObject("select version from style where id = ?", Long.class, id)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select count(*) from outbox where aggregate_id = ?", Long.class, id))
                .isEqualTo(events);
    }

    private Map<Long, List<Long>> consumeUntil(List<Long> ids, Duration timeout) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaBootstrap());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, unique("outbox-it-"));
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        Map<Long, List<Long>> out = new java.util.HashMap<>();
        Set<String> keys = new HashSet<>();
        ids.forEach(id -> keys.add(id.toString()));
        long deadline = System.nanoTime() + timeout.toNanos();
        try (KafkaConsumer<String, String> c = new KafkaConsumer<>(p)) {
            c.subscribe(List.of("catalog.changes"));
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> r : c.poll(Duration.ofMillis(200))) {
                    if (!keys.contains(r.key())) {
                        continue;
                    }
                    JsonNode e = readTree(r.value());
                    assertThat(e.path("styleId").asText()).isEqualTo(r.key());
                    out.computeIfAbsent(e.path("styleId").asLong(), k -> new ArrayList<>())
                            .add(e.path("version").asLong());
                }
                if (out.size() == ids.size() && out.values().stream().mapToInt(List::size).sum() >= 57) {
                    break;
                }
            }
        }
        return out;
    }

    private JsonNode readTree(String s) {
        try {
            return json.readTree(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
