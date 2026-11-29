# StudyPals 스택 전환 계획

중간 과제 StudyPals(`iot-container-assignment/students/202355536/`)를 기말 팀 프로젝트(트랙 B)에서 쓸 수 있게 옮기는 첫 단계다. 화면과 기능은 그대로 두고 다음 세 가지를 바꾼다.

1. api를 Python 표준 라이브러리 서버에서 **Spring Boot**로 다시 작성한다. 코드 구성과 DB 설계는 **PNUops(opus-backend)**를 따른다.
2. 저장소를 Redis 하나에서 **PostgreSQL(영구 데이터) + Redis(실시간·임시 데이터)**로 나눈다.
3. 브라우저에서 돌던 얼굴 감지를 **서버의 vision 서비스**로 옮긴다.

새 기능으로는 방 안 채팅을 추가하고, 다른 사람의 얼굴 영상 대신 vision 판정 결과를 상태로 공유한다 (11장).

CI/CD, Helm, ArgoCD, api HPA, 모니터링·로깅은 이 계획 다음 단계에서 다룬다 (기획 명세서 참고).

---

## 1. 결정 사항

| 항목 | 결정 |
|---|---|
| 레포 | `studypals` 하나에 api·vision·web·k8s를 함께 둔다 |
| api | Spring Boot 3.5.x (PNUops와 같은 계열), Java 21, Gradle (Groovy DSL, wrapper 포함) |
| 코드 구성·DB 설계 기준 | PNUops. 다르게 가는 부분은 9장에 이유와 함께 적는다 |
| DB | PostgreSQL 16 (영구 데이터) + Redis 7 (실시간·임시 데이터) |
| vision | Python FastAPI + OpenCV YuNet 얼굴 감지 |
| web | nginx 유지. 프론트는 `vision.js` 수정과 채팅 패널 추가만 |
| 방 안 소통 | 영상 대신 상태 공유 + 채팅. 기존 하트비트(3초)로 전달하고 WebSocket·WebRTC는 쓰지 않는다 |
| 기존 데이터 | 옮기지 않는다. ROSA에 새로 배포하고 빈 DB로 시작한다 |
| 이미지 빌드 | 지금은 OpenShift BuildConfig로 클러스터 안에서 빌드, CI 단계에서 Tekton(OpenShift Pipelines)으로 전환 (CI는 가산점 항목, 기획 명세서 13장) |

## 2. 바꾸는 이유

**Spring Boot.** 중간 과제는 이미지를 빌드하지 않고 코드를 ConfigMap으로 넣어 공개 이미지에서 실행했다. `pip install`을 할 수 없어서 HTTP 서버와 Redis 클라이언트를 표준 라이브러리로 직접 만들었다. 기말에는 Containerfile로 이미지를 빌드하므로 이 제약이 없다. Spring Boot를 고른 이유는 기획서에 적힌 운영 기능이 대부분 설정으로 해결되기 때문이다.

| 필요한 기능 | Spring Boot에서 |
|---|---|
| 무중단 종료 | `server.shutdown=graceful` |
| readiness / liveness 분리 | Actuator 프로브. readiness 그룹에 DB·Redis 체크 포함 |
| 메트릭 | Micrometer + `/actuator/prometheus` |
| 트레이싱 (다음 단계) | Micrometer Tracing → OTLP → Tempo |

**PostgreSQL.** 중간 과제는 사용자 한 명의 플래너(과목·할 일)를 JSON 문자열 하나로 통째로 읽고 쓴다. 같은 사용자의 동시 수정이 서로 덮어쓰지 않도록 프로세스 안 락(`planner.lock`)을 쓰는데, api를 여러 개 띄우면 이 락이 파드끼리 통하지 않는다. 테이블로 나누면 트랜잭션과 행 잠금으로 해결되고, 지난 기록 조회나 통계 쿼리도 할 수 있다.

MySQL이 아니라 PostgreSQL을 고른 이유는 다음과 같다.

- **배포 실패 시 복구:** PostgreSQL은 DDL도 트랜잭션이라 Flyway 마이그레이션이 실패하면 통째로 되돌아간다. 새 파드는 뜨지 않고(`maxUnavailable: 0`) 기존 파드가 계속 서비스하므로 `git revert`만으로 복구된다. MySQL은 DDL이 바로 커밋돼 스키마가 반쯤 바뀐 채 남고 `flyway repair` 같은 수동 정리가 필요하다. 트랙 B 지표(변경 실패율, 복구 시간)와 바로 이어진다.
- **soft delete 제약:** "지워지지 않은 행끼리만 유일" 제약을 부분 인덱스(`WHERE is_deleted = false`)로 바로 쓸 수 있다.
- **이후 확장:** 기획서 05(Operator)·11(고가용성·백업)을 할 때 CloudNativePG 같은 오퍼레이터로 이중화와 백업을 선언형으로 구성할 수 있다.
- **감수하는 점:** 연결당 메모리가 MySQL보다 크다. 하트비트가 DB를 거치지 않게 설계했고, "풀 10개 × api 최대 8파드 = 80개"로 기본 한도(100개) 안에 든다.

