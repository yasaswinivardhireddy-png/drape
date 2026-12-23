package io.github.yasaswinivardhireddy.drape.checkout;

import io.github.yasaswinivardhireddy.drape.inventory.StockReservations;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Checks, per SKU on sale, that no unit was created or lost:
 *
 * <pre>
 *   available in Redis + held for unpaid orders + sold (PAID or CONFIRMED orders) == initial stock
 *   catalog stock == initial stock - CONFIRMED units
 * </pre>
 *
 * and that nothing was oversold (sold &lt;= initial, available &gt;= 0).
 */
@Service
public class StockReconciler {

    private static final Logger log = LoggerFactory.getLogger(StockReconciler.class);

    private final JdbcTemplate jdbc;
    private final OrderRepository orders;
    private final StockReservations reservations;
    private final AtomicInteger lastOk = new AtomicInteger(1);

    public StockReconciler(JdbcTemplate jdbc, OrderRepository orders, StockReservations reservations,
                           MeterRegistry meters) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.reservations = reservations;
        Gauge.builder("drape.reconcile.ok", lastOk, AtomicInteger::get).register(meters);
    }

    @Scheduled(fixedDelayString = "${drape.checkout.reconcile-interval:30s}")
    public void scheduled() {
        try {
            Report r = reconcile();
            if (!r.ok()) {
                log.error("stock reconciliation FAILED: {}", r.skus().stream().filter(s -> !s.ok()).toList());
            }
        } catch (RuntimeException e) {
            log.warn("reconciliation failed to run: {}", e.toString());
        }
    }

    public Report reconcile() {
        Map<String, Integer> initial = new LinkedHashMap<>();
        Map<String, Integer> catalogStock = new HashMap<>();
        jdbc.query("""
                SELECT f.sku_id, f.initial_qty, k.stock FROM flash_sale_stock f JOIN sku k ON k.sku_id = f.sku_id
                ORDER BY f.sku_id""", rs -> {
            initial.put(rs.getString(1), rs.getInt(2));
            catalogStock.put(rs.getString(1), rs.getInt(3));
        });
        Map<String, Long> sold = orders.unitsBySku(List.of(OrderState.PAID, OrderState.CONFIRMED));
        Map<String, Long> confirmed = orders.unitsBySku(List.of(OrderState.CONFIRMED));
        Map<String, Long> held = new HashMap<>();
        for (Long orderId : reservations.allHeldOrders()) {
            Optional<OrderState> st = orders.state(orderId);
            if (st.isPresent() && OrderState.SOLD.contains(st.get())) {
                continue; // paid but hold not yet dropped: already counted as sold
            }
            reservations.held(orderId).forEach((sku, q) -> held.merge(sku, (long) q, Long::sum));
        }
        List<SkuReport> skus = new ArrayList<>();
        for (Map.Entry<String, Integer> e : initial.entrySet()) {
            String sku = e.getKey();
            long init = e.getValue();
            long available = reservations.available(sku);
            long h = held.getOrDefault(sku, 0L);
            long s = sold.getOrDefault(sku, 0L);
            long c = confirmed.getOrDefault(sku, 0L);
            long cat = catalogStock.get(sku);
            boolean balanced = available + h + s == init;
            boolean catalogOk = cat == init - c;
            boolean oversold = s > init || available < 0;
            skus.add(new SkuReport(sku, init, available, h, s, c, cat, balanced && catalogOk && !oversold,
                    oversold));
        }
        boolean ok = skus.stream().allMatch(SkuReport::ok);
        lastOk.set(ok ? 1 : 0);
        return new Report(ok, skus);
    }

    public record Report(boolean ok, List<SkuReport> skus) {
    }

    public record SkuReport(String skuId, long initial, long available, long held, long sold, long confirmed,
                            long catalogStock, boolean ok, boolean oversold) {
    }
}
