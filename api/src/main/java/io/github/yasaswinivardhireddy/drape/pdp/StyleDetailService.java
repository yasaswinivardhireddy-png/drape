package io.github.yasaswinivardhireddy.drape.pdp;

import io.github.yasaswinivardhireddy.drape.catalog.CatalogRepository;
import io.github.yasaswinivardhireddy.drape.common.ApiException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Optional;
import java.util.Random;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Product page reads: cache-aside over Redis.
 *
 * <p>On a miss, concurrent requests for the same style in this process share one load (single flight), and
 * across processes only the holder of a short Redis lock rebuilds the entry; the others wait briefly for it
 * to appear. Without this, a popular product whose entry expires during a sale sends every concurrent
 * request to PostgreSQL at once (a cache stampede).
 */
@Service
public class StyleDetailService {

    private final PdpCache cache;
    private final CatalogRepository catalog;
    private final JitteredTtl ttl;
    private final SingleFlight<Long, Optional<StyleDetail>> flights = new SingleFlight<>();
    private final int waitAttempts;
    private final Duration waitStep;
    private final Counter hits;
    private final Counter misses;
    private final Counter coalesced;
    private final Counter dbLoads;

    public StyleDetailService(PdpCache cache, CatalogRepository catalog, MeterRegistry meters,
                              @Value("${drape.pdp.ttl:10m}") Duration baseTtl,
                              @Value("${drape.pdp.ttl-jitter:0.1}") double jitter,
                              @Value("${drape.pdp.lock-wait-attempts:20}") int waitAttempts,
                              @Value("${drape.pdp.lock-wait-step:10ms}") Duration waitStep) {
        this.cache = cache;
        this.catalog = catalog;
        this.ttl = new JitteredTtl(baseTtl, jitter, new Random());
        this.waitAttempts = waitAttempts;
        this.waitStep = waitStep;
        this.hits = Counter.builder("drape.pdp.cache").tag("result", "hit").register(meters);
        this.misses = Counter.builder("drape.pdp.cache").tag("result", "miss").register(meters);
        this.coalesced = Counter.builder("drape.pdp.cache").tag("result", "coalesced").register(meters);
        this.dbLoads = Counter.builder("drape.pdp.db.loads").register(meters);
    }

    public StyleDetail get(long id) {
        Optional<StyleDetail> cached = cache.get(id);
        if (cached.isPresent()) {
            hits.increment();
            return cached.get();
        }
        SingleFlight.Result<Optional<StyleDetail>> r = flights.run(id, () -> loadThroughLock(id));
        (r.shared() ? coalesced : misses).increment();
        return r.value().orElseThrow(() -> ApiException.notFound("style " + id));
    }

    private Optional<StyleDetail> loadThroughLock(long id) {
        Optional<String> token = cache.tryLock(id);
        if (token.isPresent()) {
            try {
                Optional<StyleDetail> loaded = load(id);
                loaded.ifPresent(d -> cache.putIfFresh(d, ttl.next()));
                return loaded;
            } finally {
                cache.unlock(id, token.get());
            }
        }
        // another instance is rebuilding this entry: wait for it rather than piling onto the database
        for (int i = 1; i <= waitAttempts; i++) {
            sleep(waitStep.multipliedBy(Math.min(i, 5)));
            Optional<StyleDetail> c = cache.get(id);
            if (c.isPresent()) {
                return c;
            }
        }
        return load(id);
    }

    private Optional<StyleDetail> load(long id) {
        dbLoads.increment();
        return catalog.find(id).map(StyleDetail::from);
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
