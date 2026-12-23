package io.github.yasaswinivardhireddy.drape.pdp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/** Redis operations behind the product page cache. */
@Component
public class PdpCache {

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final RedisScript<Long> put;
    private final RedisScript<Long> invalidate;
    private final RedisScript<Long> unlock;
    private final Duration lockTtl;
    private final Duration versionMemory;

    public PdpCache(StringRedisTemplate redis, ObjectMapper json,
                    @Qualifier("pdpPutScript") RedisScript<Long> put,
                    @Qualifier("pdpInvalidateScript") RedisScript<Long> invalidate,
                    @Qualifier("unlockScript") RedisScript<Long> unlock,
                    @Value("${drape.pdp.lock-ttl:3s}") Duration lockTtl,
                    @Value("${drape.pdp.version-memory:2h}") Duration versionMemory) {
        this.redis = redis;
        this.json = json;
        this.put = put;
        this.invalidate = invalidate;
        this.unlock = unlock;
        this.lockTtl = lockTtl;
        this.versionMemory = versionMemory;
    }

    static String key(long id) {
        return "pdp:" + id;
    }

    static String minVersionKey(long id) {
        return "pdp:minver:" + id;
    }

    static String lockKey(long id) {
        return "pdp:lock:" + id;
    }

    public Optional<StyleDetail> get(long id) {
        String v = redis.opsForValue().get(key(id));
        if (v == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(json.readValue(v, StyleDetail.class));
        } catch (JsonProcessingException e) {
            redis.delete(key(id));
            return Optional.empty();
        }
    }

    /** @return false if a newer version was announced meanwhile and the value was not cached */
    public boolean putIfFresh(StyleDetail d, Duration ttl) {
        try {
            Long r = redis.execute(put, List.of(key(d.id()), minVersionKey(d.id())), json.writeValueAsString(d),
                    Long.toString(d.version()), Long.toString(ttl.toMillis()));
            return r != null && r == 1;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public void invalidate(long id, long version) {
        redis.execute(invalidate, List.of(key(id), minVersionKey(id)), Long.toString(version),
                Long.toString(versionMemory.toMillis()));
    }

    /** @return an owner token if this caller got the rebuild lock */
    public Optional<String> tryLock(long id) {
        String token = UUID.randomUUID().toString();
        Boolean ok = redis.opsForValue().setIfAbsent(lockKey(id), token, lockTtl);
        return Boolean.TRUE.equals(ok) ? Optional.of(token) : Optional.empty();
    }

    public void unlock(long id, String token) {
        redis.execute(unlock, List.of(lockKey(id)), token);
    }
}