**vision.** 기획서의 [비전 폭증] 시나리오처럼 vision만 따로 부하를 받고 따로 확장(HPA)되는 구조를 만들기 위해서다.

## 3. 목표 구성

```
브라우저 (Three.js · 카메라 프레임을 가끔 한 장씩 전송)
   │ HTTPS
Route (edge TLS)
   │
web  nginx-124 (정적 파일 내장)
 ├─ /api/*    → api     Spring Boot · replicas 2 ──┬─→ PostgreSQL  계정·플래너·방·공부 기록 (PVC)
 │                       └ :8081 Actuator          └─→ Redis       접속 상태·채팅·락·캐시·오늘 공부시간 (AOF + PVC)
 │                         (프로브·Prometheus 전용, 외부 미노출)
 └─ /vision/* → vision  FastAPI · YuNet · HPA 1~4   ※ DB 안 씀
```

| 서비스 | 스택 | 베이스 이미지 |
|---|---|---|
| api | Spring Web(MVC + 가상 스레드), Spring Data JPA, Spring Security + JWT(jjwt), Spring Data Redis, Validation, Lombok, Flyway, Actuator, Micrometer | 빌드 `ubi9/openjdk-21` → 실행 `ubi9/openjdk-21-runtime` |
| vision | FastAPI, uvicorn, opencv-python-headless (4.8 이상), PyJWT, YuNet ONNX 모델 | `ubi9/python-312` |
| web | nginx, 기존 프론트 | `ubi9/nginx-124` |
| postgres | PostgreSQL 16 | `quay.io/sclorg/postgresql-16-c9s` (태그는 시작할 때 고정) |
| redis | Redis 7 | `quay.io/sclorg/redis-7-c9s` |

## 4. api 코드 구성 (PNUops 기준)

### 패키지

```
com.studypals.studypals
├── global
│   ├── base       BaseEntity(created_at·updated_at 감사), BaseException, BaseExceptionType
│   ├── config     JpaAuditingConfig, RedisConfig, WebMvcConfig, SchedulingConfig
│   ├── error      ExceptionAdvice, ExceptionResponse
│   ├── security   SecurityConfig, JwtProvider, JwtAuthenticationFilter, MemberDetails
│   │   └── annotation   LoginMember, MemberArgumentResolver
│   └── util       CookieUtil, CacheRedisUtil, LockRedisUtil, RateLimitRedisUtil
└── modules
    ├── member     가입·로그인·로그아웃·내 정보·캐릭터
    ├── planner    과목·할 일·데일리 플래너·시간표·D-DAY·최근 7일
    ├── room       방 생성·목록·코드 입장·하트비트·퇴장
    └── study      공부시간 누적·조회·1분 반영
```

모듈마다 PNUops와 같은 하위 구조를 둔다.

```
modules/<모듈>/
├── api                       Controller
├── application               <대상>CommandService, <대상>QueryService, <대상>Scheduler
│   ├── convenience           조회·검증 (readOnly)
│   └── dto/request, dto/response   record + from()
├── domain                    엔티티, enum
│   └── dao                   Repository
└── exception                 <모듈>Exception, <모듈>ExceptionType
```

### 모듈별 클래스 초안

| 모듈 | Command / Query 서비스 | convenience | 기타 |
|---|---|---|---|
| member | `MemberCommandService`(가입·로그인·캐릭터 변경), `MemberQueryService`(내 정보) | `MemberConvenience` | |
| planner | `SubjectCommandService`, `TaskCommandService`, `DailyPlanCommandService`, `TimetableCommandService`, `DdayCommandService`, `PlannerQueryService`(플래너 화면·최근 7일) | `SubjectConvenience`, `TaskConvenience`, `DailyPlanConvenience` | |
| room | `RoomCommandService`(생성·코드 입장), `RoomQueryService`(목록), `RoomPresenceService`(하트비트·퇴장, Redis), `RoomChatCommandService`(채팅 보내기, Redis) | `RoomConvenience` | `RoomCleanupScheduler` (3일 비어 있던 방 정리) |
| study | `StudyRecordService`(Redis 누적·오늘 조회), `StudyRecordQueryService`(지난 날짜) | | `StudyRecordFlushScheduler` (1분마다 DB 반영) |

