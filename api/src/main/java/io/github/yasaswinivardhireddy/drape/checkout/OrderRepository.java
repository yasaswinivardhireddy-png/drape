package io.github.yasaswinivardhireddy.drape.checkout;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.yasaswinivardhireddy.drape.pricing.Adjustment;
import io.github.yasaswinivardhireddy.drape.pricing.PriceBreakdown;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class OrderRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public OrderRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Claims the idempotency key. @return the new order id, or empty if the key was already used */
    public Optional<Long> insertIfAbsent(String userId, String key, String requestHash) {
        return jdbc.queryForList("""
                INSERT INTO orders (user_id, idempotency_key, request_hash, state) VALUES (?, ?, ?, 'CREATED')
                ON CONFLICT (user_id, idempotency_key) DO NOTHING RETURNING id""", Long.class, userId, key,
                requestHash).stream().findFirst();
    }

    public Optional<KeyedOrder> findByKey(String userId, String key) {
        return jdbc.query("SELECT id, request_hash FROM orders WHERE user_id = ? AND idempotency_key = ?",
                (rs, i) -> new KeyedOrder(rs.getLong(1), rs.getString(2)), userId, key).stream().findFirst();
    }

    @Transactional
    public void savePricing(long orderId, List<OrderView.Line> lines, PriceBreakdown price) {
        jdbc.batchUpdate("INSERT INTO order_line (order_id, sku_id, qty, unit_price_paise) VALUES (?, ?, ?, ?)",
                lines, lines.size(), (ps, l) -> {
                    ps.setLong(1, orderId);
                    ps.setString(2, l.skuId());
                    ps.setInt(3, l.qty());
                    ps.setLong(4, l.unitPricePaise());
                });
        jdbc.update("UPDATE orders SET mrp_paise = ?, payable_paise = ?, pricing = ?::jsonb WHERE id = ?",
                price.mrpTotal().paise(), price.payable().paise(), write(price.adjustments()), orderId);
    }

    /**
     * Compare-and-set transition, validated against {@link OrderStateMachine}.
     *
     * @return false if the order was no longer in {@code from} (someone else moved it first)
     */
    @Transactional
    public boolean transition(long orderId, OrderState from, OrderStateMachine.Event event, String reason) {
        OrderState to = OrderStateMachine.require(from, event);
        int n = jdbc.update("""
                UPDATE orders SET state = ?, failure_reason = coalesce(?, failure_reason), updated_at = now()
                WHERE id = ? AND state = ?""", to.name(), reason, orderId, from.name());
        if (n == 1) {
            jdbc.update("INSERT INTO order_transition (order_id, from_state, to_state, reason) VALUES (?, ?, ?, ?)",
                    orderId, from.name(), to.name(), reason);
        }
        return n == 1;
    }

    public void setReservedUntil(long orderId, Instant until) {
        jdbc.update("UPDATE orders SET reserved_until = ? WHERE id = ?", Timestamp.from(until), orderId);
    }

    public Optional<OrderState> state(long orderId) {
        return jdbc.queryForList("SELECT state FROM orders WHERE id = ?", String.class, orderId).stream()
                .findFirst().map(OrderState::valueOf);
    }

    public Optional<OrderView> find(long orderId) {
        List<OrderView.Line> lines = jdbc.query(
                "SELECT sku_id, qty, unit_price_paise FROM order_line WHERE order_id = ? ORDER BY sku_id",
                (rs, i) -> new OrderView.Line(rs.getString(1), rs.getInt(2), rs.getLong(3)), orderId);
        return jdbc.query("""
                SELECT id, user_id, state, mrp_paise, payable_paise, pricing::text, failure_reason, reserved_until,
                       created_at
                FROM orders WHERE id = ?""", (rs, i) -> {
            Timestamp until = rs.getTimestamp(8);
            return new OrderView(rs.getLong(1), rs.getString(2), OrderState.valueOf(rs.getString(3)), lines,
                    (Long) rs.getObject(4), (Long) rs.getObject(5), read(rs.getString(6)), rs.getString(7),
                    until == null ? null : until.toInstant(), rs.getTimestamp(9).toInstant());
        }, orderId).stream().findFirst();
    }

    public List<Long> createdBefore(Instant before, int limit) {
        return jdbc.queryForList("SELECT id FROM orders WHERE state = 'CREATED' AND created_at < ? ORDER BY id LIMIT ?",
                Long.class, Timestamp.from(before), limit);
    }

    /** Units per SKU in orders currently in one of {@code states}. */
    public Map<String, Long> unitsBySku(List<OrderState> states) {
        Map<String, Long> out = new LinkedHashMap<>();
        String in = String.join(",", states.stream().map(s -> "'" + s.name() + "'").toList());
        jdbc.query("SELECT l.sku_id, sum(l.qty) FROM order_line l JOIN orders o ON o.id = l.order_id "
                + "WHERE o.state IN (" + in + ") GROUP BY l.sku_id", rs -> {
                    out.put(rs.getString(1), rs.getLong(2));
                });
        return out;
    }

    public Map<String, Long> countByState() {
        Map<String, Long> out = new LinkedHashMap<>();
        jdbc.query("SELECT state, count(*) FROM orders GROUP BY state ORDER BY state", rs -> {
            out.put(rs.getString(1), rs.getLong(2));
        });
        return out;
    }

    /** Orders sharing a (user, idempotency key); the unique constraint should keep this at zero. */
    public long duplicateKeys() {
        Long n = jdbc.queryForObject(
                "SELECT count(*) - count(DISTINCT (user_id, idempotency_key)) FROM orders", Long.class);
        return n == null ? 0 : n;
    }

    public long paidPayableTotal() {
        Long n = jdbc.queryForObject(
                "SELECT coalesce(sum(payable_paise), 0) FROM orders WHERE state IN ('PAID', 'CONFIRMED')", Long.class);
        return n == null ? 0 : n;
    }

    private String write(List<Adjustment> a) {
        try {
            return json.writeValueAsString(a);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Adjustment> read(String s) {
        if (s == null) {
            return List.of();
        }
        try {
            return json.readValue(s, new TypeReference<List<Adjustment>>() { });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public record KeyedOrder(long id, String requestHash) {
    }
}
