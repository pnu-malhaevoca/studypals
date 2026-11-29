package com.studypals.studypals.global.config;

import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class HealthController {

    private final JdbcTemplate jdbcTemplate;
    private final RedisConnectionFactory redisConnectionFactory;

    @GetMapping("/healthz")
    public ResponseEntity<Map<String, Object>> healthz() {
        jdbcTemplate.queryForObject("SELECT 1", Integer.class);
        final String pong = redisConnectionFactory.getConnection().ping();
        return ResponseEntity.ok(Map.of("ok", true, "redis", pong != null ? pong : "PONG"));
    }

    @GetMapping("/livez")
    public ResponseEntity<Map<String, Boolean>> livez() {
        return ResponseEntity.ok(Map.of("ok", true));
    }
}
