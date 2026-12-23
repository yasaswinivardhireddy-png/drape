package io.github.yasaswinivardhireddy.drape.inventory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Flash-sale stock in Redis. Every key carries the hash tag {@code {fs}}, so in a Redis Cluster they all
 * live in one slot and the multi-key Lua scripts stay atomic (the trade-off: sale stock is served by one
 * shard; a sale large enough to need more would partition SKUs into several tags).
 */
@Component
public class StockReservations {

    static final String EXPIRY = "resv:{fs}:expiry";

    private final StringRedisTemplate redis;
    private final RedisScript<Long> reserve;
    private final RedisScript<Long> release;
    private final RedisScript<Long> commit;

    public StockReservations(StringRedisTemplate redis,
                             @Qualifier("reserveScript") RedisScript<Long> reserve,
                             @Qualifier("releaseScript") RedisScript<Long> release,
                             @Qualifier("commitScript") RedisScript<Long> commit) {
        this.redis = redis;
        this.reserve = reserve;
        this.release = release;
        this.commit = commit;
    }

    static String stockKey(String skuId) {
        return "stock:{fs}:" + skuId;
    }

    static String reservationKey(long orderId) {
        return "resv:{fs}:" + orderId;
    }

    /**
     * Atomically takes {@code qtyBySku} out of stock for the order, for all SKUs or none.
     */
    public ReserveOutcome reserve(long orderId, Map<String, Integer> qtyBySku, Instant deadline) {
        List<String> skus = new ArrayList<>(qtyBySku.keySet());
        List<String> keys = new ArrayList<>(skus.size() + 2);
        keys.add(reservationKey(orderId));
        keys.add(EXPIRY);
        List<String> args = new ArrayList<>(skus.size() + 2);
        args.add(Long.toString(orderId));
        args.add(Long.toString(deadline.toEpochMilli()));
        for (String sku : skus) {
            keys.add(stockKey(sku));
            args.add(Integer.toString(qtyBySku.get(sku)));
        }
        long r = redis.execute(reserve, keys, args.toArray());
        if (r == 1) {
            return ReserveOutcome.reserved();
        }
        if (r == 2) {
            return ReserveOutcome.alreadyReserved();
        }
        return ReserveOutcome.insufficient(skus.get((int) (-r) - 1));
    }

    /** Puts an order's held units back. Idempotent. @return number of SKUs returned to stock */
    public long release(long orderId) {
        Long n = redis.execute(release, List.of(reservationKey(orderId), EXPIRY), Long.toString(orderId));
        return n == null ? 0 : n;
    }

    /** The order is paid: keep its units sold and drop the hold. Idempotent. */
    public void commit(long orderId) {
        redis.execute(commit, List.of(reservationKey(orderId), EXPIRY), Long.toString(orderId));
    }

    public void setStock(String skuId, int qty) {
        redis.opsForValue().set(stockKey(skuId), Integer.toString(qty));
    }

    /** @return available units, or -1 if the SKU is not on sale */
    public long available(String skuId) {
        String v = redis.opsForValue().get(stockKey(skuId));
        return v == null ? -1 : Long.parseLong(v);
    }

    public List<Long> expiredBefore(Instant now, int limit) {
        Set<String> ids = redis.opsForZSet().rangeByScore(EXPIRY, Double.NEGATIVE_INFINITY, now.toEpochMilli(), 0,
                limit);
        return ids == null ? List.of() : ids.stream().map(Long::parseLong).toList();
    }

    public List<Long> allHeldOrders() {
        Set<String> ids = redis.opsForZSet().range(EXPIRY, 0, -1);
        return ids == null ? List.of() : ids.stream().map(Long::parseLong).toList();
    }

    /** SKU to units held for the order (empty once released or committed). */
    public Map<String, Integer> held(long orderId) {
        Map<Object, Object> raw = redis.opsForHash().entries(reservationKey(orderId));
        Map<String, Integer> out = new LinkedHashMap<>();
        raw.forEach((k, v) -> out.put(k.toString().substring("stock:{fs}:".length()), Integer.parseInt(v.toString())));
        return out;
    }

    public record ReserveOutcome(Status status, String shortSku) {

        public enum Status { RESERVED, ALREADY_RESERVED, INSUFFICIENT }

        static ReserveOutcome reserved() {
            return new ReserveOutcome(Status.RESERVED, null);
        }

        static ReserveOutcome alreadyReserved() {
            return new ReserveOutcome(Status.ALREADY_RESERVED, null);
        }

        static ReserveOutcome insufficient(String sku) {
            return new ReserveOutcome(Status.INSUFFICIENT, sku);
        }

        public boolean ok() {
            return status != Status.INSUFFICIENT;
        }
    }
}
