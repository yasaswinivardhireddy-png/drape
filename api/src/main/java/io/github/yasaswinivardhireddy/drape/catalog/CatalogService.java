package io.github.yasaswinivardhireddy.drape.catalog;

import io.github.yasaswinivardhireddy.drape.common.ApiException;
import io.github.yasaswinivardhireddy.drape.outbox.OutboxWriter;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * All catalog writes. Each one locks the style row, bumps its version and appends a full snapshot event to
 * the outbox in the same transaction.
 */
@Service
public class CatalogService {

    private final CatalogRepository repo;
    private final OutboxWriter outbox;
    private final Clock clock;

    public CatalogService(CatalogRepository repo, OutboxWriter outbox, Clock clock) {
        this.repo = repo;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional
    public Style create(StyleDraft draft) {
        return createAll(List.of(draft)).getFirst();
    }

    @Transactional
    public List<Style> createAll(List<StyleDraft> drafts) {
        List<Long> ids = repo.allocateIds(drafts.size());
        Instant now = clock.instant();
        List<Style> styles = new ArrayList<>(drafts.size());
        List<Sku> skus = new ArrayList<>();
        for (int i = 0; i < drafts.size(); i++) {
            Style s = toStyle(ids.get(i), drafts.get(i), now);
            styles.add(s);
            skus.addAll(s.skus());
        }
        repo.insertStyles(styles);
        repo.insertSkus(skus);
        outbox.appendAll(styles.stream().map(s -> upserted(s, now)).toList());
        return styles;
    }

    @Transactional
    public Style patch(long id, StylePatch p) {
        Style cur = repo.findForUpdate(id).orElseThrow(() -> ApiException.notFound("style " + id));
        long mrp = p.mrpPaise() != null ? p.mrpPaise() : cur.mrpPaise();
        long price = p.pricePaise() != null ? p.pricePaise() : cur.pricePaise();
        if (price > mrp) {
            throw ApiException.badRequest("price_above_mrp", "selling price cannot exceed MRP");
        }
        Instant now = clock.instant();
        Style next = new Style(id, p.name() != null ? p.name() : cur.name(), cur.brand(), cur.category(),
                cur.gender(), p.description() != null ? p.description() : cur.description(), mrp, price,
                p.attributes() != null ? p.attributes() : cur.attributes(),
                p.popularity() != null ? p.popularity() : cur.popularity(), cur.version() + 1, cur.createdAt(), now,
                cur.skus());
        repo.update(next);
        outbox.append(upserted(next, now));
        return next;
    }

    @Transactional
    public Style setStock(String skuId, int stock) {
        if (stock < 0) {
            throw ApiException.badRequest("invalid_stock", "stock cannot be negative");
        }
        Sku sku = repo.findSku(skuId).orElseThrow(() -> ApiException.notFound("sku " + skuId));
        Style cur = repo.findForUpdate(sku.styleId()).orElseThrow(() -> ApiException.notFound("style"));
        repo.setStock(skuId, stock);
        return bump(cur);
    }

    /**
     * Takes sold units out of catalog stock. Styles are locked in id order so concurrent orders cannot
     * deadlock on each other.
     */
    @Transactional
    public void recordSale(Map<String, Integer> qtyBySku) {
        Map<Long, List<String>> byStyle = new TreeMap<>();
        for (String skuId : qtyBySku.keySet()) {
            Sku sku = repo.findSku(skuId).orElseThrow(() -> ApiException.notFound("sku " + skuId));
            byStyle.computeIfAbsent(sku.styleId(), k -> new ArrayList<>()).add(skuId);
        }
        for (Map.Entry<Long, List<String>> e : byStyle.entrySet()) {
            Style cur = repo.findForUpdate(e.getKey()).orElseThrow(() -> ApiException.notFound("style"));
            for (String skuId : e.getValue()) {
                repo.decrementStock(skuId, qtyBySku.get(skuId));
            }
            bump(cur);
        }
    }

    @Transactional
    public void delete(long id) {
        Style cur = repo.findForUpdate(id).orElseThrow(() -> ApiException.notFound("style " + id));
        Instant now = clock.instant();
        repo.markDeleted(id, cur.version() + 1, now);
        outbox.append(new CatalogEvent(UUID.randomUUID().toString(), CatalogEvent.Type.STYLE_DELETED, id,
                cur.version() + 1, now, null));
    }

    private Style bump(Style cur) {
        Instant now = clock.instant();
        Style next = new Style(cur.id(), cur.name(), cur.brand(), cur.category(), cur.gender(), cur.description(),
                cur.mrpPaise(), cur.pricePaise(), cur.attributes(), cur.popularity(), cur.version() + 1,
                cur.createdAt(), now, repo.skusOf(cur.id()));
        repo.update(next);
        outbox.append(upserted(next, now));
        return next;
    }

    private static CatalogEvent upserted(Style s, Instant now) {
        return new CatalogEvent(UUID.randomUUID().toString(), CatalogEvent.Type.STYLE_UPSERTED, s.id(), s.version(),
                now, s);
    }

    static Style toStyle(long id, StyleDraft d, Instant now) {
        if (d.pricePaise() > d.mrpPaise()) {
            throw ApiException.badRequest("price_above_mrp", "selling price cannot exceed MRP");
        }
        Set<String> seen = new HashSet<>();
        List<Sku> skus = new ArrayList<>();
        for (StyleDraft.SkuDraft k : d.skus()) {
            String skuId = Sku.idFor(id, k.colour(), k.size());
            if (!seen.add(skuId)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "duplicate_sku",
                        "size " + k.size() + " in " + k.colour() + " appears twice");
            }
            skus.add(new Sku(skuId, id, k.size(), k.colour(), k.stock()));
        }
        Instant created = d.createdAt() != null ? d.createdAt() : now;
        return new Style(id, d.name(), d.brand(), d.category(), d.gender(),
                d.description() == null ? "" : d.description(), d.mrpPaise(), d.pricePaise(),
                d.attributes() == null ? Map.of() : new LinkedHashMap<>(d.attributes()), d.popularity(), 1, created,
                now, skus);
    }
}
