package io.github.yasaswinivardhireddy.drape.pdp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class JitteredTtlTest {

    @Test
    void staysWithinTheJitterBandAndActuallySpreads() {
        JitteredTtl ttl = new JitteredTtl(Duration.ofMinutes(10), 0.1, new SplittableRandom(7));
        Set<Long> seen = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            long ms = ttl.next().toMillis();
            assertThat(ms).isBetween(540_000L, 660_000L);
            seen.add(ms / 1000);
        }
        assertThat(seen.size()).isGreaterThan(100);
    }

    @Test
    void zeroJitterIsTheBase() {
        assertThat(new JitteredTtl(Duration.ofSeconds(30), 0, new SplittableRandom()).next())
                .isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void rejectsBadArguments() {
        assertThatThrownBy(() -> new JitteredTtl(Duration.ZERO, 0.1, new SplittableRandom()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JitteredTtl(Duration.ofSeconds(1), 1.0, new SplittableRandom()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
