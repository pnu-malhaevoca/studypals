package com.studypals.studypals.global.util;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
public class LockRedisUtil {

    private static final RedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);
    private static final long DEFAULT_WAIT_MS = 2_000L;
    private static final long DEFAULT_LEASE_MS = 3_000L;
    private static final long RETRY_SLEEP_MS = 15L;

    private final RedisTemplate<String, String> redisTemplate;

    public LockRedisUtil(@Qualifier("stringRedisTemplate") final RedisTemplate<String, String> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public String tryLock(final String key, final long leaseMillis) {
        final String token = UUID.randomUUID().toString();
        final Boolean acquired = redisTemplate.opsForValue()
                .setIfAbsent(key, token, Duration.ofMillis(leaseMillis));
        return Boolean.TRUE.equals(acquired) ? token : null;
    }

    public void unlock(final String key, final String token) {
        if (token == null) {
            return;
        }
        redisTemplate.execute(UNLOCK_SCRIPT, List.of(key), token);
    }

    public <T> T withLock(final String key, final Supplier<T> action) {
        final long deadline = System.currentTimeMillis() + DEFAULT_WAIT_MS;
        String token = null;
        while (System.currentTimeMillis() < deadline) {
            token = tryLock(key, DEFAULT_LEASE_MS);
            if (token != null) {
                break;
            }
            try {
                Thread.sleep(RETRY_SLEEP_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("락 대기 중 인터럽트 발생", e);
            }
        }
        if (token == null) {
            throw new IllegalStateException("분산 락 획득 시간 초과: " + key);
        }
        try {
            return action.get();
        } finally {
            unlock(key, token);
        }
    }
}
