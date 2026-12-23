package io.github.yasaswinivardhireddy.drape.checkout;

import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/** Per-user token bucket in Redis, so the limit holds across all API instances. */
@Component
public class CheckoutRateLimiter {

    private final StringRedisTemplate redis;
    private final RedisScript<Long> script;
    private final Clock clock;
    private final boolean enabled;
    private final int capacity;
    private final double refillPerSecond;

    public CheckoutRateLimiter(StringRedisTemplate redis, @Qualifier("tokenBucketScript") RedisScript<Long> script,
                               Clock clock,
                               @Value("${drape.checkout.rate-limit.enabled:true}") boolean enabled,
                               @Value("${drape.checkout.rate-limit.capacity:10}") int capacity,
                               @Value("${drape.checkout.rate-limit.refill-per-second:1}") double refillPerSecond) {
        this.redis = redis;
        this.script = script;
        this.clock = clock;
        this.enabled = enabled;
        this.capacity = capacity;
        this.refillPerSecond = refillPerSecond;
    }

    public boolean tryAcquire(String userId) {
        if (!enabled) {
            return true;
        }
        Long r = redis.execute(script, List.of("rl:checkout:" + userId), Integer.toString(capacity),
                Double.toString(refillPerSecond), Long.toString(clock.millis()));
        return r != null && r == 1;
    }
}