중간 과제는 빈 방 정리를 목록 조회 안에서 했다. PNUops의 `OrphanImageCleanupScheduler`처럼 스케줄러로 뺀다.

### 따를 규칙 (PNUops 리뷰 컨벤션)

- **책임 위치:** 자기 상태로만 판단하는 건 엔티티(`Room.isFull(count)`, `Room.isPrivate()`, `Task.isDone()`), repo를 쓰는 조회·검증은 convenience, 쓰기는 command 서비스가 repo를 직접 호출한다.
- **예외:** 엔티티는 예외를 던지지 않고 boolean 예측 메서드만 둔다. 예외는 서비스·convenience에서 `<모듈>Exception(<모듈>ExceptionType.XXX)`로 던진다.
- **엔티티 생성:** 서비스에서 builder로 만든다. 정적 `create` 팩토리를 만들지 않는다.
- **네이밍:** `validateExistRoom`, `getValidateExistRoom`. boolean은 `is~`. `from`/`of`는 DTO·엔티티 매핑에만 쓴다.
- **스타일:** 파라미터·지역 변수에 `final`. `class` 선언 바로 밑에 빈 줄. 서비스 의존성은 repository / convenience / service로 묶어 빈 줄로 구분한다.
- **트랜잭션:** command 서비스는 `@Transactional`, query 서비스와 convenience는 `@Transactional(readOnly = true)`.
- **요청 DTO:** record + Bean Validation(`@NotBlank`, `@Size` 등). 메시지는 지금 api의 한국어 문구를 그대로 쓴다.
- **테스트:** 모듈별 Fixture(`MemberFixture` 등)와 서비스 테스트. 테스트 메서드명과 `@DisplayName`을 맞춘다.

## 5. 데이터 저장소

### 나누는 기준

| 저장소 | 넣는 데이터 | 기준 |
|---|---|---|
| PostgreSQL | 계정, 과목, 할 일, 데일리 플래너, 시간표, D-DAY, 방, 비공개 방 권한, 공부 기록(확정분) | 오래 남고, 서로 관계가 있고, 나중에 조회한다 |
| Redis | 접속 상태(presence), 채팅(방마다 최근 100개), 방 락, rate limit, 캐시, 오늘 공부시간 실시간 카운터 | 몇 초마다 바뀌거나 곧 사라진다 |

### 테이블 설계 규칙 (PNUops 기준)

- **이름:** 테이블·컬럼은 단수형 snake_case (`member`, `daily_plan_task`). boolean 컬럼은 `is_` 접두사 (`is_done`, `is_private`, `is_deleted`). 순서 컬럼은 `item_order`.
- **기본 키:** 모든 테이블에 `id bigint` 자동 증가 PK(JPA `GenerationType.IDENTITY`)를 두고, 자연 키는 복합 PK 대신 UNIQUE 제약으로 건다.
- **공통 컬럼:** 모든 테이블에 `created_at`, `updated_at` (`BaseEntity` + JPA Auditing).
- **soft delete:** 주요 엔티티(`member`, `subject`, `task`, `room`)는 `is_deleted` + `@SQLDelete` + `@SQLRestriction("is_deleted = false")`. 연결·기록 테이블(`daily_plan_task`, `timetable_slot`, `room_access`, `study_*`)은 PNUops의 `team_like`처럼 실제로 지운다.
- **관계:** 같은 모듈 안은 `@ManyToOne(fetch = LAZY)`(예: `Task` → `Subject`, `DailyPlanTask` → `DailyPlan`), 다른 모듈은 `Long memberId`처럼 id 컬럼으로만 참조한다.
- **FK 제약:** PNUops처럼 DB에는 FK 제약을 걸지 않는다. 함께 지워야 하는 데이터(과목 삭제 시 할 일·오늘 목록)는 command 서비스에서 지운다.
- **제약 이름:** UNIQUE는 `uk_<테이블>_<컬럼>`, 인덱스는 `idx_<테이블>_<컬럼>`. 지워지지 않은 행끼리만 유일해야 하면 부분 UNIQUE 인덱스(`WHERE is_deleted = false`)를 쓴다. PNUops의 `uq_memo_active_submission`과 같은 목적이다.
- **enum:** `@Enumerated(EnumType.STRING)`.

### 테이블 초안

