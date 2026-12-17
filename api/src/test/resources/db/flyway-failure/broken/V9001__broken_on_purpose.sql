-- FlywayFailureRollbackTest 전용: 일부러 중간에 실패하는 마이그레이션.
-- 앞의 두 문장(표 만들기 · 회원 이름 바꾸기)은 성공하고 마지막 문장에서 기본 키 중복으로 실패한다.
-- PostgreSQL은 DDL도 트랜잭션 안에서 되돌리므로 실패 뒤에는 두 문장 모두 흔적이 없어야 한다.
CREATE TABLE flyway_failure_probe (id BIGINT PRIMARY KEY);
UPDATE member SET name = '바뀜';
INSERT INTO flyway_failure_probe (id) VALUES (1), (1);
