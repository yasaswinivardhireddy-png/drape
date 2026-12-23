package io.github.yasaswinivardhireddy.drape.pdp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.yasaswinivardhireddy.drape.catalog.CatalogRepository;
import io.github.yasaswinivardhireddy.drape.catalog.Sku;
import io.github.yasaswinivardhireddy.drape.catalog.Style;
import io.github.yasaswinivardhireddy.drape.common.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class StyleDetailServiceTest {

    PdpCache cache = mock(PdpCache.class);
    CatalogRepository catalog = mock(CatalogRepository.class);
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    StyleDetailService service = new StyleDetailService(cache, catalog, meters, Duration.ofMinutes(10), 0.1, 5,
            Duration.ofMillis(1));

    static Style style(long id) {
        Instant t = Instant.parse("2025-01-01T00:00:00Z");
        return new Style(id, "Slim Fit Jeans", "Denimora", "Jeans", "Men", "", 299_900, 179_900, Map.of(), 10, 3, t,
                t, List.of(new Sku(Sku.idFor(id, "Blue", "32"), id, "32", "Blue", 4),
                        new Sku(Sku.idFor(id, "Blue", "34"), id, "34", "Blue", 0)));
    }

    double count(String result) {
        return meters.counter("drape.pdp.cache", "result", result).count();
    }

    @Test
    void hitNeverTouchesTheDatabase() {
        StyleDetail d = StyleDetail.from(style(1));
        when(cache.get(1)).thenReturn(Optional.of(d));
        assertThat(service.get(1)).isSameAs(d);
        verify(catalog, never()).find(any(Long.class));
        assertThat(count("hit")).isEqualTo(1);
    }

    @Test
    void missLoadsUnderTheLockAndFillsTheCache() {
        when(cache.get(1)).thenReturn(Optional.empty());
        when(cache.tryLock(1)).thenReturn(Optional.of("tok"));
        when(catalog.find(1L)).thenReturn(Optional.of(style(1)));
        StyleDetail d = service.get(1);
        assertThat(d.discountPercent()).isEqualTo(40);
        assertThat(d.sizes()).extracting(StyleDetail.SizeAvailability::inStock).containsExactly(true, false);
        verify(cache).putIfFresh(eq(d), any(Duration.class));
        verify(cache).unlock(1, "tok");
        assertThat(count("miss")).isEqualTo(1);
    }

    @Test
    void lockIsReleasedEvenIfTheLoadFails() {
        when(cache.get(1)).thenReturn(Optional.empty());
        when(cache.tryLock(1)).thenReturn(Optional.of("tok"));
        when(catalog.find(1L)).thenThrow(new IllegalStateException("db down"));
        assertThatThrownBy(() -> service.get(1)).hasMessage("db down");
        verify(cache).unlock(1, "tok");
    }

    @Test
    void withoutTheLockItWaitsForTheHolderInsteadOfLoading() {
        StyleDetail d = StyleDetail.from(style(1));
        when(cache.get(1)).thenReturn(Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(d));
        when(cache.tryLock(1)).thenReturn(Optional.empty());
        assertThat(service.get(1)).isEqualTo(d);
        verify(catalog, never()).find(any(Long.class));
    }

    @Test
    void givesUpWaitingAndLoadsIfTheHolderNeverWrites() {
        when(cache.get(1)).thenReturn(Optional.empty());
        when(cache.tryLock(1)).thenReturn(Optional.empty());
        when(catalog.find(1L)).thenReturn(Optional.of(style(1)));
        assertThat(service.get(1).id()).isEqualTo(1);
        verify(cache, times(1 + 5)).get(1);
        verify(cache, never()).putIfFresh(any(), any());
    }

    @Test
    void unknownStyleIs404() {
        when(cache.get(9)).thenReturn(Optional.empty());
        when(cache.tryLock(9)).thenReturn(Optional.of("t"));
        when(catalog.find(9L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(9)).isInstanceOf(ApiException.class);
    }

    @Test
    void concurrentMissesInOneProcessHitTheDatabaseOnce() throws Exception {
        CountDownLatch inDb = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(cache.get(1)).thenReturn(Optional.empty());
        when(cache.tryLock(1)).thenReturn(Optional.of("tok"));
        when(catalog.find(1L)).thenAnswer(inv -> {
            inDb.countDown();
            release.await();
            return Optional.of(style(1));
        });
        List<Future<StyleDetail>> fs = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            fs.add(pool.submit(() -> service.get(1)));
            assertThat(inDb.await(5, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 99; i++) {
                fs.add(pool.submit(() -> service.get(1)));
            }
            Thread.sleep(200);
            release.countDown();
            for (Future<StyleDetail> f : fs) {
                assertThat(f.get(5, TimeUnit.SECONDS).id()).isEqualTo(1);
            }
        }
        verify(catalog, times(1)).find(1L);
        assertThat(count("coalesced")).isEqualTo(99);
    }
}
