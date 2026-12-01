package com.studypals.studypals.global.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.OutputStreamAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.LoggerFactory;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.logging.logback.StructuredLogEncoder;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;

/**
 * 한 로거의 출력을 main application.yml의 구조화 로그 설정으로 인코딩해 모은다.
 * <p>
 * Logback은 테스트 JVM에서 처음 뜬 컨텍스트 설정으로 한 번만 초기화되므로 전역 콘솔 출력을 보면 실행 순서에 따라 결과가 바뀐다.
 * 그래서 Boot의 {@link StructuredLogEncoder}에 main 설정을 직접 넣은 appender를 따로 붙인다.
 */
final class JsonLogCapture implements AutoCloseable {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final Logger logger;
    private final OutputStreamAppender<ILoggingEvent> appender = new OutputStreamAppender<>();

    private JsonLogCapture(final Class<?> loggerClass) throws IOException {
        final Environment environment = mainApplicationEnvironment();
        final LoggerContext encoderContext = new LoggerContext();
        encoderContext.putObject(Environment.class.getName(), environment);
        final StructuredLogEncoder encoder = new StructuredLogEncoder();
        encoder.setContext(encoderContext);
        encoder.setFormat(environment.getProperty("logging.structured.format.console"));
        encoder.start();

        logger = (Logger) LoggerFactory.getLogger(loggerClass);
        appender.setContext(logger.getLoggerContext());
        appender.setEncoder(encoder);
        appender.setOutputStream(output);
        appender.start();
        logger.addAppender(appender);
    }

    static JsonLogCapture of(final Class<?> loggerClass) throws IOException {
        return new JsonLogCapture(loggerClass);
    }

    String raw() {
        return output.toString(StandardCharsets.UTF_8);
    }

    List<JsonNode> lines() throws IOException {
        final List<String> lines = raw().lines().toList();
        final List<JsonNode> nodes = new ArrayList<>(lines.size());
        for (final String line : lines) {
            nodes.add(OBJECT_MAPPER.readTree(line));
        }
        return nodes;
    }

    JsonNode singleLine() throws IOException {
        final List<JsonNode> lines = lines();
        assertThat(lines).hasSize(1);
        return lines.getFirst();
    }

    @Override
    public void close() {
        logger.detachAppender(appender);
        appender.stop();
    }

    // test/resources/application.yml이 main 설정을 가리므로 main의 application.yml 파일을 직접 읽는다.
    // 작업 디렉터리가 api/(Gradle)이든 저장소 루트(IDE)이든 찾도록 두 경로를 모두 본다.
    private static Environment mainApplicationEnvironment() throws IOException {
        final Path yaml = Stream.of("src/main/resources/application.yml", "api/src/main/resources/application.yml")
                .map(Path::of)
                .filter(Files::exists)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("main application.yml을 찾을 수 없어요"));

        final StandardEnvironment environment = new StandardEnvironment();
        final List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load("main-application", new FileSystemResource(yaml));
        sources.forEach(environment.getPropertySources()::addFirst);
        return environment;
    }
}
