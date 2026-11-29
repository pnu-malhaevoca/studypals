package com.studypals.studypals.modules.member.api;

import com.studypals.studypals.global.security.JwtProvider;
import com.studypals.studypals.global.util.CookieUtil;
import com.studypals.studypals.modules.member.application.MemberCommandService;
import com.studypals.studypals.modules.member.application.MemberCommandService.SessionResult;
import com.studypals.studypals.modules.member.application.dto.request.LoginRequest;
import com.studypals.studypals.modules.member.application.dto.request.SignUpRequest;
import com.studypals.studypals.modules.member.application.dto.response.AuthResponse;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth")
public class AuthController {

    private final MemberCommandService memberCommandService;
    private final CookieUtil cookieUtil;
    private final JwtProvider jwtProvider;

    @PostMapping("/signup")
    public ResponseEntity<AuthResponse> signUp(@Valid @RequestBody final SignUpRequest request,
                                               final HttpServletResponse response) {
        final SessionResult result = memberCommandService.signUp(request);
        cookieUtil.addCookie(
                response,
                CookieUtil.SESSION_COOKIE_NAME,
                result.token(),
                (int) jwtProvider.getExpireSeconds()
        );
        return ResponseEntity.ok(AuthResponse.from(result.user()));
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@RequestBody final LoginRequest request,
                                              final HttpServletResponse response) {
        final SessionResult result = memberCommandService.login(request);
        cookieUtil.addCookie(
                response,
                CookieUtil.SESSION_COOKIE_NAME,
                result.token(),
                (int) jwtProvider.getExpireSeconds()
        );
        return ResponseEntity.ok(AuthResponse.from(result.user()));
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, Boolean>> logout(final HttpServletResponse response) {
        cookieUtil.addCookie(response, CookieUtil.SESSION_COOKIE_NAME, "", 0);
        return ResponseEntity.ok(Map.of("ok", true));
    }
}
