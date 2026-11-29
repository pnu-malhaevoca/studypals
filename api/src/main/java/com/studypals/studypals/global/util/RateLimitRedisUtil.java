package com.studypals.studypals.global.util;

import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
public class RateLimitRedisUtil {

    private static final RedisScript<Long> INCR_WITH_EXPIRE_SCRIPT = new DefaultRedisScript<>(
            "local current = redis.call('INCR', KEYS[1]) "
                    + "if current == 1 and tonumber(ARGV[1]) > 0 then "
                    + "redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1])) "
                    + "end "
                    + "return current",
            Long.class);

    private final RedisTemplate<String, String> redisTemplate;

    public RateLimitRedisUtil(@Qualifier("stringRedisTemplate") final RedisTemplate<String, String> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public boolean isRateLimited(final String key, final long limit, final long windowSeconds) {
        final Long count = redisTemplate.execute(
                INCR_WITH_EXPIRE_SCRIPT,
                List.of(key),
                String.valueOf(windowSeconds)
        );
        return count != null && count > limit;
    }
}
