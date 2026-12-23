package io.github.yasaswinivardhireddy.drape.common;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.RedisScript;

/** Lua scripts: each runs atomically on the Redis server. */
@Configuration
public class RedisScripts {

    @Bean
    RedisScript<Long> pdpPutScript() {
        return load("pdp_put");
    }

    @Bean
    RedisScript<Long> pdpInvalidateScript() {
        return load("pdp_invalidate");
    }

    @Bean
    RedisScript<Long> unlockScript() {
        return load("unlock");
    }

    @Bean
    RedisScript<Long> reserveScript() {
        return load("reserve");
    }

    @Bean
    RedisScript<Long> releaseScript() {
        return load("release");
    }

    @Bean
    RedisScript<Long> commitScript() {
        return load("commit");
    }

    @Bean
    RedisScript<Long> tokenBucketScript() {
        return load("token_bucket");
    }

    private static RedisScript<Long> load(String name) {
        return RedisScript.of(new ClassPathResource("redis/" + name + ".lua"), Long.class);
    }
}