```
member           id, username, name, character, password, is_deleted, created_at, updated_at
                   uk_member_username (username)
subject          id, member_id, name, color, is_deleted, created_at, updated_at
                   idx_subject_member_id (member_id)
task             id, member_id, subject_id, title, is_done, done_at, is_deleted, created_at, updated_at
                   idx_task_member_id (member_id)
daily_plan       id, member_id, plan_date, goal_min, memo, created_at, updated_at
                   uk_daily_plan_member_date (member_id, plan_date)
daily_plan_task  id, daily_plan_id, task_id, item_order, created_at, updated_at
                   uk_daily_plan_task_plan_task (daily_plan_id, task_id)
timetable_slot   id, daily_plan_id, slot(0~143), subject_id, created_at, updated_at
                   uk_timetable_slot_plan_slot (daily_plan_id, slot)
d_day            id, member_id, title, target_date, created_at, updated_at
                   uk_d_day_member_id (member_id)
room             id, owner_id, name, max_members(4·6·8), is_private, code, last_active_at, is_deleted, created_at, updated_at
                   uq_room_active_code (code) WHERE is_deleted = false
room_access      id, room_id, member_id, created_at, updated_at
                   uk_room_access_room_member (room_id, member_id)
study_day        id, member_id, study_date, total_ms, created_at, updated_at
                   uk_study_day_member_date (member_id, study_date)
study_slot       id, member_id, study_date, slot, ms, created_at, updated_at
                   uk_study_slot_member_date_slot (member_id, study_date, slot)
study_subject    id, member_id, study_date, subject_id, ms, created_at, updated_at
                   uk_study_subject_member_date_subject (member_id, study_date, subject_id)
```

- **비밀번호:** PNUops처럼 `PasswordEncoderFactories.createDelegatingPasswordEncoder()`(bcrypt)로 `password` 컬럼에 저장한다.
- **날짜:** `date` 타입으로 저장하고 API에서는 지금처럼 `YYYYMMDD` 문자열로 바꿔 준다.
- **과목 삭제:** 과목과 그 과목의 할 일을 soft delete하고, 오늘 목록에서 그 할 일들을 지운다. 공부 기록(`study_subject`)은 남긴다 (지금 동작과 같음).
- **개수 제한:** "과목 20개, 할 일 300개"처럼 세고 나서 추가하는 작업은 트랜잭션 시작 때 `member` 행을 `SELECT … FOR UPDATE`(JPA `PESSIMISTIC_WRITE`)로 잠근다. 이게 `planner.lock`을 대체한다.

### 하트비트 경로는 PostgreSQL을 거치지 않는다

하트비트는 접속자마다 3초에 한 번 온다. 부하 테스트에서 가장 많은 요청이라, 여기서 DB를 조회하면 PostgreSQL이 먼저 병목이 된다.

- **로그인 사용자:** PNUops의 `MemberArgumentResolver`는 요청마다 `memberRepository.findById`를 부른다. 하트비트 컨트롤러만 `@LoginMember` 대신 JWT의 memberId(`MemberDetails`)를 쓰고, 이름·캐릭터는 캐시에서 읽는다.
- **캐시:** 회원 프로필, 방 정보, 플래너 스냅샷(과목·할 일·오늘 목록·시간표)은 `CacheRedisUtil`로 Redis에 둔다. 그 데이터를 바꾸는 command 서비스가 캐시를 지운다. 이름표의 '지금 하는 일'과 책상 위 책 더미는 스냅샷으로 메모리에서 계산한다.
- **비공개 방 권한:** 입장할 때(첫 하트비트)만 확인한다.
- **방의 `last_active_at`:** 매 하트비트가 아니라 입장·퇴장할 때만 갱신한다.
- **좌석 락:** `LockRedisUtil`(방마다 `SET lock:room:{id} NX PX` + Lua 해제)로 좌석 배정과 정원 확인을 묶는다. Redis 클라이언트를 하나로 유지하려고 Redisson은 쓰지 않는다.
- **공부시간:** 지금처럼 Redis 해시에 `HINCRBY`로 쌓고, 1분마다 PostgreSQL에 옮긴다 (아래).

### 공부시간을 1분마다 PostgreSQL에 반영

- **쌓기:** 하트비트마다 `study:{memberId}:{date}` 해시에 누적하고, `study:dirty` set에 `memberId:date`를 넣는다.
- **반영:** `StudyRecordFlushScheduler`(`@Scheduled(fixedDelay = 60_000)`)가 dirty 목록을 꺼내 Redis 값을 `study_*` 테이블에 upsert한다. 값을 더하지 않고 **현재 값으로 덮어쓰기** 때문에, 같은 작업이 두 번 돌아도 결과가 같다. 그래도 `LockRedisUtil`로 한 파드만 돌게 한다.
- **조회:** 오늘은 Redis에서, 지난 날짜는 PostgreSQL에서 읽는다. Redis의 공부시간 키는 반영한 뒤 2일 지나면 만료시킨다.
- **잃을 수 있는 양:** Redis가 통째로 날아가면 마지막 1분. Redis도 AOF로 기록하므로 실제로는 거의 없다.

