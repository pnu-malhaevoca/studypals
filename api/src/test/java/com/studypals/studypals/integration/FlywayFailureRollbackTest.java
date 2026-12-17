package com.studypals.studypals.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * 마이그레이션이 중간에 실패하면 PostgreSQL이 그 마이그레이션 전체를 되돌리는지 확인한다 (M6, TODO 3.2).
 *
 * <p>api는 뜰 때 Flyway를 돌린다. 실패한 마이그레이션의 앞부분이 남거나 {@code flyway_schema_history}에
 * 실패 기록이 남으면, 기존 파드가 쓰는 스키마가 바뀌거나 고친 버전을 다시 배포할 때 Flyway가 멈춘다.
 *
 * <p>Spring 없이 Flyway API로 별도 스키마({@value #SCHEMA})에서 돌려 다른 테스트의 DB와 섞이지 않게 한다.
 * 실제 마이그레이션({@code db/migration}) 위에 테스트 전용 V9001을 얹는다.
 */
class FlywayFailureRollbackTest {

    private static final String SCHEMA = "flyway_failure_test";
    private static final String REAL = "classpath:db/migration";
    private static final String BROKEN = "classpath:db/flyway-failure/broken";
    private static final String FIXED = "classpath:db/flyway-failure/fixed";

    // StudyPalsIntegrationTest와 같다: PR 파이프라인(Tekton)은 Docker가 없어 sidecar DB(TEST_DB_URL)를 쓰고,
    // 없으면 Testcontainers로 띄운다.
    private static final String EXTERNAL_DB_URL = System.getenv("TEST_DB_URL");

    private static PostgreSQLContainer<?> postgres;
    private static String url;
    private static String username;
    private static String password;

    @BeforeAll
    static void startDatabase() {
        if (EXTERNAL_DB_URL != null) {
            url = EXTERNAL_DB_URL;
            username = requiredEnv("TEST_DB_USERNAME");
            password = requiredEnv("TEST_DB_PASSWORD");
            return;
        }
        postgres = new PostgreSQLContainer<>("postgres:16-alpine");
        postgres.start();
        url = postgres.getJdbcUrl();
        username = postgres.getUsername();
        password = postgres.getPassword();
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void dropSchema() throws SQLException {
        execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    @Test
    @DisplayName("중간에 실패한 마이그레이션은 앞 문장까지 모두 되돌려지고 이력에 남지 않는다")
    void failedMigrationIsRolledBackAsAWhole() throws SQLException {
        final Flyway real = flyway(REAL);
        real.migrate();
        final String before = real.info().current().getVersion().getVersion();
        execute("INSERT INTO " + SCHEMA + ".member (username, name, character, password, created_at, updated_at)"
                + " VALUES ('keep', '그대로', 'CAT', 'x', now(), now())");

        // V9001은 표를 만들고, 기존 회원 이름을 바꾼 뒤, 기본 키 중복(23505)으로 실패한다
        assertThatThrownBy(() -> flyway(REAL, BROKEN).migrate())
                .isInstanceOf(FlywayException.class)
                .rootCause()
                .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("23505"));

        assertThat(count("SELECT count(*) FROM pg_tables WHERE schemaname = '" + SCHEMA
                + "' AND tablename = 'flyway_failure_probe'"))
                .as("실패한 마이그레이션의 CREATE TABLE도 되돌려진다")
                .isZero();
        assertThat(text("SELECT name FROM " + SCHEMA + ".member WHERE username = 'keep'"))
                .as("실패한 마이그레이션의 UPDATE도 되돌려진다")
                .isEqualTo("그대로");
        assertThat(count("SELECT count(*) FROM " + SCHEMA + ".flyway_schema_history"
                + " WHERE version = '9001' OR NOT success"))
                .as("실패 기록이 남지 않아 다음 배포에서 Flyway가 멈추지 않는다")
                .isZero();
        assertThat(real.info().current().getVersion().getVersion()).isEqualTo(before);
        // 실패 뒤에도 기존 버전(V9001이 없는 이미지)의 Flyway 검사를 통과한다. 기존 파드가 다시 떠도 된다.
        real.validate();
    }

    @Test
    @DisplayName("실패한 마이그레이션을 고치면 같은 번호로 다시 적용된다")
    void fixedMigrationCanReuseTheSameVersion() throws SQLException {
        flyway(REAL).migrate();
        execute("INSERT INTO " + SCHEMA + ".member (username, name, character, password, created_at, updated_at)"
                + " VALUES ('keep', '그대로', 'CAT', 'x', now(), now())");
        assertThatThrownBy(() -> flyway(REAL, BROKEN).migrate()).isInstanceOf(FlywayException.class);

        final Flyway fixed = flyway(REAL, FIXED);
        fixed.migrate();

        assertThat(fixed.info().current().getVersion().getVersion()).isEqualTo("9001");
        assertThat(count("SELECT count(*) FROM " + SCHEMA + ".flyway_failure_probe")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM " + SCHEMA + ".flyway_schema_history WHERE NOT success")).isZero();
    }

    private static Flyway flyway(final String... locations) {
        return Flyway.configure()
                .dataSource(url, username, password)
                .schemas(SCHEMA)
                .defaultSchema(SCHEMA)
                .locations(locations)
                .load();
    }

    private static void execute(final String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, username, password);
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static long count(final String sql) throws SQLException {
        return Long.parseLong(text(sql));
    }

    private static String text(final String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, username, password);
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(sql)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getString(1);
        }
    }

    private static String requiredEnv(final String name) {
        final String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("TEST_DB_URL을 쓰려면 " + name + " 환경변수도 필요합니다.");
        }
        return value;
    }
}
