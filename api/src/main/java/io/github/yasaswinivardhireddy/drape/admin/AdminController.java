package io.github.yasaswinivardhireddy.drape.admin;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.yasaswinivardhireddy.drape.catalog.CatalogRepository;
import io.github.yasaswinivardhireddy.drape.catalog.CatalogService;
import io.github.yasaswinivardhireddy.drape.catalog.StyleDraft;
import io.github.yasaswinivardhireddy.drape.checkout.FlashSaleService;
import io.github.yasaswinivardhireddy.drape.checkout.OrderRepository;
import io.github.yasaswinivardhireddy.drape.checkout.ReservationSweeper;
import io.github.yasaswinivardhireddy.drape.checkout.StockReconciler;
import io.github.yasaswinivardhireddy.drape.checkout.payment.SimulatedPaymentGateway;
import io.github.yasaswinivardhireddy.drape.search.EsClient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operator endpoints used by the seed script and the end-to-end checks. Disabled unless
 * {@code drape.admin.enabled=true}; in a real deployment these sit behind internal auth.
 */
@RestController
@ConditionalOnProperty(name = "drape.admin.enabled", havingValue = "true")
public class AdminController {

    private final CatalogService catalog;
    private final CatalogRepository catalogRepo;
    private final EsClient es;
    private final FlashSaleService flashSale;
    private final StockReconciler reconciler;
    private final OrderRepository orders;
    private final SimulatedPaymentGateway payments;
    private final ReservationSweeper sweeper;

    public AdminController(CatalogService catalog, CatalogRepository catalogRepo, EsClient es,
                           FlashSaleService flashSale, StockReconciler reconciler, OrderRepository orders,
                           SimulatedPaymentGateway payments, ReservationSweeper sweeper) {
        this.catalog = catalog;
        this.catalogRepo = catalogRepo;
        this.es = es;
        this.flashSale = flashSale;
        this.reconciler = reconciler;
        this.orders = orders;
        this.payments = payments;
        this.sweeper = sweeper;
    }

    @PostMapping("/v1/admin/styles/batch")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createBatch(@RequestBody @NotEmpty @Size(max = 5000) List<@Valid StyleDraft> drafts) {
        var created = catalog.createAll(drafts);
        return Map.of("created", created.size(), "firstId", created.getFirst().id(), "lastId", created.getLast().id());
    }

    /** PostgreSQL (source of truth) vs the search index: equal when every latest version has been indexed. */
    @GetMapping("/v1/admin/catalog/checksum")
    public Map<String, Object> checksum() {
        CatalogRepository.Checksum pg = catalogRepo.checksum();
        JsonNode res = es.checksum();
        long esCount = res.path("hits").path("total").path("value").asLong();
        long esVersions = (long) res.path("aggregations").path("versions").path("value").asDouble();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pgStyles", pg.styles());
        out.put("pgVersionSum", pg.versionSum());
        out.put("esDocs", esCount);
        out.put("esVersionSum", esVersions);
        out.put("converged", pg.styles() == esCount && pg.versionSum() == esVersions);
        return out;
    }

    /** Lists styles whose indexed version or price differs from PostgreSQL. */
    @PostMapping("/v1/admin/catalog/versions")
    public Map<String, Object> compareVersions(@RequestBody List<Long> ids) {
        Map<Long, long[]> pg = catalogRepo.versionsAndPrices(ids);
        Map<Long, long[]> indexed = new LinkedHashMap<>();
        for (JsonNode d : es.docVersions(ids).path("docs")) {
            if (d.path("found").asBoolean() && !d.path("_source").path("deleted").asBoolean()) {
                indexed.put(d.path("_id").asLong(), new long[] {d.path("_source").path("version").asLong(),
                        d.path("_source").path("price").asLong()});
            }
        }
        List<Map<String, Object>> mismatches = new ArrayList<>();
        for (Long id : ids) {
            long[] p = pg.get(id);
            long[] e = indexed.get(id);
            boolean same = p == null ? e == null : e != null && p[0] == e[0] && p[1] == e[1];
            if (!same) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("styleId", id);
                m.put("pg", p == null ? null : List.of(p[0], p[1]));
                m.put("es", e == null ? null : List.of(e[0], e[1]));
                mismatches.add(m);
            }
        }
        return Map.of("checked", ids.size(), "mismatches", mismatches);
    }

    @GetMapping("/v1/admin/catalog/sample")
    public List<Long> sample(@RequestParam(defaultValue = "100") int n) {
        return catalogRepo.sampleIds(Math.min(n, 100_000));
    }

    /** Body: {@code {"skuId": units, ...}}. */
    @PostMapping("/v1/admin/flash-sale")
    public Map<String, Object> loadFlashSale(@RequestBody Map<String, Integer> stockBySku) {
        flashSale.load(stockBySku);
        return Map.of("loaded", stockBySku.size());
    }

    @GetMapping("/v1/admin/reconcile")
    public StockReconciler.Report reconcile() {
        return reconciler.reconcile();
    }

    @GetMapping("/v1/admin/orders/stats")
    public Map<String, Object> orderStats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("byState", orders.countByState());
        out.put("duplicateIdempotencyKeys", orders.duplicateKeys());
        out.put("paidPayableTotalPaise", orders.paidPayableTotal());
        return out;
    }

    @GetMapping("/v1/admin/payments/stats")
    public SimulatedPaymentGateway.Stats paymentStats() {
        return payments.stats();
    }

    @PostMapping("/v1/admin/sweep")
    public Map<String, Object> sweep() {
        return Map.of("settled", sweeper.sweep());
    }
}