### 연결 수

HikariCP 풀은 파드당 10개로 둔다. "api 파드 수 × 10"이 PostgreSQL `max_connections`(기본 100)를 넘지 않게 api HPA 최대치를 정한다.

## 6. 폴더 구조

```
studypals/
├── api/       build.gradle, settings.gradle, gradlew, Containerfile
│   ├── src/main/java/com/studypals/studypals/   global/ modules/
│   ├── src/main/resources/                      application.yml, db/migration/V1__init.sql
│   └── src/test/java/com/studypals/studypals/   modules/<모듈>/application, fixture/
├── vision/    app.py, auth.py, requirements.txt, Containerfile, models/
├── web/       중간 과제 src/web 복사, nginx/ 설정, Containerfile
├── k8s/       ConfigMap 3개 제거, postgres·vision 리소스 추가
└── compose.yaml   로컬 개발용 PostgreSQL·Redis
```

로컬에서는 `compose.yaml`로 PostgreSQL·Redis를 띄우고, 테스트는 Testcontainers로 돌린다.

## 7. Python → Spring 매핑

| 중간 과제 (Python) | Spring | 메모 |
|---|---|---|
| `server.py` 라우팅 테이블 | 모듈별 Controller | 경로·메서드·요청 필드 그대로 |
| `Request`의 쿠키 → 사용자 | `JwtAuthenticationFilter` + `@LoginMember` + `MemberArgumentResolver` | PNUops 구조. 토큰 위치만 다름 (9장) |
| `ApiError` | 모듈별 `<모듈>Exception` / `<모듈>ExceptionType` + `ExceptionAdvice` | 상태 코드·문구는 지금 그대로 |
| 본문 수동 검증 | request record + Bean Validation | |
| `redis_client.py` | JPA(PostgreSQL) + `RedisConfig`의 템플릿과 `global/util`의 Redis 유틸 | |
| `auth.py` | member 모듈 | |
| `planner.py`·`schedule.py` (JSON 통째 저장 + `planner.lock`) | planner 모듈, 테이블 + 트랜잭션 + `member` 행 잠금 | |
| `rooms.py` 방 정보 | room 모듈 `room`, `room_access` 테이블 | |
| `rooms.py` presence + `_lock` | `RoomPresenceService` + Redis 해시 + `LockRedisUtil` | |
| `study.py` | study 모듈, Redis 카운터 + `StudyRecordFlushScheduler` | |
| `healthz` / `livez` | Actuator `health/readiness`, `health/liveness` | readiness만 DB·Redis를 본다 |
| SIGTERM → `sys.exit(0)` | graceful shutdown + Deployment `preStop` sleep | |

중간 과제에서 프로세스 안에 남는 상태는 `rooms._lock`과 `planner.lock` 두 개다. 앞의 것은 Redis 락으로, 뒤의 것은 DB 트랜잭션으로 바뀌므로 api를 여러 개 띄울 수 있다.

## 8. API 계약 유지 체크리스트

프론트를 고치지 않으려면 응답이 지금과 같아야 한다. 0단계에서 녹화한 응답과 비교해 확인한다.

- **경로와 상태 코드:** 경로·메서드·요청 필드, 성공·실패 상태 코드 모두 그대로.
- **에러 본문:** `{"error": "문구"}`. 프론트(`api.js`)가 `error` 필드를 읽는다.
- **빈 값:** 값이 없으면 필드를 빼지 말고 `null`로 보낸다 (`doneAt`, `dday`, `plan`, `code` 등). Jackson의 `NON_NULL` 설정을 켜지 않는다.
- **ID:** DB가 `bigint`라 JSON의 ID가 문자열에서 숫자로 바뀐다. 프론트는 서버가 준 ID끼리만 `===`로 비교하고(플래너·시간표·멤버 목록 확인), URL의 방 ID는 요청 경로에만 쓰므로 영향이 없다. 녹화 비교 때는 ID 값을 정규화한다.
- **형식:** 날짜는 `"YYYYMMDD"` 문자열, 시간은 초 단위 정수(`totalSec`, `todaySec`), 시간표는 `{"칸 번호 문자열": subjectId}` 객체, 캐릭터는 지금 값(`bear`, `cat-black` 등). enum이면 `@JsonValue`로 이 값을 내보낸다.
- **로그인 쿠키:** HttpOnly 쿠키라 프론트 코드는 읽지 않는다. 브라우저가 알아서 보낸다.

## 9. PNUops와 다르게 가는 부분

