package io.github.yasaswinivardhireddy.drape.checkout;

import io.github.yasaswinivardhireddy.drape.catalog.CatalogService;
import io.github.yasaswinivardhireddy.drape.inventory.StockReservations;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Puts SKUs on sale: sets catalog stock, records the initial quantity for reconciliation, then publishes the
 * stock to Redis, where checkout takes it from. Loading a SKU again restarts its sale.
 */
@Service
public class FlashSaleService {

    private final CatalogService catalog;
    private final StockReservations reservations;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public FlashSaleService(CatalogService catalog, StockReservations reservations, JdbcTemplate jdbc,
                            TransactionTemplate tx) {
        this.catalog = catalog;
        this.reservations = reservations;
        this.jdbc = jdbc;
        this.tx = tx;
    }

    public void load(Map<String, Integer> stockBySku) {
        Map<String, Integer> sorted = new TreeMap<>(stockBySku);
        tx.executeWithoutResult(s -> sorted.forEach((sku, qty) -> {
            catalog.setStock(sku, qty);
            jdbc.update("""
                    INSERT INTO flash_sale_stock (sku_id, initial_qty) VALUES (?, ?)
                    ON CONFLICT (sku_id) DO UPDATE SET initial_qty = excluded.initial_qty, loaded_at = now()""",
                    sku, qty);
        }));
        sorted.forEach(reservations::setStock);
    }
}
