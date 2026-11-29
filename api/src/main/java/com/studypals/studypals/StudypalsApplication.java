package com.studypals.studypals;

import jakarta.annotation.PostConstruct;
import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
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
