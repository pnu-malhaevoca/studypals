-- FlywayFailureRollbackTest 전용: broken/V9001을 고친 버전. 같은 번호로 다시 적용되는지 본다.
CREATE TABLE flyway_failure_probe (id BIGINT PRIMARY KEY);
INSERT INTO flyway_failure_probe (id) VALUES (1);
