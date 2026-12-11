package com.studypals.studypals.modules.room.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 채팅을 웹소켓으로 주고받을지, 기존 하트비트 폴링으로 주고받을지 정하는 전환 스위치.
 * Redis 값 하나를 모든 api 레플리카가 같이 본다. 클라이언트는 하트비트 응답으로 현재 값을 알아 따라간다.
 * 값이 없거나 알 수 없는 값이면 폴링이라, 머지만으로는 동작이 바뀌지 않는다.
 */
@Component
public class RoomChatTransport {

    public static final String KEY = "config:chat:transport";
    public static final String WEBSOCKET = "websocket";
    public static final String POLLING = "polling";

    private static final Logger log = LoggerFactory.getLogger(RoomChatTransport.class);

    // 하트비트(3초)마다 부르는 곳이라 Redis를 매번 읽지 않는다. 전환 반영이 이만큼 늦어질 수 있다.
    private static final long CACHE_MILLIS = 1_000L;

    private final RedisTemplate<String, String> redisTemplate;

    private volatile String cached = POLLING;
    private volatile long cachedAt = 0L;

    public RoomChatTransport(@Qualifier("stringRedisTemplate") final RedisTemplate<String, String> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public String current() {
        final long now = System.currentTimeMillis();
        if (now - cachedAt < CACHE_MILLIS) {
            return cached;
        }
        try {
            final String value = redisTemplate.opsForValue().get(KEY);
            cached = WEBSOCKET.equals(value) ? WEBSOCKET : POLLING;
            cachedAt = now;
        } catch (final RuntimeException e) {
            // Redis 오류로 하트비트까지 실패하게 하지 않는다. 직전 값을 유지한다.
            // 실패했을 때도 시각을 갱신해야, Redis가 느리거나 죽어 있는 동안 모든 하트비트가 매번 Redis를 기다리며
            // 스택 트레이스 로그를 남기지 않는다.
            cachedAt = now;
            log.warn("채팅 전달 방식 조회 실패, 직전 값 유지: {}", cached, e);
        }
        return cached;
    }

    public boolean isWebSocket() {
        return WEBSOCKET.equals(current());
    }

    /** 관리자 대시보드가 보는 저장된 값. 캐시를 거치지 않고, Redis 오류는 그대로 던진다. */
    public String stored() {
        return WEBSOCKET.equals(redisTemplate.opsForValue().get(KEY)) ? WEBSOCKET : POLLING;
    }

    /**
     * 전송 방식을 바꾼다. 폴링은 키를 지워 기본값으로 되돌린다.
     * 이 파드의 캐시는 바로 바꾸고, 다른 파드는 캐시 시간(1초) 안에 따라온다.
     */
    public String change(final String transport) {
        if (WEBSOCKET.equals(transport)) {
            redisTemplate.opsForValue().set(KEY, WEBSOCKET);
        } else if (POLLING.equals(transport)) {
            redisTemplate.delete(KEY);
        } else {
            throw new IllegalArgumentException("알 수 없는 채팅 전송 방식: " + transport);
        }
        cached = transport;
        cachedAt = System.currentTimeMillis();
        log.info("채팅 전송 방식 변경: {}", transport);
        return transport;
    }
}
