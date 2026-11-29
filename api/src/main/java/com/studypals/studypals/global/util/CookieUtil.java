package com.studypals.studypals.global.util;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

@Component
public class CookieUtil {

    public static final String SESSION_COOKIE_NAME = "sid";

    private final boolean cookieSecure;

    public CookieUtil(@Value("${cookie.secure:false}") final boolean cookieSecure) {
        this.cookieSecure = cookieSecure;
    }

    public void addCookie(final HttpServletResponse response, final String name,
                          final String value, final int maxAge) {
        final ResponseCookie cookie = ResponseCookie.from(name, value)
                .path("/")
                .httpOnly(true)
                .maxAge(maxAge)
                .sameSite("Lax")
                .secure(cookieSecure)
                .build();
        response.addHeader("Set-Cookie", cookie.toString());
    }

    public static Optional<Cookie> getCookie(final HttpServletRequest request, final String name) {
        return Arrays.stream(Optional.ofNullable(request.getCookies()).orElse(new Cookie[0]))
                .filter(c -> name.equals(c.getName()))
                .findFirst();
    }
}
