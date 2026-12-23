package io.github.yasaswinivardhireddy.drape.pdp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SingleFlightTest {

    @Test
    void concurrentCallersShareOneLoad() throws Exception {
        SingleFlight<String, Integer> sf = new SingleFlight<>();
        AtomicInteger loads = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        int callers = 200;
        List<Future<SingleFlight.Result<Integer>>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            results.add(pool.submit(() -> sf.run("k", () -> {
                started.countDown();
                await(release);
                return loads.incrementAndGet();
            })));
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            for (int i = 1; i < callers; i++) {
                results.add(pool.submit(() -> sf.run("k", loads::incrementAndGet)));
            }
            Thread.sleep(200); // let the other callers join the in-flight load
            release.countDown();
            int shared = 0;
            for (Future<SingleFlight.Result<Integer>> f : results) {
                SingleFlight.Result<Integer> r = f.get(5, TimeUnit.SECONDS);
                if (r.shared()) {
                    shared++;
                    assertThat(r.value()).isEqualTo(1);
                }
            }
            assertThat(shared).isGreaterThan(0);
            // every caller either shared load #1 or ran its own after it finished: no two loads overlapped
            assertThat(loads.get()).isEqualTo(callers - shared);
        }
        assertThat(sf.inFlight()).isZero();
    }

    @Test
    void differentKeysDoNotWaitForEachOther() {
        SingleFlight<String, String> sf = new SingleFlight<>();
        String outer = sf.run("a", () -> sf.run("b", () -> "inner").value() + "+outer").value();
        assertThat(outer).isEqualTo("inner+outer");
    }

    @Test
    void failureIsPropagatedAndKeyIsFreed() {
        SingleFlight<String, String> sf = new SingleFlight<>();
        assertThatThrownBy(() -> sf.run("k", () -> {
            throw new IllegalStateException("boom");
        })).hasMessage("boom");
        assertThat(sf.inFlight()).isZero();
        assertThat(sf.run("k", () -> "ok").value()).isEqualTo("ok");
    }

    private static void await(CountDownLatch l) {
        try {
            l.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
