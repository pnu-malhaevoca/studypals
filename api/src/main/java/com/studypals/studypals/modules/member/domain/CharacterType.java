package com.studypals.studypals.modules.member.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Optional;

public enum CharacterType {

    BEAR("bear"),
    RABBIT("rabbit"),
    CAT_BLACK("cat-black"),
    CAT_WHITE("cat-white"),
    DOG("dog"),
    ;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final String value;

    CharacterType(final String value) {
        this.value = value;
    }

    @JsonValue
    public String getValue() {
        return value;
    }

    @JsonCreator
    public static CharacterType fromValue(final String value) {
        return findByValue(value).orElse(null);
    }

    public static Optional<CharacterType> findByValue(final String value) {
        if (value == null) {
            return Optional.empty();
        }
        return Arrays.stream(values())
                .filter(type -> type.value.equals(value))
                .findFirst();
    }

    public static CharacterType random() {
        final CharacterType[] types = values();
        return types[RANDOM.nextInt(types.length)];
    }
}
