package com.studypals.studypals.global.version;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/version")
public class VersionController {

    static final String DEFAULT_APP_VERSION = "dev";
    static final String DEFAULT_GIT_SHA = "unknown";

    private final VersionResponse versionResponse;

    public VersionController(@Value("${app.version:}") final String appVersion,
                             @Value("${app.git-sha:}") final String gitSha) {
        this.versionResponse = VersionResponse.of(
                valueOrDefault(appVersion, DEFAULT_APP_VERSION),
                valueOrDefault(gitSha, DEFAULT_GIT_SHA)
        );
    }

    @GetMapping
    public ResponseEntity<VersionResponse> getVersion() {
        return ResponseEntity.ok(versionResponse);
    }

    // 환경변수가 빈 문자열("")로 주입돼도 ${...:기본값}은 적용되지 않으므로 여기서 한 번 더 기본값으로 바꾼다.
    private static String valueOrDefault(final String value, final String defaultValue) {
        return StringUtils.hasText(value) ? value.strip() : defaultValue;
    }
}