| 항목 | PNUops | StudyPals | 이유 |
|---|---|---|---|
| DBMS | MySQL | PostgreSQL | 테이블 설계 규칙만 따른다. 마이그레이션 실패 시 자동 롤백, 부분 UNIQUE 인덱스 때문 (2장) |
| 스키마 적용 | `schema.sql`(DROP 후 CREATE) + `spring.sql.init.mode: always` | Flyway `V1__init.sql` (DROP 없음) | 그대로 쓰면 api 파드가 뜰 때마다(롤링 배포, 파드 재시작) 테이블을 지운다. 파드 2개가 동시에 떠도 Flyway는 한 번만 적용한다 |
| 토큰 위치 | `Authorization: Bearer` 헤더 | HttpOnly 쿠키 | 탭을 닫을 때 퇴장을 보내는 `navigator.sendBeacon`은 헤더를 붙일 수 없다. 프론트가 토큰을 다루지 않아도 된다 |
| 쿠키 SameSite | `None` | `Lax` | web과 api가 같은 도메인이라 `None`이 필요 없다 |
| refresh token | 있음 | 없음 (30일 access token) | 지금 세션 정책과 같다. 범위를 늘리지 않는다 |
| 쓰기 응답 | 201 / 204, 본문 없음 | 200 + 본문 | 프론트가 쓰기 응답(갱신된 플래너 전체 등)을 받아 화면을 다시 그린다 |
| 에러 본문 | `{"message": ...}` | `{"error": ...}` | 프론트가 `error`를 읽는다 |
| 검증 에러 문구 | `[필드] 값 : 메시지` | 메시지만 | 사용자에게 그대로 보이는 문구라 지금 문구를 유지한다 |
| 비밀 설정 | `application-secret.yml` (classpath) | 환경변수 (k8s Secret) | 이미지 안에 비밀값을 넣지 않는다 |
| Java | 17 | 21 | 가상 스레드 |
| API 문서 | REST Docs (bootJar에 포함) | 다음 단계 | 이번 범위는 스택 전환 |

## 10. vision 서비스

**API**

| 경로 | 내용 |
|---|---|
| `POST /vision/detect` | 본문 JPEG (최대 64KB) → `{"detected": bool, "score": float}` |
| `GET /vision/healthz` | 모델이 로드됐는지 확인 (startup·readiness 프로브) |
| `GET /metrics` | Prometheus 메트릭 |

**설계**

- **판정 로직:** 지금 브라우저에 있는 로직을 서버로 옮긴다. 브라우저는 320×240 프레임을 통째로 보내고, 서버는 가운데 정사각형에서 먼저 찾고 못 찾으면 전체 화면에서 한 번 더 찾는다.
- **임계값:** YuNet은 BlazeFace와 점수 분포가 달라서 `MIN_SCORE`(현재 0.4)를 다시 맞춘다.
- **상태 없음:** 자리 비움 판정 상태는 브라우저가 가진다. vision은 DB를 쓰지 않으므로 CPU 기준 HPA만 걸면 된다.
- **모델:** ONNX 파일을 이미지에 넣는다. 시작할 때 다운로드하지 않는다.
- **인증:** 로그인 쿠키의 JWT를 api와 같은 `JWT_SECRET`으로 PyJWT(HS256) 검증한다. DB는 조회하지 않는다.
- **요청 제한:** nginx에서 쿠키 기준 `limit_req`를 건다. `limit_req_zone`은 http 영역이어야 하므로 UBI nginx의 `nginx.d/`에 둔다.
- **확장:** uvicorn 워커 1개, `cv2.setNumThreads(1)`. 파드 수로 확장하고 HPA는 CPU 70% 기준.
- **개인정보:** 프레임은 메모리에서 판정한 뒤 바로 버리고, 저장하거나 로그에 남기지 않는다. 중간 과제 README의 "영상은 서버로 보내지 않음" 문구는 이 내용으로 바꾸고 화면에도 표시한다.

**브라우저 (`vision.js`)**

- MediaPipe를 빼고 `canvas.toBlob` → `fetch('/vision/detect')`로 바꾼다 (타임아웃 3초).
- 오류·타임아웃은 '판정 보류'로 처리하고 미감지 횟수에 넣지 않는다. 이렇게 하지 않으면 vision이 죽었을 때 모든 사용자가 자리 비움이 되고 타이머가 멈춘다.
- 감지 주기(1분, 안 보이면 10초 뒤 재확인)와 "연속 2번 안 보이면 자리 비움" 규칙은 그대로 둔다.

## 11. 방 안 상태 공유와 채팅

다른 사람의 얼굴 영상은 보여 주지 않는다. 서버가 영상을 중계하면 방 인원이 늘수록 트래픽이 제곱으로 늘고, 얼굴 영상을 서버에 올리게 된다. 대신 vision 판정 결과를 상태로 공유하고, 글로 소통할 수 있게 채팅을 추가한다.

