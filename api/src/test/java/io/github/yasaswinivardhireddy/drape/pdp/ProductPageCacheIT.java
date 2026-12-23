package io.github.yasaswinivardhireddy.drape.pdp;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.yasaswinivardhireddy.drape.catalog.StylePatch;
import io.github.yasaswinivardhireddy.drape.support.IntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;

class ProductPageCacheIT extends IntegrationTest {

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    MeterRegistry meters;

    private double dbLoads() {
        return meters.counter("drape.pdp.db.loads").count();
    }

    /** The creation event has been consumed once its version is remembered in Redis. */
    private void awaitInvalidation(long id, long version) throws InterruptedException {
        await(Duration.ofSeconds(30), "invalidation of v" + version, () -> {
            String v = redis.opsForValue().get("pdp:minver:" + id);
            return v != null && Long.parseLong(v) >= version;
        });
    }

    @Test
    void secondReadIsServedFromRedisWithATtl() throws Exception {
        long id = newStyle(1299, 3).id();
        awaitInvalidation(id, 1);
        double before = dbLoads();

        var first = http.getForEntity("/v1/styles/" + id, StyleDetail.class);
        var second = http.getForEntity("/v1/styles/" + id, StyleDetail.class);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(dbLoads() - before).isEqualTo(1);
        long ttl = redis.getExpire("pdp:" + id);
        assertThat(ttl).isBetween(500L, 660L); // 10 min +/- 10% jitter
    }

    @Test
    void catalogChangeEventInvalidatesTheCachedPage() throws Exception {
        long id = newStyle(1299, 3).id();
        awaitInvalidation(id, 1);
        assertThat(http.getForObject("/v1/styles/" + id, StyleDetail.class).pricePaise()).isEqualTo(1299_00);

        catalog.patch(id, new StylePatch(null, null, null, 999_00L, null, null));

        await(Duration.ofSeconds(30), "new price on the product page",
                () -> http.getForObject("/v1/styles/" + id, StyleDetail.class).pricePaise() == 999_00);
        assertThat(http.getForObject("/v1/styles/" + id, StyleDetail.class).version()).isEqualTo(2);
    }

    @Test
    void stampedeOnAColdKeyLoadsFromPostgresOnce() throws Exception {
        long id = newStyle(1299, 3).id();
        awaitInvalidation(id, 1);
        double before = dbLoads();
        CountDownLatch start = new CountDownLatch(1);
        List<Future<StyleDetail>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 200; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return http.getForObject("/v1/styles/" + id, StyleDetail.class);
                }));
            }
            start.countDown();
            for (Future<StyleDetail> f : futures) {
                assertThat(f.get().id()).isEqualTo(id);
            }
        }
        assertThat(dbLoads() - before).isEqualTo(1);
    }

    @Test
    void unknownStyleIs404() {
        assertThat(http.getForEntity("/v1/styles/987654321", String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }
}
