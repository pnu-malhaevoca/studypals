package com.studypals.studypals.global.security;

import com.studypals.studypals.global.util.CookieUtil;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.UnsupportedJwtException;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.SecurityException;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Key;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

@Component
public class JwtProvider {

    private static final Logger log = LoggerFactory.getLogger(JwtProvider.class);
    private static final String ROLES = "roles";
    private static final String NAME = "name";

    @Value("${spring.jwt.secret}")
    private String secretKey;

    @Value("${spring.jwt.expire-length}")
    private long expireTimeMilliSecond;

    private Key key;

    @PostConstruct
    protected void init() {
        final byte[] keyBytes = Base64.getDecoder().decode(secretKey);
        this.key = Keys.hmacShaKeyFor(keyBytes);
    }

    public String createToken(final Long memberId, final List<String> roles, final String name) {
        final Claims claims = Jwts.claims().setSubject(String.valueOf(memberId));
        claims.put(ROLES, roles);
        claims.put(NAME, name);
        final Date now = new Date();
        final Date expiredDate = new Date(now.getTime() + expireTimeMilliSecond);
        return Jwts.builder()
                .setClaims(claims)
                .setIssuedAt(now)
                .setExpiration(expiredDate)
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }

    public Authentication getAuthentication(final String token) {
        final Claims claims = getClaim(token);
        final Long memberId = Long.parseLong(claims.getSubject());
        final String name = claims.get(NAME, String.class);
        @SuppressWarnings("unchecked")
        final List<String> roles = claims.get(ROLES, List.class);
        final MemberDetails memberDetails = new MemberDetails(
                memberId,
                name,
                "",
                roles != null ? roles : List.of("ROLE_USER")
        );
        return new UsernamePasswordAuthenticationToken(
                memberDetails,
                null,
                memberDetails.getAuthorities()
        );
    }

    public String resolveToken(final HttpServletRequest request) {
        return CookieUtil.getCookie(request, CookieUtil.SESSION_COOKIE_NAME)
                .map(Cookie::getValue)
                .orElse(null);
    }

    // 실패 원인은 모두 클라이언트가 보낸 토큰 문제라 WARN으로 남긴다. ERROR는 서버 오류만 쓰여야
    // LokiStack에서 level=ERROR로 걸렀을 때 잘못된 쿠키 요청이 섞이지 않는다.
    public boolean validateToken(final String token) {
        try {
            Jwts.parserBuilder()
                    .setSigningKey(key)
                    .build()
                    .parseClaimsJws(token);
            return true;
        } catch (ExpiredJwtException e) {
            log.warn("만료된 JWT 토큰: {}", e.getMessage());
        } catch (UnsupportedJwtException e) {
            log.warn("지원되지 않는 JWT 토큰: {}", e.getMessage());
        } catch (MalformedJwtException e) {
            log.warn("잘못된 JWT 구조: {}", e.getMessage());
        } catch (SecurityException e) {
            log.warn("서명 검증 실패: {}", e.getMessage());
        } catch (JwtException e) {
            // base64url 디코딩 실패(DecodingException), JSON 파싱 실패, nbf 미도래 등 나머지 JWT 예외.
            // 클라이언트가 보낸 잘못된 쿠키 때문이므로 ERROR가 아닌 WARN으로 남긴다.
            log.warn("유효하지 않은 JWT 토큰: {}", e.getMessage());
        } catch (IllegalArgumentException e) {
            log.warn("빈 JWT 토큰: {}", e.getMessage());
        }
        return false;
    }

    public long getExpireSeconds() {
        return expireTimeMilliSecond / 1000L;
    }

    private Claims getClaim(final String token) {
        try {
            return Jwts.parserBuilder()
                    .setSigningKey(key)
                    .build()
                    .parseClaimsJws(token)
                    .getBody();
        } catch (ExpiredJwtException e) {
            return e.getClaims();
        }
    }
}
