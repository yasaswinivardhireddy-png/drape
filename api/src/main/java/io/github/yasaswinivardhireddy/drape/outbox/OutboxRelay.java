package io.github.yasaswinivardhireddy.drape.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes outbox rows to Kafka in id order, keyed by style id (so all events of a style land on one
 * partition, in order). One relay runs at a time across all API instances, through a transaction-scoped
 * PostgreSQL advisory lock. A row is marked published only after Kafka acknowledged it; a crash in between
 * re-sends it, which consumers tolerate because events are versioned.
 */
@Component
@ConditionalOnProperty(name = "drape.outbox.relay-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final long LOCK_ID = 0x0D12A9E;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> kafka;
    private final String topic;
    private final int batchSize;
    private final Counter published;

    public OutboxRelay(JdbcTemplate jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka,
                       @Value("${drape.catalog.topic}") String topic,
                       @Value("${drape.outbox.batch-size:1000}") int batchSize, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.kafka = kafka;
        this.topic = topic;
        this.batchSize = batchSize;
        this.published = Counter.builder("drape.outbox.published").register(meters);
    }

    @Scheduled(fixedDelayString = "${drape.outbox.poll-interval:100ms}")
    public void drain() {
        try {
            while (relayOnce() == batchSize) {
                // keep going while there is a full backlog
            }
        } catch (RuntimeException e) {
            log.warn("outbox relay failed, will retry: {}", e.toString());
        }
    }

    /** Publishes one batch; returns how many rows were published. */
    public int relayOnce() {
        Integer n = tx.execute(status -> {
            Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean.class, LOCK_ID);
            if (!Boolean.TRUE.equals(locked)) {
                return 0;
            }
            List<Row> rows = jdbc.query(
                    "SELECT id, aggregate_id, payload FROM outbox WHERE published_at IS NULL ORDER BY id LIMIT ?",
                    (rs, i) -> new Row(rs.getLong(1), rs.getLong(2), rs.getString(3)), batchSize);
            if (rows.isEmpty()) {
                return 0;
            }
            List<CompletableFuture<SendResult<String, String>>> acks = new ArrayList<>(rows.size());
            for (Row r : rows) {
                acks.add(kafka.send(topic, Long.toString(r.aggregateId()), r.payload()));
            }
            kafka.flush();
            for (CompletableFuture<SendResult<String, String>> ack : acks) {
                try {
                    ack.get(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                } catch (Exception e) {
                    throw new IllegalStateException("kafka send failed", e);
                }
            }
            Long[] ids = rows.stream().map(Row::id).toArray(Long[]::new);
            // mark exactly the rows that were sent: ids do not commit in sequence order
            jdbc.update("UPDATE outbox SET published_at = now() WHERE id = ANY(?)",
                    ps -> ps.setArray(1, ps.getConnection().createArrayOf("bigint", ids)));
            return rows.size();
        });
        int count = n == null ? 0 : n;
        published.increment(count);
        return count;
    }

    private record Row(long id, long aggregateId, String payload) {
    }
}
