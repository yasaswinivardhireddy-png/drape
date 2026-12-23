package io.github.yasaswinivardhireddy.drape.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.yasaswinivardhireddy.drape.inventory.StockReservations.ReserveOutcome.Status;
import io.github.yasaswinivardhireddy.drape.support.IntegrationTest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The Lua reservation scripts against a real Redis. Order ids are far above any real order. */
class StockReservationsIT extends IntegrationTest {

    private static final AtomicLong ORDER = new AtomicLong(900_000_000L);

    @Autowired
    StockReservations reservations;

    private static Instant later() {
        return Instant.now().plusSeconds(600);
    }

    @Test
    void reservesEverySkuOrNone() {
        String a = unique("A-"), b = unique("B-");
        reservations.setStock(a, 5);
        reservations.setStock(b, 1);
        Map<String, Integer> cart = new LinkedHashMap<>();
        cart.put(a, 2);
        cart.put(b, 2);

        var out = reservations.reserve(ORDER.incrementAndGet(), cart, later());

        assertThat(out.status()).isEqualTo(Status.INSUFFICIENT);
        assertThat(out.shortSku()).isEqualTo(b);
        assertThat(reservations.available(a)).isEqualTo(5);
        assertThat(reservations.available(b)).isEqualTo(1);
    }

    @Test
    void reserveIsIdempotentPerOrderAndReleaseReturnsStockOnce() {
        String a = unique("A-");
        reservations.setStock(a, 5);
        long order = ORDER.incrementAndGet();

        assertThat(reservations.reserve(order, Map.of(a, 3), later()).status()).isEqualTo(Status.RESERVED);
        assertThat(reservations.reserve(order, Map.of(a, 3), later()).status()).isEqualTo(Status.ALREADY_RESERVED);
        assertThat(reservations.available(a)).isEqualTo(2);
        assertThat(reservations.held(order)).containsEntry(a, 3);

        assertThat(reservations.release(order)).isEqualTo(1);
        assertThat(reservations.release(order)).isZero();
        assertThat(reservations.available(a)).isEqualTo(5);
    }

    @Test
    void commitKeepsUnitsSoldAndDropsTheHold() {
        String a = unique("A-");
        reservations.setStock(a, 5);
        long order = ORDER.incrementAndGet();
        reservations.reserve(order, Map.of(a, 2), later());
        assertThat(reservations.expiredBefore(later().plusSeconds(1), 100_000)).contains(order);

        reservations.commit(order);

        assertThat(reservations.held(order)).isEmpty();
        assertThat(reservations.allHeldOrders()).doesNotContain(order);
        assertThat(reservations.release(order)).isZero();
        assertThat(reservations.available(a)).isEqualTo(3);
    }

    @Test
    void neverOversellsUnderConcurrency() throws Exception {
        String a = unique("A-"), b = unique("B-");
        reservations.setStock(a, 100);
        reservations.setStock(b, 60);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Long>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 2000; i++) {
                int n = i;
                results.add(pool.submit(() -> {
                    start.await();
                    Map<String, Integer> cart = n % 3 == 0 ? Map.of(a, 1, b, 1) : Map.of(a, 1);
                    long order = ORDER.incrementAndGet();
                    return reservations.reserve(order, cart, later()).status() == Status.RESERVED ? order : -1L;
                }));
            }
            start.countDown();
            List<Long> held = new ArrayList<>();
            for (Future<Long> f : results) {
                if (f.get() > 0) {
                    held.add(f.get());
                }
            }
            assertThat(held).hasSize(100);
            assertThat(reservations.available(a)).isZero();
            long heldB = held.stream().filter(o -> reservations.held(o).containsKey(b)).count();
            assertThat(reservations.available(b)).isEqualTo(60 - heldB);
            held.forEach(reservations::release);
        }
        assertThat(reservations.available(a)).isEqualTo(100);
        assertThat(reservations.available(b)).isEqualTo(60);
    }
}