### 전달 방식: 기존 하트비트

- 지금 앱은 3초마다 하트비트로 방 사람들의 상태를 주고받고, 상태에 맞춰 캐릭터 애니메이션을 바꾼다. 상태 공유와 채팅을 이 통로에 얹는다.
- WebSocket·WebRTC는 쓰지 않는다. 새 서비스, nginx·Route의 WebSocket 설정, 재연결 처리가 필요 없다.
- 감수하는 점: 다른 사람의 채팅이 최대 3초 늦게 보인다. 보낸 사람 화면에는 바로 표시하고, 보낸 직후 하트비트를 한 번 더 보낸다.

### 상태 공유

지금도 vision 판정이 `STUDYING`(집중 중)과 `AWAY`(자리 비움)를 정하고, 하트비트로 방 전체에 공유된다. 서버로 옮긴 vision을 그대로 연결하면 되므로 추가 작업은 없다.

### 채팅

- **보내기:** `POST /api/rooms/{roomId}/chat`, 본문 `{"text": "..."}`. 지금 방에 앉아 있는 사람(presence)만 보낼 수 있다.
- **받기:** 하트비트 요청에 `chatAfter`(마지막으로 받은 메시지 ID)를 보내면, 응답의 `chats`에 그 뒤 메시지가 온다. 처음 들어오면 최근 50개를 받는다. 한 번에 최대 50개로 자른다.
- **메시지 필드:** `id`, `memberId`, `name`, `text`, `sentAt`.
- **저장:** Redis Stream `chat:{roomId}`에 `XADD … MAXLEN ~ 100`. Stream ID가 메시지 ID이자 커서다. 방이 정리될 때 같이 지운다. PostgreSQL에는 저장하지 않는다.
- **제한:** 1~200자, 사용자당 10초에 5개 (`RateLimitRedisUtil`, 넘으면 429).
- **화면:** 공부방에 채팅 패널을 추가한다. 메시지는 `textContent`로 넣어 HTML이 실행되지 않게 한다.
- **코드 위치:** 보내기는 room 모듈의 `RoomChatCommandService`, 받기는 `RoomPresenceService`가 하트비트 응답에 붙인다. Redis만 쓰므로 "하트비트 경로는 PostgreSQL을 거치지 않는다" 원칙이 그대로 유지된다.
- **녹화 비교:** 하트비트 응답에 `chats` 필드가 추가된다. 0단계 녹화와 비교할 때는 이 필드를 빼고 비교한다.

### 이후 단계: 졸음 (`DROWSY`)

- **모델:** YuNet은 얼굴 위치와 점 5개(눈, 코, 입꼬리)만 줘서 눈을 감았는지 알 수 없다. 눈 감김 점수를 주는 모델(예: MediaPipe Face Landmarker의 `eyeBlinkLeft/Right`)로 vision을 바꿔야 한다.
- **감지 주기:** 졸음은 몇 초 동안 계속 눈을 감고 있는지를 봐야 하므로 1~2초에 한 장은 필요하다. 지금(1분에 한 장)보다 vision 요청이 수십 배 늘어서, vision HPA와 [비전 폭증] 시나리오가 실제 부하 상황이 된다.
- **상태·캐릭터:** `DROWSY` 상태와 조는 애니메이션을 추가한다.
- **순서:** 스택 전환(0~6단계)과 채팅이 끝난 뒤 따로 진행한다.

### 여유 시: 캠 (WebRTC)

- 영상은 브라우저끼리 직접 주고받고(WebRTC P2P), 서버는 연결 정보만 전달한다. 연결 정보 전달용 WebSocket 서비스(`realtime`)를 api와 분리해 추가하고, 채팅도 그쪽으로 옮긴다. api를 배포해도 채팅·영상 연결이 끊기지 않게 하려는 분리다.
- **위험:** 학교·회사망이나 일부 모바일망에서는 브라우저끼리 직접 연결이 안 돼서 TURN 중계 서버가 필요하다. 클러스터에 띄우려면 UDP/TCP 포트를 열 LoadBalancer Service 권한이 필요하다.
- 기획서 P3(여유 시 항목)에 둔다.

## 12. 컨테이너와 k8s

**이미지 빌드**

개발 맥은 arm64, ROSA 노드는 amd64다. 로컬에서 에뮬레이션으로 Gradle을 빌드하면 느리므로, 지금은 BuildConfig(`oc start-build --from-dir`)로 클러스터 안에서 빌드한다. CI 단계에서 Tekton(OpenShift Pipelines)으로 옮긴다. 이것도 클러스터 안에서 빌드하므로 아키텍처 차이 문제가 없다.

