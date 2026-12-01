package com.studypals.studypals.global.version;

public record VersionResponse(
        String appVersion,
        String gitSha
) {

    public static VersionResponse of(final String appVersion, final String gitSha) {
        return new VersionResponse(appVersion, gitSha);
    }
}
