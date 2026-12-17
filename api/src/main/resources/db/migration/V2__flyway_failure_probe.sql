-- ⚠️ Flyway 실패 롤백 측정용 (#136, #135). 일부러 실패하는 마이그레이션이다. 측정이 끝나면 revert한다.
-- 회원이 없는 빈 DB(PR 파이프라인 테스트 DB)에서는 성공하고, 회원이 있는 DB(dev)에서만 기본 키 중복으로 실패한다.
-- 앞의 두 문장은 성공하므로, 실패 뒤 flyway_failure_probe 표가 남아 있지 않으면 마이그레이션 전체가 되돌려진 것이다.
-- member는 읽기만 해서(ACCESS SHARE 잠금) 기존 파드의 요청을 막지 않는다.
CREATE TABLE flyway_failure_probe (member_id BIGINT PRIMARY KEY);
INSERT INTO flyway_failure_probe (member_id) SELECT id FROM member;
INSERT INTO flyway_failure_probe (member_id) SELECT id FROM member;
