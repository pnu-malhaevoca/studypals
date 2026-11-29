package com.studypals.studypals.modules.study.application;

import com.studypals.studypals.global.util.LockRedisUtil;
import com.studypals.studypals.modules.study.domain.dao.StudyDayRepository;
import com.studypals.studypals.modules.study.domain.dao.StudySlotRepository;
import com.studypals.studypals.modules.study.domain.dao.StudySubjectRepository;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@Slf4j
public class StudyRecordFlushScheduler {

    private static final String FLUSH_LOCK_KEY = "lock:study:flush";
    private static final long FLUSH_LOCK_LEASE_MS = 55_000L;
    private static final long EXPIRE_DAYS = 2L;

    private final StudyDayRepository studyDayRepository;
    private final StudySlotRepository studySlotRepository;
    private final StudySubjectRepository studySubjectRepository;

    private final LockRedisUtil lockRedisUtil;
    private final RedisTemplate<String, String> redisTemplate;
    private final TransactionTemplate transactionTemplate;

    public StudyRecordFlushScheduler(
            final StudyDayRepository studyDayRepository,
            final StudySlotRepository studySlotRepository,
            final StudySubjectRepository studySubjectRepository,
            final LockRedisUtil lockRedisUtil,
            @Qualifier("stringRedisTemplate") final RedisTemplate<String, String> redisTemplate,
            final TransactionTemplate transactionTemplate) {
        this.studyDayRepository = studyDayRepository;
        this.studySlotRepository = studySlotRepository;
        this.studySubjectRepository = studySubjectRepository;
        this.lockRedisUtil = lockRedisUtil;
        this.redisTemplate = redisTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    @Scheduled(fixedDelay = 60_000)
    public void flushDirtyStudyRecords() {
        final String token = lockRedisUtil.tryLock(FLUSH_LOCK_KEY, FLUSH_LOCK_LEASE_MS);
        if (token == null) {
            return;
        }
        try {
            while (true) {
                final String dirtyEntry = redisTemplate.opsForSet().pop(StudyRecordService.DIRTY_SET_KEY);
                if (dirtyEntry == null) {
                    break;
                }
                try {
                    flushSingleEntry(dirtyEntry);
                } catch (Exception e) {
                    redisTemplate.opsForSet().add(StudyRecordService.DIRTY_SET_KEY, dirtyEntry);
                    log.error("공부시간 DB 반영 실패, dirty 복구: entry={}", dirtyEntry, e);
                }
            }
        } finally {
            lockRedisUtil.unlock(FLUSH_LOCK_KEY, token);
        }
    }

    private void flushSingleEntry(final String dirtyEntry) {
        final String[] parts = dirtyEntry.split(":");
        if (parts.length != 2) {
            return;
        }
        final Long memberId = Long.parseLong(parts[0]);
        final String dayStr = parts[1];
        final LocalDate studyDate = LocalDate.parse(dayStr, DateTimeFormatter.BASIC_ISO_DATE);
        final String redisKey = StudyRecordService.studyKey(memberId, dayStr);
        final Map<Object, Object> entries = redisTemplate.opsForHash().entries(redisKey);

        transactionTemplate.executeWithoutResult(status -> {
            for (final Map.Entry<Object, Object> entry : entries.entrySet()) {
                final String field = String.valueOf(entry.getKey());
                final long ms = Long.parseLong(String.valueOf(entry.getValue()));
                if ("total".equals(field)) {
                    studyDayRepository.upsert(memberId, studyDate, ms);
                } else if (field.startsWith("m:")) {
                    final int slot = Integer.parseInt(field.substring(2));
                    studySlotRepository.upsert(memberId, studyDate, slot, ms);
                } else if (field.startsWith("s:")) {
                    final long subjectId = Long.parseLong(field.substring(2));
                    studySubjectRepository.upsert(memberId, studyDate, subjectId, ms);
                }
            }
        });

        redisTemplate.expire(redisKey, EXPIRE_DAYS, TimeUnit.DAYS);
    }
}
