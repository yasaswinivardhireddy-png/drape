package io.github.yasaswinivardhireddy.drape.pdp;

import java.time.Duration;
import java.util.random.RandomGenerator;

/**
 * Cache TTL with random jitter, so entries written together (for example after a deploy or a mass price
 * change) do not all expire in the same second and hit the database at once.
 */
public final class JitteredTtl {

    private final Duration base;
    private final double jitter;
    private final RandomGenerator random;

    /** @param jitter fraction of {@code base}, for example 0.1 for ±10% */
    public JitteredTtl(Duration base, double jitter, RandomGenerator random) {
        if (base.isNegative() || base.isZero()) {
            throw new IllegalArgumentException("base TTL must be positive");
        }
        if (jitter < 0 || jitter >= 1) {
            throw new IllegalArgumentException("jitter must be in [0, 1)");
        }
        this.base = base;
        this.jitter = jitter;
        this.random = random;
    }

    public Duration next() {
        long baseMs = base.toMillis();
        long spread = (long) (baseMs * jitter);
        if (spread == 0) {
            return base;
        }
        long offset = random.nextLong(-spread, spread + 1);
        return Duration.ofMillis(baseMs + offset);
    }
}
