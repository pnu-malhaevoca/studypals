package com.studypals.studypals.modules.study.application;

import com.studypals.studypals.modules.study.application.dto.response.StudyRecordResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class StudyRecordService {

    public static final ZoneId KST = ZoneId.of("Asia/Seoul");
    public static final String DIRTY_SET_KEY = "study:dirty";
    private static final String STUDY_KEY_PREFIX = "study:";
    private static final String TOTAL_FIELD = "total";
    private static final String SUBJECT_FIELD_PREFIX = "s:";
    private static final String SLOT_FIELD_PREFIX = "m:";
    private static final long MAX_GAP_MILLIS = 15_000L;

    private final RedisTemplate<String, String> redisTemplate;

    public StudyRecordService(@Qualifier("stringRedisTemplate") final RedisTemplate<String, String> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public void addStudy(final Long memberId, final String prevStatus, final long prevTsMillis,
                         final long untilMillis, final Long subjectId) {
        final long gapMillis = untilMillis - prevTsMillis;
        if (!"STUDYING".equals(prevStatus) || gapMillis <= 0L || gapMillis > MAX_GAP_MILLIS) {
            return;
        }
        final String dayKey = LocalDate.now(KST).format(DateTimeFormatter.BASIC_ISO_DATE);
        final String redisKey = studyKey(memberId, dayKey);
        final HashOperations<String, String, String> hashOps = redisTemplate.opsForHash();

        hashOps.increment(redisKey, TOTAL_FIELD, gapMillis);
        hashOps.increment(redisKey, SLOT_FIELD_PREFIX + slotOf(prevTsMillis), gapMillis);
        if (subjectId != null) {
            hashOps.increment(redisKey, SUBJECT_FIELD_PREFIX + subjectId, gapMillis);
        }
        redisTemplate.opsForSet().add(DIRTY_SET_KEY, memberId + ":" + dayKey);
    }

    public StudyRecordResponse getStudyToday(final Long memberId) {
        return getStudyFromRedis(memberId, LocalDate.now(KST));
    }

    public StudyRecordResponse getStudyFromRedis(final Long memberId, final LocalDate date) {
        final String dayKey = date.format(DateTimeFormatter.BASIC_ISO_DATE);
        final Map<Object, Object> entries = redisTemplate.opsForHash().entries(studyKey(memberId, dayKey));
        if (entries.isEmpty()) {
            return StudyRecordResponse.empty();
        }
        long totalSec = 0L;
        final Map<String, Long> bySubject = new HashMap<>();
        final Map<String, Long> bySlot = new HashMap<>();

        for (final Map.Entry<Object, Object> entry : entries.entrySet()) {
            final String field = String.valueOf(entry.getKey());
            final long sec = Long.parseLong(String.valueOf(entry.getValue())) / 1000L;
            if (TOTAL_FIELD.equals(field)) {
                totalSec = sec;
            } else if (field.startsWith(SUBJECT_FIELD_PREFIX)) {
                bySubject.put(field.substring(SUBJECT_FIELD_PREFIX.length()), sec);
            } else if (field.startsWith(SLOT_FIELD_PREFIX)) {
                bySlot.put(field.substring(SLOT_FIELD_PREFIX.length()), sec);
            }
        }
        return new StudyRecordResponse(totalSec, bySubject, bySlot);
    }

    public long getTotalTodaySec(final Long memberId) {
        final String dayKey = LocalDate.now(KST).format(DateTimeFormatter.BASIC_ISO_DATE);
        final Object raw = redisTemplate.opsForHash().get(studyKey(memberId, dayKey), TOTAL_FIELD);
        if (raw == null) {
            return 0L;
        }
        return Long.parseLong(String.valueOf(raw)) / 1000L;
    }

    public static String studyKey(final Long memberId, final String dayKey) {
        return STUDY_KEY_PREFIX + memberId + ":" + dayKey;
    }

    public static int slotOf(final long epochMillis) {
        final ZonedDateTime zdt = Instant.ofEpochMilli(epochMillis).atZone(KST);
        return (zdt.getHour() * 60 + zdt.getMinute()) / 10;
    }
}
