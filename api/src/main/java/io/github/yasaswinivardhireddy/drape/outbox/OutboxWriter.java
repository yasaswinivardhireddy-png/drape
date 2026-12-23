package io.github.yasaswinivardhireddy.drape.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.yasaswinivardhireddy.drape.catalog.CatalogEvent;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Appends events to the outbox table. MANDATORY propagation: an event may only be written inside the
 * transaction that makes the change it describes, so the change and its event commit or roll back together.
 */
@Component
public class OutboxWriter {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public OutboxWriter(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(CatalogEvent event) {
        appendAll(List.of(event));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendAll(List<CatalogEvent> events) {
        jdbc.batchUpdate("INSERT INTO outbox (aggregate_id, event_type, payload) VALUES (?, ?, ?)", events, 1000,
                (ps, e) -> {
                    ps.setLong(1, e.styleId());
                    ps.setString(2, e.type().name());
                    ps.setString(3, serialize(e));
                });
    }

    private String serialize(CatalogEvent e) {
        try {
            return json.writeValueAsString(e);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
