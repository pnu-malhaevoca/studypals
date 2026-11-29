package com.studypals.studypals.global.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
public class CacheEvictEventListener {

    private final CacheRedisUtil cacheRedisUtil;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handleCacheEvict(final CacheEvictEvent event) {
        cacheRedisUtil.delete(event.key());
    }
}
