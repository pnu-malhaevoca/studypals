package com.studypals.studypals;

import jakarta.annotation.PostConstruct;
import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

// 로그인은 MemberCommandService가 PasswordEncoder로, 인증은 JWT 쿠키로 직접 처리한다.
// Boot 기본 인메모리 사용자(user + 임의 비밀번호)는 쓰이지 않고 시작할 때마다 비밀번호를 WARN 로그로 남기므로 뺀다.
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class StudypalsApplication {

    private static final String ZONE = "Asia/Seoul";

    @PostConstruct
    protected void init() {
        TimeZone.setDefault(TimeZone.getTimeZone(ZONE));
    }

    public static void main(final String[] args) {
        SpringApplication.run(StudypalsApplication.class, args);
    }
}