**매니페스트 변경**

| 구분 | 내용 |
|---|---|
| 삭제 | `studyroom-api-code`, `studyroom-web-files`, `studyroom-nginx` ConfigMap, `scripts/gen_configmaps.py` |
| postgres 추가 | Deployment(`strategy: Recreate`) + PVC 1Gi + Service. readiness는 `pg_isready`. Redis와 같은 방식 |
| Secret | `studyroom-secret`에 `POSTGRESQL_USER`, `POSTGRESQL_PASSWORD`, `POSTGRESQL_DATABASE`, `JWT_SECRET` 추가 (`SESSION_SECRET` 대체) |
| api Deployment | replicas 2, 새 이미지, 프로브 `:8081/actuator/health/{readiness,liveness}`, JVM 기동 때문에 startupProbe 추가, `maxUnavailable: 0`, `preStop` |
| api 자원 | requests 250m/384Mi, limits 1코어/768Mi, `-XX:MaxRAMPercentage=75` |
| api 환경변수 | `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`, `COOKIE_SECURE`, `DB_HOST`, `POSTGRESQL_*`, `JWT_SECRET`. `application.yml`에서 `${...}`로 읽는다 |
| vision 추가 | Deployment·Service·HPA. `JWT_SECRET`을 Secret에서 읽는다 |
| 빌드용 | BuildConfig·ImageStream 3세트 (api, vision, web) |

## 13. 작업 순서

| 단계 | 할 일 | 완료 기준 |
|---|---|---|
| 0 | 중간 과제 Python api를 로컬에서 띄우고, 23개 엔드포인트(헬스체크 2개 포함) 응답을 녹화하는 스크립트 작성 | 비교 기준 응답 파일 확보 |
| 1 | Spring 골격: `compose.yaml`, Flyway V1, `global` 패키지(base·config·error·security·util), Actuator, member 모듈 | 가입·로그인·`/api/me` 응답이 녹화와 일치 (ID 정규화) |
| 2 | planner 모듈 | 녹화와 일치. api 2개에 같은 사용자 요청을 동시에 보내도 개수 제한이 지켜지고 항목이 사라지지 않음 |
| 3 | room, study 모듈 + 캐시 + 공부시간 1분 반영 스케줄러 | 녹화와 일치. 동시 입실 좌석 중복 0건. 하트비트 처리 중 SQL 0건 (SQL 로그로 확인) |
| 4 | vision 서비스 + `vision.js` 수정 | 로컬 카메라로 자리 비움·복귀 확인, 임계값 조정 완료 |
| 5 | Containerfile 3개 | 임의 UID(`--user 1000680000:0`)로 api·vision·web 모두 정상 실행 |
| 6 | k8s 매니페스트 갱신, 클러스터 배포, README 갱신 | 배포 후 헬스체크 통과, 아키텍처·개인정보 문구 갱신 |
| 7 | 채팅 (11장) | 두 계정이 같은 방에서 3초 안에 서로의 메시지를 봄. api 2개에서도 동작. 10초 안의 6번째 메시지는 429. 하트비트 처리 중 SQL 0건 유지 |

1~3단계(Spring 포팅과 DB 설계)가 가장 크다. 채팅은 기존 기능 포팅(0~6단계)과 섞이지 않게 마지막에 따로 넣는다. 0단계 응답 녹화가 있어야 "기능은 그대로, 스택만 바뀌었다"를 증명할 수 있으므로 생략하지 않는다.

## 14. 이 계획에서 다루지 않는 것

다음 단계(기획 명세서 Sprint 2~3)에서 다룬다.

- 졸음 판정 (11장 '이후 단계'), 캠과 WebSocket (11장 '여유 시')
- ArgoCD GitOps 배포(필수), Helm Chart, `dev`/`prod` 분리, CI(Tekton, 가산점)
- api HPA, Prometheus/Grafana, JSON 로그 + LokiStack
- 관리자 대시보드와 k6 부하 시나리오
- REST Docs API 문서
- PostgreSQL 백업 CronJob(`pg_dump`), 오퍼레이터를 이용한 이중화
- 중간 과제 Redis 데이터 이전
- 기준선(B1~B4) 측정. 단, 스택을 바꾸기 전에 중간 과제 구조 그대로 먼저 재야 한다.

## 15. 시작 전에 확인할 것

- ROSA 네임스페이스에서 BuildConfig·ImageStream을 만들 권한이 있는지
- 네임스페이스 할당량에 PVC 2개(PostgreSQL, Redis)와 늘어난 메모리가 들어가는지
