# StudyPals 고도화 TODO

[PRD.md](PRD.md)를 기준으로 **이미 완료된 1단계 스택 전환 이후** 실제로 수행해야 할 작업과 세부 체크리스트를 정리한 문서입니다.

> **현재 완료 상태 요약 (2026-12-17):**
> - 스택 전환(S2-0 · S2-3 · S3-1): Spring Boot 3.5 `api` 전환, PostgreSQL 16 + Redis 7 이원화, Redis 분산 락(`LockRedisUtil`), `graceful shutdown` + `preStop` + `:8081` 프로브, `vision` 서비스(FastAPI + YuNet, `vision-hpa.yaml`), 방 안 채팅(3초 하트비트 + Redis Stream), `Containerfile` 3종, `k8s/` 매니페스트 17개 작성 완료.
> - 배포 자동화: Helm 차트(S2-4), Argo CD GitOps(S2-6, dev · prod 자동 동기화 + webhook), Tekton CI(S2-5, Pipelines as Code webhook: PR 파이프라인 · main 머지 파이프라인). main에 앱 코드가 머지되면 이미지 빌드 → `deploy` 커밋 → dev 반영까지 사람 손 없이 이어진다 (12/9 · 12/10 `deploy` 커밋 10개 모두 자동, M1 3분 36초). 앱 Secret(`studyroom-secret`)은 Sealed Secrets로 Git에서 관리한다 (#32, dev · prod. 목록은 [SECRETS.md](SECRETS.md)).
> - 확장 · 모니터링: `api` HPA 2~8(S3-3, #35). 12/9 650명 부하에서 8개까지 늘고 끝나면 2개로 돌아왔다. `team1`에 COO Prometheus · Alertmanager · Grafana(S3-4, #38): dev · prod `api` · `vision` 수집, 서비스 현황 · 채팅 웹소켓 · 로그 대시보드, 5xx 메일 알림. [k8s/monitoring/README.md](../k8s/monitoring/README.md)
> - 관리자 대시보드(S2-8 · S3-6, #54~#59): dev `/admin/`에서 버전 · 지표 · 파드를 보고 시연 버튼 5개를 누른다. 방 채팅은 스위치로 웹소켓 전환 (#46, 12/9 dev 전환).
> - After 측정(6장): M1~M5 목표 달성 (`PRD.md` 3장). M6는 12/10에 쟀다 (기록은 #82).
> - 12/17: dev 스모크 테스트 통과 시 prod 승격 PR 자동 생성(S3-8, #111). 첫 승격 #112로 prod도 `54af3e0`. NetworkPolicy · 백업은 dev · prod 모두 켬(#107). Loki 로그 패널 확인(S3-5, #109).
> - 남은 일: 롤백 검증의 Flyway 실패 시나리오, 시연용 디자인 변경(2.2), 웹소켓 남은 작업(2.3), DoD 점검, 시연 리허설 · 발표 자료.

---

## 1. 사전 확인 및 기준선(Before) 측정 (Sprint 2 최우선) — 팀원B · 팀원C

### 1.1 ROSA 클러스터 환경·권한 확인 (`S2-1`) — 팀원B
확인 결과(2026-11-30, #9)는 [ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md)에 정리했다.
- [x] **네임스페이스 전략 확인:** `dev` / `prod` 네임스페이스 2개 생성 가능 여부 확인 (불가 시 단일 네임스페이스 내 Helm 릴리스 분리로 결정)
  - 결과: 팀 계정 `team11`~`team14`는 그룹 `team1`로 네임스페이스 `team1` 하나를 `admin`으로 같이 쓴다. 프로젝트 직접 생성은 되지만 새 프로젝트에는 Argo CD `managed-by` 라벨이 없어 배포 대상이 아니었다. 조교에게 요청해 `team1-dev` · `team1-prod`가 생겼다 (2026-11-30, 라벨 · 그룹 권한 · Argo CD 컨트롤러 권한 · AppProject 확인) → **dev · prod는 네임스페이스로 분리 확정**, `team1`은 빌드 · CI용
- [x] **쿼터 및 보안 검증:** 네임스페이스 `ResourceQuota`, `LimitRange`, `restricted-v2` SCC 정합성 확인 (`api`, `vision`, `web`, `postgres`, `redis`의 `requests`/`limits` 합계가 할당량 안에 드는지 점검)
  - 결과: `ResourceQuota` · `LimitRange` 없음. 노드는 다른 팀과 같이 쓰므로 부하 상한은 유지. SCC UID 범위 `1000850000/10000`, Pod Security `baseline`(audit · warn만)
- [x] **클러스터 Operator 설치 여부 확인:**
  - OpenShift GitOps (ArgoCD) — **과제 필수 요건(공지)**. 팀 네임스페이스를 대상으로 Application을 만들고 동기화할 권한이 있는지 가장 먼저 확인
    - 결과: 1.22.4 설치. `team1`이 클러스터 Argo CD(`openshift-gitops`) 관리 대상이고, Argo CD 컨트롤러는 `team1`에서 admin에 가까운 권한이 있다
    - Application은 Cluster Argo CD에 OpenShift 계정으로 로그인해 만든다 (UI 확인). dev는 AppProject `team1-dev`, prod는 `team1-prod`. `team1` 네임스페이스에 직접 만든 Application은 동기화되지 않을 가능성이 높다
    - AppProject `team1`: Source repositories `*`, Destinations `team1`만, 클러스터 범위 리소스와 `ResourceQuota` · `LimitRange`는 배포 불가, 나머지 네임스페이스 리소스는 모두 허용. 팀 계정으로는 수정 불가
    - dev · prod용 AppProject `team1-dev` · `team1-prod`가 따로 있다 (2026-11-30 조교 추가, Argo CD RBAC까지 반영)
  - OpenShift Pipelines (Tekton) — 공지로 ROSA 제공 확인됨. 네임스페이스에서 `Pipeline` · `PipelineRun` · `EventListener`를 만들 권한만 확인 (CI는 가산점)
    - 결과: 1.24.4 설치. `Pipeline` · `PipelineRun` · `EventListener` · Pipelines as Code `Repository` 생성 가능, `pipeline` SA와 공용 Task(`buildah`, `git-clone` 등) 있음
    - 클러스터에 GitHub App이 없어서(`pipelines-as-code-info`의 `provider` 비어 있음) Pipelines as Code는 webhook + GitHub 토큰 방식으로 연결한다 (3.3 트리거 연결)
  - User Workload Monitoring (Prometheus / Grafana) — 미설치 시 팀 네임스페이스 내 경량 Prometheus/Grafana 직접 설치
    - 결과: UWM `ServiceMonitor`(`monitoring.coreos.com`) 생성 권한 없음. Cluster Observability Operator 1.5.5의 `MonitoringStack` · `ServiceMonitor`(`monitoring.rhobs`)는 생성 가능 → COO로 Prometheus, Grafana는 직접 설치 (4.2)
  - LokiStack / Tempo — 미설치 시 로깅·트레이싱 범위 조정
    - 결과: LokiStack(Logging 6.7) 있고 그룹 `team1`에 앱 로그 조회 권한 있음. Tempo 없음 → 09 트레이싱 제외
- [x] **남은 확인 (S2-1 후속):** 자세한 내용은 [ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md) 7장
  - [x] **Argo CD 첫 동기화 (필수):** 첫 dev 배포(3.2) 때 AppProject `team1-dev`로 `team1-dev` 대상 Application을 실제로 만들어 동기화되는지 확인. 처음에는 수동 동기화로 시작 (2026-12-01 dev · prod 등록 · 동기화, [argocd/README.md](../argocd/README.md))
  - [x] **AppProject `team1-dev` · `team1-prod` 규칙:** Argo CD UI에서 두 프로젝트의 Destinations(각자 같은 이름의 네임스페이스) · Source repositories · 리소스 규칙 확인 (첫 배포 전) (2026-12-01 확인, ROSA_ENV_CHECK 7장)
  - [x] **부하 테스트 상한:** 동시 가상 사용자 수 · 파드 수 · 테스트 시간 상한과 피할 시간대 문의
    - 강사님 답변(2026-12-17 기록): 접속 폭증 700명 · 15분을 포함해 부하는 편하게 정하면 된다 (제한 · 피할 시간대 없음)
  - [x] **COO MonitoringStack:** 실제로 만들어 Prometheus가 뜨는지와 리소스 사용량 확인 (4.2)
    - 2026-12-02 `team1`에 MonitoringStack `studypals` 생성, `Available=True`. Prometheus request CPU 160m · 메모리 434Mi(사이드카 포함), 사용량 CPU 5m · 메모리 90Mi (트래픽 거의 없을 때)
  - [x] **UWM 활성 여부 (선택):** 웹 콘솔 Observe → Metrics에서 `team1` 메트릭 조회 여부 확인. Argo CD는 UWM `ServiceMonitor`도 만들 수 있어 대안이 될 수 있음 (4.2)
    - COO로 확정해 UWM은 따로 확인하지 않았다. 플랫폼 메트릭은 클러스터 모니터링 `thanos-querier` 네임스페이스 조회 포트로 Grafana에서 읽는다 (4.2)
  - [x] **LokiStack 조회:** 첫 배포 후 웹 콘솔 Observe → Logs에서 `team1-dev` · `team1-prod` 앱 로그가 보이는지 확인. 새 네임스페이스에는 `workshop=pnu2026` 라벨이 없어서, 안 보이면 이 라벨이 로그 수집에 쓰이는지 조교에게 문의 (4.3)
    - 2026-12-02 두 네임스페이스 모두 보인다 (`team1-dev` api 접근 로그, `team1-prod` redis 로그). 라벨 없이도 수집되므로 문의할 필요 없음. 쿼리는 `{ kubernetes_namespace_name="team1-dev" } | json`처럼 네임스페이스를 지정해야 한다
  - [x] **restricted-v2 SCC:** 첫 dev 배포(`team1-dev`) 때 모든 파드가 그대로 뜨는지 확인 (Helm 첫 배포 때 전체 Pod `restricted-v2`로 기동, 3.1 "실제 클러스터 배포")

### 1.2 중간 과제 기준선 측정 (`S2-2` · `B1~B4`) — 팀원C
스택 전환 후 비교할 **Before 기준선**을 중간 과제 원본(`students/202355536/k8s/`)으로 먼저 측정한다.
- [x] **원본 배포:** `students/202355536/k8s/` 매니페스트 13개를 ROSA에 배포 (`team1` 네임스페이스, Route 제외 · Secret 새로 생성. B3 · B4 측정 후 삭제)
- [x] **k6 부하 스크립트 작성:** (가상 학생 시나리오 · 15초 끊김 지표는 #57 `charts/studypals/files/k6/students.js`로 작성, B2 측정에 그대로 쓸 수 있다)
  - 가상 학생 시나리오: 회원가입/로그인 → 방 입장 → 3초 간격 하트비트 반복
  - 측정 항목: `http_req_failed` 비율, `http_req_duration` p95, **가상 학생별 하트비트 간격 > 15초 발생 인원 수** 커스텀 메트릭 기록
  - 클러스터에서 돌릴 이미지: `team1/k6:2.4.0` (3.3 k6 이미지 미러링). 스크립트는 k6 2.x 기준으로 작성
- [x] **B1 (수동 배포):** 코드 1줄 수정 → `gen_configmaps.py` → `oc apply` → `oc rollout restart` → 새 버전 확인
  - 회당 시간 3회 측정으로 계획했으나, 시간은 M1과 비교하기에 맞지 않아 수동 단계 수 · 반영 확인 수단 · 되돌리기 · 이력 비교로 바꿨다. 1회 시도에서 수정이 반영되지 않은 것을 알아채지 못한 사례 포함. 과정은 `PRD.md` 2.4절 B1 상세
- [x] **B2 (처리 한계):** k6 가상 학생 수를 단계적으로 늘려 p95 > 1초 또는 에러율 > 1%가 되는 동시 접속자 수 기록
  - 결과: 약 325명 (325명 통과, 400명 실패). 단계별 값은 `PRD.md` 2.4절 B2 상세
- [x] **B3 (부하 중 배포):** B2 한계의 70% 부하를 유지하면서 `oc rollout restart` 실행 → 실패 요청 비율 및 15초 공백 인원 기록
  - 결과: 230명에서 실패 0.015%, 15초 끊김 0회
- [x] **B4 (파드 장애):** B3과 같은 부하에서 `api` 파드 강제 삭제(`oc delete pod`) → 정상 응답 복구 시간 기록
  - 결과: 약 12초 동안 응답 없음, 실패 3.9%, 15초 끊김 244회. 상세는 `PRD.md` 2.4절
- [x] **문서 반영:** 측정 결과를 `PRD.md` 2.4절 표에 기입

---

## 2. 앱 · 인프라 보완 (스택 전환 후속) — 팀원A

### 2.1 버전 노출 및 관측 기반 추가 (`S2-7`, `S3-5`) — 팀원A
- [x] **`GET /api/version` 추가 (`S2-7`):**
  - `api`에 이미지 태그(`APP_VERSION`)와 Git 커밋 SHA(`GIT_SHA`)를 반환하는 엔드포인트 구현 (환경변수로 주입)
  - M1(배포 리드타임) 측정 및 관리자 대시보드 현재 버전 표시에 사용
  - 외부 Route에서는 nginx가 404로 막으므로, 클러스터 안에서 `studyroom-api:8080/api/version`으로 호출
- [x] **k8s 환경변수 주입 (`S2-7` 후속, #5):** 3.1 Helm 차트 작업과 함께 진행
  - Helm `api` Deployment `env`에 `APP_VERSION`(`.Values.api.image.tag`)과 `GIT_SHA` 주입 (`app-configmap.yaml`에는 넣지 않음: 이미지와 무관한 고정값이 되고 이미지 `ENV`를 덮어씀)
  - `GIT_SHA`는 이미지 태그가 커밋 SHA면 같은 값, 아니면 빌드 인자(`ARG GIT_SHA`)나 OpenShift `OPENSHIFT_BUILD_COMMIT` 사용
  - 배포 후 `/api/version`이 `dev` / `unknown`이 아닌 실제 태그·SHA를 반환하는지 확인
    - 2026-12-02 `team1-dev`(이미지 `85f3b7e`) 클러스터 안에서 `{"appVersion":"85f3b7e","gitSha":"85f3b7e"}` 응답 확인
- [x] **JSON 구조화 로그 적용 (`S3-5`, #4):**
  - `api`: Spring Boot 내장 구조화 로그(`logging.structured.format.console: logstash`, 의존성 추가 없음) + 요청 로그 필터(`RequestLoggingFilter`). `trace_id` · `span_id`는 Micrometer Tracing(OTel bridge)이 요청마다 만든다 (exporter 없음). Actuator(`:8081`) 프로브는 남기지 않음
  - `vision`: `log_config.json`으로 uvicorn 로그까지 JSON 한 줄, 접근 로그는 `AccessLogMiddleware`가 남긴다. `/vision/healthz` · `/metrics`는 제외, 요청 본문 · 이미지 바이트 · 쿠키 · 쿼리 문자열은 남기지 않음
  - 두 서비스 공통 필드: `timestamp`, `level`(`INFO` · `WARN` · `ERROR`), `logger_name`, `message`, `trace_id`, 예외 시 `stack_trace`. 접근 로그는 `method`, `path`, `status`, `latency_ms`(숫자)를 더한다
  - 클라이언트가 보낸 잘못된 JWT 로그는 `WARN`으로 낮춰 `level=ERROR` 필터에 섞이지 않게 함

### 2.2 피크 부하 완화 보완 — 팀원A
- [x] **방 목록 응답 캐시 (#15):** 5초 폴링(`GET /api/rooms`) 부하를 줄이기 위해 Redis에 짧은 TTL 캐시 적용
  - 전체 방과 접속자 수를 `cache:room:list` 한 키에 TTL 3초로 공유한다. 회원별 키는 같은 회원의 다음 요청이 5초 뒤라 거의 적중하지 않는다
  - 비공개 방 노출 · 코드는 캐시에서 꺼낸 뒤 회원 접근 권한(`room_access`)으로 걸러 응답은 이전과 같다
  - 요청당 조회: DB 3번(회원 · 방 목록 · 접근 권한) + 방 개수만큼 Redis → 캐시 적중 시 DB 1번(접근 권한, 비공개 방이 없으면 생략) + Redis 1번. 회원은 `@LoginMember` 대신 토큰의 회원 id만 쓰고, 트랜잭션을 걸지 않아 캐시 적중 시 DB 커넥션을 빌리지 않는다
  - 방 생성 · 비활성 방 정리 때는 커밋 후 캐시를 지운다. 커밋 전에 목록을 다시 만들기 시작한 요청과 겹치면 옛 목록이 다시 쓰여 최대 3초 늦게 보일 수 있다. 접속자 수도 최대 3초 늦게 반영된다
  - 캐시 만료 순간 여러 요청이 동시에 목록을 다시 만들 수 있다(도입 전에는 모든 요청이 이 작업을 했다). 부하 테스트에서 만료 시점 지연이 튀면 접속자 수 조회를 Redis 파이프라인으로 묶는 것부터 검토
  - dev 반영: 2026-12-02 `c3be8db` (main 머지 파이프라인 첫 실행, 3.3)
- [x] **nginx 연결 재사용 (#16):** `web/nginx/api-proxy.conf`의 `/api/` 프록시를 `upstream` 블록 + `keepalive`로 변경
  - `upstream`은 http 컨텍스트에만 둘 수 있어 `api-proxy.conf`(server 컨텍스트)가 아닌 `web/nginx/upstream.conf`(`nginx.d`)에 둔다. 이름은 `studyroom-api-pool`(`_`가 든 이름이 Host로 가면 Tomcat이 400으로 거절)
  - 워커마다 유휴 연결 16개, 연결 수명 `keepalive_time 2s` · 유휴 `keepalive_timeout 1s`, 연결당 요청 `keepalive_requests 100`(Tomcat 기본값과 같음)
  - 연결 수명을 짧게 둔 이유: Endpoint가 빠진 뒤에도 이미 맺은 연결은 종료 중인 파드로 계속 간다. 수명 + 유휴 시간(3초)을 api preStop(`sleep 5`)보다 짧게 둬서 SIGTERM 전에 그 연결이 모두 닫히게 한다 (남는 2초는 Endpoint 제거 반영 시간). **api preStop을 줄이면 이 값도 함께 줄인다**
  - `/vision/`은 keepalive를 쓰지 않는다. HPA로 파드 수가 자주 바뀌고 uvicorn keep-alive가 5초로 짧다
  - 로컬 연결 재사용 검증(`ubi9/nginx-124` 이미지): 변경 전에는 요청마다 api 연결 1개(`Connection: close`). 변경 후 8초 부하에서 초당 약 800요청 6511건에 연결 87개, 초당 약 180요청 1420건에 78개, 초당 약 20요청 156건에 18개
  - 로컬 롤링 종료 검증: api 컨테이너 2개 앞에 kube-proxy 대신 HAProxy(TCP)를 두고 "drain(Endpoint 제거) → 5초(preStop) → SIGTERM"을 부하 중에 반복
    - 최종 설정: 초당 20~800요청에서 7번, 약 2만 2천 요청(POST 75%) 중 502 · 503 0건. SIGTERM 시점에 종료 파드로 남은 연결이 매번 0개
    - 연결 수명 제한 전(유휴 30초, 수명 1시간): 10번, 약 5만 요청 중 실패는 0건이었지만 초당 20~180요청에서는 종료 파드 연결이 2~8개 남아 있었다
  - dev 반영: 2026-12-02 `c3be8db` (main 머지 파이프라인 첫 실행, 3.3)
  - 클러스터 확인 (2026-12-17, 12/9 측정 기록 [measurements/after](measurements/README.md)): 230명 부하 중 api · web 롤링 재시작 5회(M2 3회 · M3 1차 · 2차. M2 마지막 1회는 부하와 일부만 겹침), 요청 117,567건에서 502 등 에러 응답 0건. k6는 4xx · 5xx 응답도 `http_req_failed`로 세는데, 실패는 M3 2차의 2건뿐이고 둘 다 응답이 아니라 연결 오류였다
    - 2건(11:09:30Z, `POST .../heartbeat`)은 `EOF`와 `connection reset by peer`이고, 대상 주소는 `studyroom-web` Service다. web → api 연결이 실패하면 nginx가 502로 응답하므로 이렇게 나오지 않는다. [배포]로 web 파드가 내려갈 때 k6가 web에 맺어 둔 연결이 닫힌 것으로 본다 (그때 web 로그는 Loki 보존 기간이 지나 남아 있지 않다). 브라우저는 Router를 거쳐 들어오므로 k6와 조건이 다르다
    - Before(B3) 실패 4건은 `connection refused`(web 파드가 연결을 받지 못함)로 종류가 다르다
    - Endpoint 제거 반영 시간(2초 이내)은 따로 재지 않았다. 연결 수명 3초 설정에서 502가 없었으므로 지금 값으로 충분하다고 본다
- [ ] **시연용 디자인 변경 준비:** Showcase에서 "눈에 보이는 버그/UI 수정 배포"를 시연할 프론트엔드 변경사항 준비

### 2.3 방 채팅 웹소켓 전환 및 연결 지표 (#46)
- [x] **채팅 지표:** 폴링 · 웹소켓을 같은 이름으로 비교하도록 `transport` 태그(`http` · `websocket`)를 둔다. 방 id · 회원 id는 태그로 쓰지 않는다
  - `studypals_room_chat_sent_total{transport,result}`: 전송 시도 (`result` = success · invalid_text · not_in_room · rate_limited · error)
  - `studypals_room_chat_message_size_bytes{transport}`: 성공한 메시지 크기(UTF-8)
  - `studypals_room_chat_delivered_total{transport}`: 수신자에게 내려간 채팅 수 (하트비트 응답에 실린 것 / 웹소켓으로 전달한 것)
- [x] **웹소켓 서버:** `/api/ws/chat?roomId=&after=`. 쿠키 JWT 인증, 방 접근 권한(비공개방 포함) 검사. 채팅 저장은 Redis Stream, 파드 간 전달은 Redis Pub/Sub(`chat:room:{roomId}`)이라 `api`가 여러 개여도 같은 방에 전달된다
  - 연결은 하트비트로 입장한 사람만 할 수 있고(접속자 목록 기준), 연결이 끊겨도 바로 퇴장하지 않는다. 30초마다 점검해 90초 동안 메시지가 없는 연결(클라이언트는 25초마다 ping)과 방에서 나간 사람의 연결을 닫는다
  - 출처 검사: Origin의 호스트가 요청 Host와 같을 때만 연결한다. 같은 클러스터 도메인의 다른 팀 페이지는 같은 사이트라 `SameSite=Lax` 쿠키가 실리므로 호스트로 막는다 (Origin이 없는 비브라우저 클라이언트는 허용)
  - 연결마다 전송 대기열(상한 200)을 두고 별도 스레드가 보낸다. 느린 클라이언트가 Pub/Sub 구독 스레드를 붙잡아 다른 방 전달을 막지 않게 하고, 못 따라오는 연결은 닫는다
  - 파드가 종료되기 시작하면 연결을 `1012`로 먼저 닫아 클라이언트가 다른 파드로 재연결하게 한다 (nginx의 짧은 연결 수명은 웹소켓에 적용되지 않는다)
  - 클라이언트가 보낸 메시지 `type`은 알려진 값만 지표 태그로 쓴다 (임의 값으로 지표가 늘어나지 않게)
- [x] **전환 스위치:** Redis `config:chat:transport`(`websocket` / 없으면 `polling`)를 하트비트 응답 `chatTransport`로 내려 클라이언트가 따라간다. 웹소켓이 끊겨 있으면(`wsConnected=false`) 하트비트가 채팅을 다시 실어 보낸다. 연결 중에는 하트비트에 채팅을 싣지 않되, Pub/Sub이 놓친 채팅을 건지도록 보낸 지 5초가 지났는데 못 받은 것만 보강한다. 채팅은 서버가 저장했다는 확인(`ack`)을 받은 뒤에야 입력창을 비운다. 값을 바꾸는 API는 관리자 대시보드(5)에서 만든다 → #59: api 내부 API + 대시보드 스위치
- [x] **웹 클라이언트 · nginx:** `chat-socket.js`(지수 백오프 + 무작위 지연 재연결, 재연결 때 `after`로 이어받기, 연결이 없으면 HTTP 전송으로 폴백), `/api/ws/` location(업그레이드 헤더, 읽기 제한 120초)
- [x] **지표는 시작할 때 0으로 등록:** 알려진 사유 · 종류 · 전달 방식 조합(채팅 48개 시리즈)을 파드가 뜰 때 0으로 만든다. 처음 쓸 때 만들면 Prometheus `rate()`가 새 시리즈의 첫 증가(0 → 1)를 놓쳐, 파드마다 첫 비정상 끊김이 대시보드에 안 잡힌다 (#48)
- [x] **연결 지표:** `studypals_room_chat_ws_connections`(현재 연결 수), `_opened_total`, `_closed_total{reason}`(normal · abnormal · server_restart · idle_timeout · left_room · room_deleted · slow_consumer · error), `_session_duration_seconds`, `_handshake_rejected_total{reason}`(disabled · bad_origin · not_in_room · forbidden · not_found · bad_request), `_messages_total{direction,type}`, `_bytes_total{direction}`
- [x] **로컬 검증:** 두 계정으로 웹소켓 채팅 · HTTP 전송 수신 · 재연결 이어받기, 프록시 재시작으로 연결을 끊었을 때 자동 재연결과 놓친 채팅 이어받기, SIGTERM 때 `1012` 종료, nginx 경유 38초 유휴 후에도 유지 확인
- [x] **남은 확인 (머지 후 dev):** OpenShift Route의 웹소켓 유휴 타임아웃. 스위치를 켠 채 방에 5~10분 앉아 연결이 유지되는지, `studypals_room_chat_ws_closed_total{reason="abnormal"}`가 늘지 않는지 본다. 끊기면 `charts/studypals/templates/route.yaml`에 `haproxy.router.openshift.io/timeout-tunnel` annotation을 추가한다 (`oc annotate`로 바꾸면 Argo CD가 되돌린다)
  - 결과(2026-12-09, #59 스위치로 웹소켓 전환): 한 연결이 8분 15초 동안 끊기지 않았다(12:37:04~12:45:19, 방을 나가 `left_room`으로 정상 종료). 25초 ping이 연결을 살려 두어 Route 유휴 타임아웃 문제는 없고 annotation은 추가하지 않는다. 그날 비정상 종료(`abnormal` · `idle_timeout` · `error`) 0건, 채팅은 웹소켓으로만 오갔다(보냄 · 전달 각 2건 → 4건, HTTP 0건)
- [x] **Grafana 패널 (#48):** 연결 · 메시지 · 네트워크 · 메모리 패널은 "studypals 채팅 · 웹소켓" 대시보드(`k8s/monitoring/dashboards/studypals-chat.json`)로 만들었다 (4.2)
- [x] **남은 작업:** 방 삭제 시 연결 닫기, k6 시나리오에 웹소켓 추가, 폴링 / 웹소켓 Before / After 측정(스위치를 바꿔 같은 코드로 비교)
  - 2026-12-17 머지: 방 삭제 시 연결 닫기(#115, PR #121, 종료 코드 `4404 room_deleted`), 종료 사유 지표와 재연결 중단(#116, PR #123), k6 채팅 부하 `chat.js`(#117, PR #124), 관리자 [채팅 폭증] 버튼(#118, PR #125, PRD 7.4)
  - 측정(#119, 2026-12-17 06:10~06:35 KST, dev): 결과는 [MEASUREMENTS.md](MEASUREMENTS.md) "채팅 전달 방식 비교". 200명, 채팅 전달 지연 평균 1.50초(폴링) → 4.3ms(웹소켓), 서버 하트비트 p95 26ms → 28ms(같음), 에러 · 하트비트 끊김 0, 정상 상태 api CPU 합계 평균 1.11 → 0.78코어(HPA 파드 수가 달라 참고값). 1회 측정
  - 부하 중 전환에서 채팅은 끊기지 않았다. 폴링 → 웹소켓 전환 직후 약 1초 동안 파드별 전송 방식 캐시(1초) 때문에 핸드셰이크 거절 11건(200명 중 5.5%)이 났고 클라이언트가 재연결했다

---

## 3. ArgoCD(CD) · Helm · CI 자동화 (Sprint 2 MVP) — 팀원B

> **공지 반영 (2026-11-30):** CD는 트랙 A/B 모두 **ArgoCD 기반 GitOps 필수**, CI 파이프라인은 **선택(가산점)**이다. ROSA에서는 Tekton 기반 OpenShift Pipelines를 쓸 수 있고 Jenkins 등도 허용된다.
> 진행 순서: **3.1 Helm → 3.2 ArgoCD(필수) → 3.3 CI(가산점)**. ArgoCD는 CI 없이도 배포되게 먼저 완성한다.

### 3.1 Helm 차트 패키징 (`S2-4`) — 팀원B
> **결정 (2026-11-30):** dev · prod는 별도 프로젝트 `team1-dev` · `team1-prod`로 나눈다. 조교가 두 네임스페이스와 Argo CD AppProject `team1-dev` · `team1-prod`를 만들어 줬다. `team1`은 이미지 빌드 · CI용으로 쓴다.

- [x] **`charts/studypals/` 차트 생성:** `k8s/`의 운영 리소스를 Helm 템플릿으로 이전 (`BuildConfig` · `ImageStream` 및 외부 Secret 제외)
  - Argo CD AppProject `team1` 규칙상 클러스터 범위 리소스(Namespace · ClusterRole 등)와 `ResourceQuota` · `LimitRange`는 넣지 않는다 (S2-1, [ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md))
  - 리소스 이름(`studyroom-api`, `studyroom-config` 등)은 네임스페이스마다 따로 있으므로 지금처럼 고정해도 된다. `web` 이미지에 들어 있는 nginx 설정(`studyroom-api:8080`)도 그대로 쓴다
  - 이미지는 `team1`에서 빌드하고(BuildConfig · Tekton) dev · prod는 전체 경로(`image-registry.openshift-image-registry.svc:5000/team1/studypals-api:<태그>`)로 참조한다. 지금의 짧은 이름(`studypals-api:latest`)은 ImageStream `lookupPolicy.local` 덕분이라 같은 네임스페이스에서만 동작한다. 이미지 저장소 경로는 values로 뺀다
  - `studyroom-secret`은 차트 밖에서 `team1-dev` · `team1-prod`에 같은 이름으로 각각 만든다 (값은 환경별로 다르게)
- [x] **`web` · `vision` 롤링 설정:** `studyroom-web`을 `replicas: 2`로 늘리고, `web` · `vision`에 `rollingUpdate.maxUnavailable: 0` 추가. web 종료 전 10초 대기·nginx graceful shutdown 및 종료 유예 60초, vision 종료 전 5초 대기 설정
- [x] **`PodDisruptionBudget` 추가:** `studyroom-api`용 PDB(`minAvailable: 1`) 추가. 활성 시 `api.replicas > minAvailable` 검증
- [x] **환경 분리:** `values-dev.yaml` · `values-prod.yaml` 작성 (이미지 태그, 레플리카 수, Route 호스트, 리소스 override 지원; 비밀값은 Secret 외부 관리 유지). `team1` 빌드 이미지 전체 경로 참조, 배포 대상 `team1-dev` · `team1-prod`
  - Argo CD Application 대상 네임스페이스는 dev → `team1-dev`, prod → `team1-prod`
- [x] **로컬 검증:** dev/prod `helm lint --strict`, `helm template` 및 회귀 테스트 전체 통과. 리뷰 후 숫자 태그 거부·ConfigMap 체크섬·PDB 경계 조건·롤링 오류 기록 및 Python `-O` 검증 보강. [검증 가이드](../charts/studypals/README.md)
- [x] **#5 환경변수 설정 구현:** API Deployment `env`로 `APP_VERSION` · `GIT_SHA` 주입. SHA 태그 자동 사용, 다른 태그는 `api.gitSha`로 명시
- [x] **서버 검증:** `team13` 계정으로 `team1-dev` 대상 리소스 16개 `oc apply --dry-run=server` 통과
- [x] **실제 클러스터 배포:** `team1`에서 소스 SHA `2a08326`의 web/api/vision 빌드·태깅, `team1-dev` 이미지 pull 권한·외부 Secret 준비 후 Helm 설치 성공. Deployment 5개 가용, PVC 2개 Bound, 전체 Pod `restricted-v2`, Route 및 API/vision health 200 확인
- [x] **기능 smoke test:** 테스트 계정 2개의 가입·로그인·방 생성·동시 입장·채팅 전달·퇴장 및 API 발급 JWT로 vision JPEG 추론 성공 (테스트 계정 2개·비활성 방 1개 잔존)
- [x] **web 저부하 롤링 검증:** 동일 digest의 시험 태그로 업데이트 후 SHA 태그 복원. 종료 보완 후 90초 동안 `/` 및 `/api/healthz` 각 145건, 총 290건 실패 0. 고부하·기존 사용자 세션 유지 검증은 별도
- [x] **#5 API 응답 검증:** PR #6이 포함된 실제 API 이미지 배포 후 내부 `/api/version` 응답과 태그·SHA 일치 확인 (2026-12-02, 2.1 참고)
- [x] **Secret 관리 개선 (#32):** Sealed Secrets(강사님 설치, 2026-12-02)로 Secret을 Git에서 관리. 목록 · 절차는 [SECRETS.md](SECRETS.md)
  - [x] 차트 `sealedSecret` 추가, api가 Secret 키를 하나씩 받도록 변경(키가 빠지면 기본값으로 뜨지 않음), `JWT_SECRET`이 바뀌면 `checksum/secret`으로 api · vision 자동 롤링, dev 전환 (현재 값 유지, 2026-12-11 #94)
  - [x] PR 파이프라인에 `chart-test` 추가 (helm lint + `tests/helm`, Argo CD와 같은 Helm v4.2.1, #94)
  - [x] prod 전환 (현재 값 유지, 2026-12-11 #96)
  - 하지 않음 (2026-12-11): `team1`의 `studypals-pac` · `studypals-deploy-key` · `studypals-grafana-admin` · `studypals-alertmanager-smtp`와 `team1-dev`의 `studyroom-admin-secret`(#55) 전환. 손으로 관리한다. 이유는 [SECRETS.md](SECRETS.md) 1장
  - 확인 (2026-12-07): dev · prod `JWT_SECRET`은 랜덤 키(dev 48바이트, prod 32바이트, 서로 다름)라 교체하지 않는다

### 3.2 ArgoCD GitOps 연동 및 승격·롤백 (`S2-6`, `S3-8`) — 팀원B · **필수**
- [x] **ArgoCD Application 구성:** 2026-12-01 dev · prod 등록 완료 ([argocd/](../argocd/README.md), #17)
  - `studypals-dev`: `values-dev.yaml` 추적, AppProject · 대상 네임스페이스 `team1-dev`, 자동 동기화(`automated`, `selfHeal: true`, `prune: true`)
  - `studypals-prod`: `values-prod.yaml` 추적, AppProject · 대상 네임스페이스 `team1-prod`, 자동 동기화 (Sprint 2는 승격 PR 머지로 반영)
  - GitHub push webhook → Argo CD `/api/webhook` 연결 (폴링 최대 약 4분 대기 제거)
  - Application 매니페스트도 저장소에 커밋해 GitOps 구성 자체를 Git으로 관리
  - 등록은 Argo CD UI 또는 `argocd app create -f`로 한다 (AppProject `team1-dev` / `team1-prod`). `team1` 네임스페이스에 `oc apply`로 만든 Application은 동기화되지 않을 가능성이 높다 (S2-1, [ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md))
- [x] **CI 없이 동작 확인:** BuildConfig(`oc start-build`)로 이미지를 빌드하고 `values-dev.yaml` 태그를 직접 커밋 → ArgoCD가 `dev`에 자동 반영되는지 확인 (필수 요건 단독 충족). 2026-12-01 #20 `85f3b7e` 배포, `/api/version` 응답 확인. prod 수동 승격(#23)도 확인
- [x] **자동 승격 파이프라인 (`S3-8`):** `dev` 배포 후 `/api/healthz`, `/api/version` 스모크 테스트 통과 시 `values-prod.yaml` 태그를 자동 승격
  - 강사님 답변(2026-12-17 기록): dev 테스트 통과 시 파이프라인이 `values-prod.yaml` 태그를 올리는 방식은 괜찮다. 이미지 태그는 서로 겹치지 않게 규칙을 정해 쓴다 (지금은 커밋 SHA 7자리)
  - 결정(2026-12-17): 스모크 테스트는 기능 버그를 거르지 못해서 prod에 바로 올리지 않고 **승격 PR을 자동으로 연다**. 머지는 approve 받아 사람이 한다. 파이프라인이 연 이전 승격 PR은 새 PR이 열릴 때 닫아 최신 하나만 남긴다 (#111, [.tekton/README.md](../.tekton/README.md) 6장)
  - 2026-12-17 새 두 단계(`smoke-test-dev` · `open-prod-pr`)만 수동으로 돌려 확인: 59초, dev `/api/version` 30번 연속 `54af3e0` · healthz 200 → 승격 PR #112. 같은 태그로 다시 돌리면 #112를 그대로 씀
  - #112 머지(19:32:54Z) → prod Deployment 이미지 변경 15초 → web · api · vision 롤아웃 완료 1분 5초. prod `/api/version` `54af3e0`, 재시작 · 5xx · 경고 로그 0. prod는 12/1 `85f3b7e` 이후 처음 올라감
  - 남은 확인: 앱 코드 머지로 빌드부터 승격 PR까지 전체가 도는지, 이전 승격 PR을 실제로 닫는지 (가짜 API로만 확인)
- [ ] **롤백 검증 (`M6`):** 의도적 에러 버전 배포 → `git revert` 커밋 → 3분 이내 원복 확인 (Flyway 마이그레이션 실패 시 PostgreSQL 트랜잭션 롤백 동작 포함)
  - 강사님 답변(2026-12-17 기록): 알림 후 자동 revert는 유스케이스에 있으면 권장하지만, 시간이 부족하고 목표에 없으면 하지 않아도 된다 (다음 개발 사항으로 가능)
  - 2026-12-10 에러 버전(#84, 방 목록 500) → 알림 → revert(#86): revert 머지부터 복구까지 3분 58초, 알림부터 7분 33초로 3분 넘음(이미지 재빌드). 같은 날 이미지 태그만 되돌린 재측정(#89 → #91)은 알림부터 복구 2분 4초, revert 머지부터 58초 ✅. Flyway 실패 시나리오는 남음 (`PRD.md` 3장 M6)
  - 2026-12-01 정상 버전 간 `git revert` 롤백 절차는 #21로 확인 (머지 → 완료 약 2분 25초, webhook 연결 전). webhook 연결 후 #25 롤백은 머지 → 완료 1분 0초 ([argocd/README.md](../argocd/README.md)). 에러 버전 · 알림 포함 시나리오는 남음

### 3.3 CI 파이프라인 구축 (`S2-5`) — 팀원B · 가산점
도구는 Tekton 기반 OpenShift Pipelines로 확정했다 (S2-1, `PRD.md` 13장, 고른 이유는 [ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md) 6장). 클러스터 안에서 빌드하므로 arm64 맥 → amd64 노드 문제와 외부 레지스트리 시크릿이 없다. 내부 레지스트리는 외부 주소가 없어서 클러스터 밖 CI는 이미지를 올릴 수 없다. 공용 Task(`buildah`, `git-clone`, `git-cli`, `argocd-task-sync-and-wait` 등)를 쓸 수 있다.
- [x] **GitHub Branch Protection 설정:** `main` 머지 시 PR 리뷰 1명 이상 필수. 파이프라인 결과를 GitHub 상태 체크로 보고할 수 있으면 CI 통과도 필수로 설정 (DoD 준수)
  - 결과: Ruleset `main 보호`로 적용 (2026-11-30, #1). approve 1명, 필수 체크 `rules`(PR 규칙 검사), force push · 삭제 차단, 우회는 Deploy key만. 자세한 설정은 [CONTRIBUTING.md](CONTRIBUTING.md) 5장
  - 2026-12-02 Tekton PR 파이프라인 status `Pipelines as Code CI / studypals-pr`를 필수 체크에 추가 (Ruleset `main 보호`, 팀원A). 이미 열려 있던 #29 · #31은 PR을 닫았다 다시 열어 PaC를 돌렸다. 클러스터 · PaC 장애나 토큰 만료 때는 이 체크를 잠시 뺀다 (CONTRIBUTING 5장)
- [x] **트리거 연결:** GitHub 웹훅 → Tekton Triggers(`EventListener` + Route) 또는 Pipelines as Code로 PR · `main` 푸시 이벤트 수신
  - 2026-12-02 Pipelines as Code webhook 방식으로 연결: `team1` Repository `studypals` + Secret `studypals-pac` + 저장소 webhook(Pull requests · Pushes · Issue comments · Commit comments). 토큰은 팀원A 발급(fine-grained, 이 저장소만), **만료 2027-01-01**. 그 전에 새 토큰으로 Secret `provider.token`을 바꾼다 ([.tekton/README.md](../.tekton/README.md) 2장)
  - 확인: #34에 커밋을 올려 PR 파이프라인이 webhook으로 자동 실행됨 (다섯 작업 성공, 3분). PR status `Pipelines as Code CI / studypals-pr` success, 결과 댓글은 토큰 주인(팀원A) 계정으로 달린다
  - 클러스터에 GitHub App이 없으므로 Pipelines as Code는 webhook 방식: `team1`에 `Repository`(`git_provider.secret` = 이 저장소 전용 GitHub fine-grained 토큰, `webhook_secret`) + 저장소 webhook(`openshift-pipelines/pipelines-as-code-info`의 `controller-url`). 결과는 commit status로 보고되므로 브랜치 보호 필수 체크에 그 이름을 등록 (S2-1, [ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md) 4장)
  - 토큰은 만든 사람 계정에 묶이고 만료되므로 만든 사람 · 만료일을 여기에 기록
- [x] **이미지 레지스트리 준비:** 내부 레지스트리(ImageStream) 사용. 이미지는 `team1`에서 빌드하므로(3.1) `team1`에서 `system:serviceaccounts:team1-dev` · `system:serviceaccounts:team1-prod`에 `system:image-puller` 권한 부여 (두 권한 모두 부여 완료, prod는 2026-12-01 #17)
  - 2026-12-02 `team1` RoleBinding `system:image-puller`(`team1-dev`) · `system:image-puller-0`(`team1-prod`) 확인
- [x] **Git 쓰기 권한:** `values-dev.yaml` 태그 커밋용 GitHub 토큰(또는 Deploy key)을 Secret으로 등록 (2026-12-02 Deploy key, `team1` Secret `studypals-deploy-key`. 아래 `main` 머지 파이프라인 참고)
- [x] **k6 이미지 미러링:** Docker Hub pull 제한 회피를 위해 k6 이미지를 팀 레지스트리로 복사
  - 2026-12-02 `team1`에 ImageStream `k6`([k8s/k6-imagestream.yaml](../k8s/k6-imagestream.yaml))로 `grafana/k6:2.4.0`을 가져옴. 레이어는 처음 받을 때 내부 레지스트리가 보관하고(`referencePolicy: Local`), 주기적 재가져오기는 끔
  - 쓸 때는 `image-registry.openshift-image-registry.svc:5000/team1/k6:2.4.0` (`team1`에서는 `k6:2.4.0`). `team1-dev` · `team1-prod`도 image-puller 권한으로 받을 수 있다
  - 확인: `team1`에서 이 이미지로 `k6 version` 파드 실행 → `k6 v2.4.0`, `restricted-v2` · 임의 UID로 정상 종료. 버전을 올릴 때는 파일의 태그를 바꿔 `oc -n team1 apply -f k8s/k6-imagestream.yaml`
- [x] **PR 파이프라인 (#8):** `./gradlew test`, `vision` `pytest`, `web`/`api`/`vision` Containerfile 빌드 검증
  - [x] 정의 작성: [.tekton/pull-request.yaml](../.tekton/pull-request.yaml) (Pipelines as Code, 연결 방법은 [.tekton/README.md](../.tekton/README.md))
  - 바뀐 경로(`api/` · `vision/` · `web/` · `.tekton/`, 이후 `admin/` · `charts/` 추가)에 해당하는 작업만 돌고, 문서 · `Release/` PR은 바로 통과한다. 필수 체크로 걸어도 롤백 PR이 테스트 · 빌드를 기다리지 않는다. 지금 작업 목록과 건너뛰기 규칙은 [.tekton/README.md](../.tekton/README.md) 1장
  - `api` 통합 테스트는 Testcontainers 대신 postgres · redis sidecar에 붙는다 (`TEST_DB_URL`이 있으면 sidecar, 없으면 로컬처럼 Testcontainers)
  - [x] 클러스터에서 직접 실행해 `git-clone` · `buildah` 공용 Task 파라미터(`SKIP_PUSH`)와 sidecar 기동 확인 (README 3장)
    - 2026-12-02 `team1`, `c3be8db`: 다섯 작업 전부 성공, 약 3분 30초 (`api-test` 2분 51초가 가장 김, sidecar DB로 통과, 이미지 push 없음). 공용 Task 버전 `git-clone` 0.4.1 · `buildah` 0.8.0
    - 같은 커밋을 `main` 기준으로 돌리면 다섯 작업 모두 건너뛰고 31초에 성공 (문서 · `Release/` PR 경로)
    - 두 실행은 검증 기록으로 `team1`에 남겨 둔다: `studypals-pr-manual-t7nzh`(전체 실행) · `studypals-pr-manual-qmmvr`(건너뛰기). 수동 실행이라 `max-keep-runs` 정리 대상이 아니고 PVC를 1Gi씩 잡고 있다. 지울 때는 `oc -n team1 delete pipelinerun <이름>` (PVC도 같이 지워짐)
  - [x] 트리거 연결 후 PR status 확인 → `main` Ruleset 필수 체크에 등록 (2026-12-02, 위 Branch Protection · 트리거 연결 참고)
- [x] **`main` 머지 파이프라인:**
  - `web` · `api` · `vision` · `admin` 이미지 빌드 및 커밋 SHA 태그 푸시
  - `values-dev.yaml`의 이미지 태그를 새 SHA로 자동 업데이트 및 커밋
  - 머지 시각 기록 (M1 리드타임 측정용)
  - 정의: [.tekton/push-main.yaml](../.tekton/push-main.yaml) (#33). `api/` · `vision/` · `web/` · `admin/`이 바뀐 push에만 돌고, 네 이미지(#55부터 `admin` 포함)를 SHA 7자리 태그로 빌드 · push한 뒤 `deploy` 커밋을 Deploy key로 `main`에 push. 머지 시각은 `deploy` 커밋 본문 `Source-Committed-At`에 남긴다
  - Deploy key: 2026-12-02 등록 (쓰기, 개인키는 `team1` Secret `studypals-deploy-key`에만 있음). 조직 설정에서 Deploy key가 꺼져 있어 켰다 (`deploy_keys_enabled_for_repositories`)
  - [x] 빌드 · push 부분 직접 실행: 2026-12-02 `c3be8db` 세 이미지 push 성공, 약 2분 20초
  - [x] 전체 실행: `deploy` 커밋 → Argo CD dev 반영 확인
    - 2026-12-02 webhook 없이 `c3be8db`로 직접 실행: 2분 37초 만에 `main`에 `f420036 deploy : dev 이미지 태그 c3be8db` push (Deploy key로 보호 규칙 우회, GitHub 로그 `Bypassed rule violations`). Argo CD가 바로 받아 dev 세 Deployment가 `c3be8db`로 롤링, `APP_VERSION` · `GIT_SHA` = `c3be8db`. 파이프라인 시작부터 새 api 파드 기동까지 약 3분 15초
    - 이 실행으로 #15(방 목록 캐시) · #16(nginx 연결 재사용)이 dev에 처음 반영됐다
  - [x] #33 머지 후 실제 앱 코드 머지로 자동 실행되는지, `deploy` 커밋에는 다시 돌지 않는지 확인
    - 12/9 · 12/10 앱 코드 머지마다 `deploy` 커밋이 자동으로 붙었다 (12/9 8개, 12/10 2개). #77 머지 → dev 반영 3분 36초 (6장 M1)
    - 2026-12-12 `team1`에 남은 push PipelineRun 6개(12/9~12/10)는 모두 앱 코드 머지 커밋에서 돌았다. `deploy` 커밋과 문서 · 차트만 바꾼 머지(#94 · #96 등)에는 실행이 없다

---

## 4. 오토스케일링 · 모니터링 · 로깅 (Sprint 3) — 팀원C

### 4.1 `api` HPA 및 DB 커넥션 보호 (`S3-3`) — 팀원C
- [x] **`api` HPA 추가 (#35):** Helm 차트에 `studyroom-api` HPA 작성 (`minReplicas: 2`, `maxReplicas: 8`, CPU 평균 사용률 기준)
  - [x] 차트 작성: `templates/api-hpa.yaml` (CPU 70%, vision과 같은 기준). HPA를 켜면 Deployment에 `replicas`를 쓰지 않고, PDB `minAvailable` 검증은 `minReplicas` 기준으로 한다
  - [x] 커넥션 한도 테스트: `(maxReplicas 8 + maxSurge 1) × HikariCP 10 = 90 ≤ 97`(`max_connections` 100 − 관리자 예약 3)을 Helm 테스트로 막는다. 실측은 #36
  - [x] 머지 후 dev · prod에서 `oc get hpa`로 지표(TARGETS)가 잡히는지, 부하 때 늘고 끝나면 줄어드는지, 8파드일 때 DB 커넥션이 80개인지(#36) 확인
    - 2026-12-12 dev · prod 모두 `cpu: 0%/70%`, 최소 2 · 최대 8, 현재 2. prod에는 부하를 걸지 않아 늘고 줄어드는 것은 dev에서만 봤다
    - dev 12/9 M5(650명): 19:40 2개 → 19:43 8개, 부하가 끝나고 20:06 2개 (KST, 1분 단위 조회. `PRD.md` 3장). M2(230명 부하 중 [배포] 반복, 21:57~22:13) 때도 8개까지 늘었다가 22:20 2개
    - DB 커넥션은 파드 수 × 10을 넘지 않았다. 8파드 80개, 부하 중 배포로 9파드일 때 90개가 최대(한도 97). 커넥션 대기(`hikaricp_connections_pending`) 최대 0, 획득 타임아웃 0 (`team1` Prometheus, 보존 기간인 12/9 03시~12/12 03시 조회)
  - 처음 반영될 때 Deployment에서 `replicas`가 빠지며 api가 한 번 1개로 줄었다가 HPA가 2개로 되돌린다. 부하 시연 중에는 머지하지 않는다
- [x] **커넥션 한도 검증 (#36):** 최대 8파드 × HikariCP 풀 10개 = 80 커넥션으로 PostgreSQL `max_connections`(100) 이내 유지 확인
  - 결과 (2026-12-02, dev 실측): `max_connections` 100, `superuser_reserved_connections` 3 → 앱 한도 97. 풀이 최소 = 최대 = 10이라 파드마다 요청이 없어도 정확히 10개를 잡는다 (2파드 20개). 8파드면 80개, 8파드에서 배포하면 90개
  - 롤링 재시작(`oc rollout restart`) 중 최댓값은 `(파드 수 + 1) × 10`이었다. 종료 중인 파드는 약 6초(`preStop` 5초 + 종료) 만에 커넥션을 반납하고, 다음 새 파드는 생성 후 약 12초 뒤에 커넥션을 열어 겹치지 않았다. 커넥션 획득 에러 0건
  - 부하 중에는 처리 중인 요청 때문에 종료가 길어질 수 있다 (graceful shutdown 최대 20초). 시연 3단계(부하 중 배포)에서 `hikaricp_connections_timeout_total`과 PostgreSQL `too many clients` 로그도 같이 본다
  - `/actuator/prometheus`에 `hikaricp_connections_active` · `_idle` · `_pending` · `_max` · `_timeout_total`이 나온다 (4.2 Grafana 패널용)
  - PostgreSQL 메모리: 놀 때 커넥션 하나에 약 1.5MB라 90개여도 `shared_buffers` 128MB를 더해 512Mi 한도의 절반 정도
  - 확인 쿼리: `oc exec <postgres 파드> -- psql -c "select count(*) from pg_stat_activity where application_name = 'PostgreSQL JDBC Driver'"`

### 4.2 Prometheus · Grafana 대시보드 및 알림 (`S3-4`) — 팀원C
매니페스트와 사용법은 [k8s/monitoring/README.md](../k8s/monitoring/README.md) (#38). 저장소는 컨테이너 안(Prometheus `emptyDir`, Grafana 내장 SQLite)으로 정했고, 파드가 다시 뜨면 메트릭 이력이 사라지므로 측정 결과는 문서로 옮긴다.
- [x] **메트릭 스크래핑 설정:** Cluster Observability Operator `MonitoringStack`으로 `team1`에 Prometheus를 띄우고, `ServiceMonitor`(`monitoring.rhobs/v1`)로 `api` `:8081/actuator/prometheus`, `vision` `:8000/metrics` 수집 (UWM `ServiceMonitor`는 권한 없음, S2-1)
  - 2026-12-02 `team1`에 Prometheus · Alertmanager. ServiceMonitor는 `team1`에 두고 `namespaceSelector`로 dev · prod를 고른다. Prometheus가 두 네임스페이스를 읽도록 Role · RoleBinding을 직접 만들었다 (`createClusterRoleBindings: NoClusterRoleBindings`). 수집 대상 6개(api 4 · vision 2) 모두 `up`
  - `api`에 `http.server.requests` 히스토그램 설정 추가 (p95 계산용). 이 PR이 배포된 뒤부터 값이 나온다
  - 파드 수 · HPA 상태 · 컨테이너 CPU는 플랫폼 메트릭이라 우리 Prometheus로는 수집되지 않는다. 웹 콘솔 Observe → Metrics에서 보이는지, Grafana에서 쓰려면 어떻게 연결할지 확인
    - Grafana가 클러스터 모니터링 `thanos-querier` 네임스페이스 조회 포트(`:9092`)에 직접 질의한다. Grafana 전용 ServiceAccount에 dev · prod `view`만 주고 그 토큰을 쓴다. HPA · Deployment · 컨테이너 CPU/메모리 모두 조회됨
- [x] **Grafana 대시보드 구성:** 클러스터에 Grafana가 없으므로 `team1`에 직접 배포
  - 동시 접속자 수(최근 20초 내 하트비트 기준), RPS, 하트비트 p95 지연(M5 ≤ 500ms)
  - HTTP `5xx` 에러율(M3 < 1%), `api` / `vision` 파드 수 및 HPA 상태
  - PostgreSQL HikariCP 활성 커넥션 수, Redis CPU·연결 수
  - 2026-12-02 Grafana 13.3.2와 "studypals 서비스 현황" 대시보드(ConfigMap 프로비저닝). "환경" 하나로 dev · prod 전환
  - 동시 접속자는 성공한 하트비트 초당 건수 × 3으로 **추정**한다. 정확한 "최근 20초 인원"이 필요하면 api에 게이지를 따로 추가해야 한다
  - **Redis 연결 수는 범위 밖:** Redis 자체 메트릭(`redis_exporter`)이 없다. Redis CPU와 api 쪽 Redis 명령 응답 시간만 본다
  - 하트비트 경로 라벨(`/api/rooms/{rid}/heartbeat`)은 처음엔 하트비트 요청이 없어 확인하지 못했다. 12/9 k6 측정의 서버 하트비트 p95가 이 라벨로 나왔고, 2026-12-17 dev Prometheus에도 이 라벨 시리즈가 있다
- [x] **채팅 웹소켓 대시보드 (#48):** "studypals 채팅 · 웹소켓"(`k8s/monitoring/dashboards/studypals-chat.json`). 연결 · 메시지 · 네트워크 · 메모리 패널을 `transport` 태그로 폴링과 웹소켓을 비교할 수 있게 구성했다. 앱 쿼리는 로컬 Prometheus에서 실제 데이터로 확인했고, 파드 네트워크 · 메모리(플랫폼)는 문법만 확인했다
  - 2026-12-17 클러스터 확인: dev · prod 모두 api · web 파드마다 `container_network_*_bytes_total`(`eth0`) 시리즈가 있고, 네트워크 패널 쿼리 4개와 메모리 쿼리가 값을 돌려준다. 12/9 M5(650명, 10:40Z 시작) 때 api 송신은 약 10KB/s에서 최대 1.1MB/s, web 수신은 0에서 547KB/s로 부하를 따라 움직였다 (Grafana `OpenShift (dev)` · `(prod)` 데이터소스로 조회)
- [x] **알림 설정 (`M6`):** `5xx` 에러율 임계치 초과 시 1분 이내 알림 발송 (Slack/웹훅 등) 확인
  - api 5xx 비율 1% 초과가 30초 이어지면 알림(규칙 평가 15초 간격). Alertmanager → Gmail SMTP 메일, 본문에 Grafana 알림 · 대시보드 · 무음 링크
  - 2026-12-02 테스트 알림: Alertmanager 발송 후 같은 분 안에 메일 도착. 5xx 발생부터 메일 도착까지 전체 구간은 6장 After 측정 때 잰다
  - 2026-12-10 M6: 5xx 기준 초과 30초 뒤 firing, 메일 같은 분 도착. 고장 시작부터 1분 26초

### 4.3 LokiStack 로그 연동 (`S3-5`) — 팀원C
- [x] **로그 수집 확인:** LokiStack에서 `studyroom-api`, `studyroom-vision` JSON 로그 조회 확인
  - 2026-12-02 `team1-dev`의 api 접근 로그가 `| json`으로 `status` · `latency_ms` · `path` · `trace_id` 필드까지 분리되는 것 확인. vision 로그는 아직 확인 안 함
  - 2026-12-06 Grafana(Loki 데이터소스) Explore에서 `{kubernetes_namespace_name="team1-dev"}`로 api · redis 로그 조회 확인. 앱 JSON이 OpenShift 로그의 `message` 문자열 안에 들어 있어서 한 번 풀어 읽어야 한다 (`k8s/monitoring/README.md`)
  - 2026-12-17 vision · prod 확인 (Grafana와 같은 계정 · 게이트웨이로 조회): dev vision 접근 로그가 `trace_id`로 모아 보기 패널에 나온다 (`POST /vision/detect 200 13ms`). prod는 최근 24시간 api 16줄 · redis 295줄, vision은 요청이 없어 7일 범위에서 기동 로그 8줄 · 접근 로그 1줄
- [x] **필터 쿼리 저장:** `status>=500`, `latency_ms>500` 지연·에러 필터 쿼리 저장 및 Grafana 대시보드 연결
  - #48: Loki 데이터소스(`grafana.yaml`)와 "studypals 로그 (에러 · 느린 요청)" 대시보드(`studypals-logs.json`)를 작성했다. 게이트웨이 `logging-loki-gateway-http.openshift-logging.svc:8080`은 `team1` 임시 파드에서 접속(200) 확인, Grafana 전용 ServiceAccount에 dev · prod `cluster-logging-application-view`를 줄 수 있는 것도 `--dry-run=server`로 확인했다. LogQL은 로컬 Loki에 같은 형식의 로그를 넣어 문법과 결과를 확인했다
  - 2026-12-06 클러스터 적용 완료. 로그 라벨 이름 확인됨(`kubernetes_namespace_name` · `kubernetes_pod_name`), 서비스 CA로 TLS 검증 통과, 대시보드 쿼리 `200 ok`. **데이터소스 "Save & test"는 네임스페이스 없는 요청이라 `permission to access this tenant`로 실패하는 것이 정상**이다 (권한이 네임스페이스 안으로 한정)
  - 2026-12-17 실제 로그로 패널 확인 (대시보드 쿼리를 변수만 바꿔 그대로 실행)
    - dev api 5xx: 12/10 M6(#84 · #89) 때 `GET /api/rooms → 500` 84건. 느린 요청: 같은 때 4건, 12/17 [접속 폭증] 중 `POST /api/auth/signup` 520ms 1건 (Prometheus 최대 0.522초와 맞음)
    - prod: 최근 24시간 5xx · 느린 요청 · ERROR 0건 (Prometheus도 72시간 0건)
    - vision 5xx · 느린 요청 패널은 `| status >= 500 or latency_ms > 500`이 모든 줄을 통과시켜 정상 요청(200 · 13ms)까지 잡았다. `label_format` 표시로 바꿔 12/10 api 로그 기준 88건(84 + 4)만 잡히고 vision 정상 요청은 0건인 것을 확인했다. 이유는 `k8s/monitoring/README.md` "로그(Loki) 연결 방식"
    - vision은 5xx · 느린 요청이 실제로 난 적이 없어서, 같은 조건을 api 로그로 확인했다
  - 필드 이름은 2.1 참고. LogQL 예(OpenShift 로그는 앱 JSON을 `message`에서 한 번 풀어야 한다): `{kubernetes_namespace_name="team1-dev"} | json app="message" | line_format "{{.app}}" | json | __error__="" | status >= 500` (ERROR 레벨은 라벨 이름 충돌을 피하려고 `| json app_level="level"`로 따로 꺼낸다. 전체 접두사는 `k8s/monitoring/README.md`), 느린 요청은 `| latency_ms > 500`, 한 요청의 로그 모아보기는 `| trace_id = "<값>"`

---

## 5. 관리자 대시보드 (`admin`) 구현 (`S2-8`, `S3-6`) — 팀원A

- [x] **`admin/` 서비스 구현 및 컨테이너화:**
  - 프론트 + 경량 API 서버 작성, `Containerfile` 생성, Helm 차트에 포함 (`requests`/`limits` 및 `restricted-v2` SCC: `runAsNonRoot`, `drop: ["ALL"]`, `RuntimeDefault` 적용)
  - #54: FastAPI 서버 + 정적 화면, `Containerfile`(`ubi9/python-312`, `USER 1001`), 관리자 로그인, 버튼 플래그(`ADMIN_ACTIONS_ENABLED`), PR 파이프라인 `admin-test` · `admin-build` 추가. [admin/README.md](../admin/README.md)
  - #55: Helm `admin`(dev만 켬, Service는 항상), 전용 Secret `studyroom-admin-secret`, nginx `/admin/` 프록시, main 머지 파이프라인이 admin 이미지도 같은 SHA로 빌드 · 태그 갱신
  - `web/nginx/api-proxy.conf`에 `/admin/` 프록시 경로 추가 (`studyroom-admin` 연결)
  - 일반 사용자와 분리된 관리자 인증 적용
  - 부하·장애 버튼 활성화 플래그(환경변수)로 평소 비활성화 가능하게 구성
- [x] **RBAC 최소 권한 설정:** `admin` 전용 ServiceAccount에 자기 네임스페이스 내 Pod 조회·삭제, Job 생성·조회, Deployment 조회, (CI 구축 시) `PipelineRun` 생성 권한만 부여
  - #55: Role `studyroom-admin`(Pod 조회 · 삭제, Job 생성 · 조회 · 삭제, Deployment · HPA 조회). #58에서 Deployment patch 추가, `team1` PipelineRun · TaskRun 조회는 `k8s/admin-pipeline-viewer.yaml`로 따로
- [x] **대시보드 화면 구현:**
  - 상단: 환경(`dev`/`prod`), 현재 버전(`/api/version`), 마지막 배포 시각
  - 지표: 동시 접속자, RPS, p95, 에러율, 파드 수(`api`·`web`·`vision`)·HPA 목표치, 배포 진행 상태
  - 하단: 이벤트 기록(누른 버튼, 시각, 실행 중 에러율·p95)
  - #56: 상단(환경 · 버전 · 마지막 배포 · 배포 상태)과 지표(동시 접속자 · RPS · 하트비트 p95 · 5xx 에러율 · 웹소켓 연결 · 비정상 끊김), 서비스별 파드 · HPA · CPU · 이미지 · 배포 진행. 지표는 `team1` Prometheus(Grafana와 같은 쿼리), 파드 · HPA는 Kubernetes API. 이벤트 기록은 #59
- [x] **Sprint 2 MVP 최소판 (`S2-8`, ~12/4):** 현재 버전·파드 수 표시 + **`[접속 폭증]`** 버튼 우선 구현
  - 2026-12-09 #56 · #57 머지로 완료 (일정보다 늦음). dev Route `/admin/`, prod는 `admin.enabled: false`
- [x] **5개 시연 버튼 구현 (`S3-6`):** 2026-12-09 #58 · #59 머지로 완료. M1~M6 측정에 그대로 썼다 ([MEASUREMENTS.md](MEASUREMENTS.md))
  1. **`[접속 폭증]`**: k6 Job 실행 (가상 학생 수·시간 상한 적용, 공용 Router 우회해 `studyroom-web` Service 직접 요청)
     - #57: `charts/studypals/files/k6/students.js`. 상한 700명(#66, B2 약 325명의 2배) · 유지 900초, 한 번에 부하 하나, 결과 요약을 화면에서 본다. 2026-12-09 dev에서 4명 40초 실행: 하트비트 46회 모두 200, 간격 3초, 15초 끊김 0
  2. **`[배포]`**: Tekton `PipelineRun` 트리거 (짧은 시연용 롤링 업데이트 재시작 모드 포함. CI 미구축 시 재시작 모드만 사용)
     - #58: 재시작 모드(api · web · vision 중 골라 롤링 재시작)로 구현. 같은 커밋으로 파이프라인을 다시 돌리면 이미지 태그가 같아 롤링 업데이트가 일어나지 않으므로 트리거는 두지 않고, 새 버전 배포는 main 머지로 한다. 대신 main 파이프라인 최근 3회와 단계별 진행을 읽기 전용으로 보여 준다 (`team1` 조회 권한은 `k8s/admin-pipeline-viewer.yaml`)
  3. **`[방 죽이기]`**: `api` 파드 1개 강제 삭제
     - #58: 준비된 api 파드 중 1개 무작위 삭제 (기본 유예 시간, B4와 같은 조건). 준비된 파드가 2개 미만이면 거절
  4. **`[비전 폭증]`**: 다수 클라이언트가 `/vision/detect`를 동시 호출하는 k6 Job 실행
     - #57: `vision.js`. 상한 60명 · 유지 600초. 2026-12-09 dev에서 3명 25초 실행: 판정 66회 모두 200
     - 2026-12-17 dev에서 60명(상한), 60초 늘리고 300초 유지: vision HPA 1 → 2 → 4, 시작 81초 만에 4파드 모두 Ready (새 파드는 생성 7초 뒤 Ready, 판정은 Ready 뒤에만 받음). k6 요청 19,830건 실패 0, 응답 p95 234ms. 4파드에서도 CPU 88~97%(목표 70%)라 60명이 최대 4파드로 감당하는 선. 부하가 끝나고 5분 20초 뒤 1파드 (S3-7, #133, [MEASUREMENTS.md](MEASUREMENTS.md))
  5. **`[무작위]`**: 위 액션을 정해진 시간 동안 무작위 순서·간격으로 실행
     - #59: [배포] · [방 죽이기] 중 고른 것을 30~900초 동안 20~300초 사이 무작위 간격으로 실행, 멈추기 버튼. 거절된 차례는 건너뛰고 이벤트에 남긴다
  - #59 이벤트 기록: 버튼마다 시각 · 내용 · 성공 여부 · 그때의 에러율 · 하트비트 p95 (admin 메모리, 최근 200개)
  - #59 채팅 전송 방식 스위치: api 내부 API(`/api/internal/chat-transport`, 내부 토큰 `INTERNAL_API_TOKEN`, nginx가 외부 차단)로 Redis `config:chat:transport` 조회 · 변경 (2.3)

---

## 6. 검증 · After 측정 · Showcase 준비 (`S3-9`, DoD) — 팀원C (공동)

- [x] **After 지표 실측 (`M1~M6`):** B1~B4와 동일한 시나리오로 고도화 환경 측정
  - `M1` 배포 리드타임: 10분 이내, 수동 0회 → 2026-12-09 #77 머지 → dev 반영 약 3분 36초, 머지 외 수동 0회 ✅ (prod는 승격 PR 1회 추가)
  - `M2` 배포 빈도: 부하 중 하루 10회 이상 무중단 배포 가능 검증 → 230명 부하 중 약 9분에 롤링 배포 3회, 실패 0% · 15초 끊김 0, 12/9 자동 배포 8회 ✅
  - `M3` 부하 중 배포 실패율: 1% 미만 → 2026-12-09 dev 230명 [배포] 중 0.008% ✅
  - `M4` 공부시간 끊김: 15초 공백 0명 → [배포] · [방 죽이기] 모두 0회 ✅
  - `M5` 피크 p95 응답 시간: B2 한계 2배 접속자에서 500ms 이하 → 650명에서 12~26ms ✅ (상세는 `PRD.md` 3장)
  - `M6` 복구 시간(MTTR): 알림 1분 이내, `git revert` 복구 3분 이내 → 2026-12-10 이미지 태그 롤백으로 고장부터 알림 25초, 알림부터 복구 2분 4초 ✅ (코드 revert는 이미지를 다시 빌드해 7분 33초)
- [ ] **Before / After 비교표 작성:** `PRD.md` 및 발표 자료에 실측 수치 반영 (`PRD.md` 3장 M1~M6 반영, 요약은 [MEASUREMENTS.md](MEASUREMENTS.md). 발표 자료 남음)
- [ ] **DoD 최종 점검:** 모든 컨테이너 `requests`/`limits`, `restricted-v2` SCC, ConfigMap/Secret 분리, `README.md`·`PRD.md` 최신화 확인
- [ ] **Showcase 시연 리허설:** `PRD.md` 11장의 "기말 전날 밤 11시" 7단계 시나리오 리허설
  - 리허설이 끝나면 시연 전에 dev의 `부하 <실행 id> <번호>` 방을 정리한다. 부하 방은 3일 뒤에야 자동으로 지워져, 리허설 때 생긴 방이 시연 화면 방 목록에 남는다 (2026-12-10 기준 206개)

---

## 7. 여유 시 확장 항목 (`P3`) — 팀원A · 팀원B · 팀원C

- ~~**트레이싱 (`09`)**~~ **제외 (S2-1):** 클러스터에 Tempo가 없다([ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md) 1장). Micrometer Tracing(OTel bridge)은 2.1에서 로그 `trace_id`를 만드는 데만 쓰고 OTLP exporter는 붙이지 않는다
- [x] **네트워크 격리 (`10`):** `NetworkPolicy` 적용 (`web → api:8080`, `web → vision:8000`, `api → postgres:5432`, `api → redis:6379`만 허용)
  - `/api/version`은 외부에서 막혀 클러스터 안에서만 호출하므로 `admin → api:8080`, 스모크 테스트(Tekton `PipelineRun` 파드) `→ api:8080`도 허용해야 함
  - #98: 차트 `networkPolicy`로 추가하고 dev에서 켬. 기본 차단 후 위 경로와 Router → web, k6 Job → web, `team1` Prometheus → api:8081 · vision:8000만 연다. dev 확인 후 prod (절차는 [차트 README](../charts/studypals/README.md) "네트워크 격리")
  - 2026-12-17 dev 확인: 화면 · 웹소켓 채팅 · 비전 판정, admin → api, 정책 적용 뒤 [접속 폭증] 100명 실패 0, Prometheus 수집 정상. 임시 파드 → postgres · redis · api 등은 막힘 (차트 README에 기록). 같은 날 prod에서도 켬 (#107)
  - 2026-12-17 prod 확인: 외부 Route `/` · `/api/healthz` · `/vision/healthz` 200, 수집 대상 3개 정책 적용 전후 계속 `up` = 1. prod 임시 파드 → postgres · redis · api · vision · web 막힘(같은 파드에서 Route는 열림). `team1` 파드는 Tekton 라벨(`tekton.dev/pipelineRun`)이 있을 때만 prod api:8080에 붙음
- [x] **백업 (`11`):** PostgreSQL `pg_dump` · Redis 백업 `CronJob` 구성
  - #100: 차트 `backup`으로 추가하고 dev에서 켬. 매일 04:00 KST에 `pg_dump`와 Redis RDB 스냅샷(`redis-cli --rdb`)을 PVC `studyroom-backup`에 남기고 7개씩 보존한다. Redis는 AOF 파일 대신 RDB로 받는다(AOF 복사는 같은 노드 마운트와 재작성 중지가 필요)
  - NetworkPolicy(#98)의 `studyroom-postgres` · `studyroom-redis`에 백업 파드(`component=backup`) 경로를 더함
  - 백업 · 복원 절차는 로컬 컨테이너로 확인함(2026-12-11). dev 수동 실행 · 복원 연습 후 prod에서 켬 (절차는 [차트 README](../charts/studypals/README.md) "백업")
  - 2026-12-17 dev 수동 실행 18초, 복원 연습으로 백업 뒤 넣은 행 · 키가 사라지고 행 수 · 키 수가 백업 시점과 같은 것 확인 (PostgreSQL 1초 · Redis 5초, 오류 0). 같은 날 prod에서도 켬 (#107). prod 수동 실행 15초, 덤프 27KB · RDB 검사 통과(prod Redis는 키 0개), PVC `Bound`
- [ ] **졸음(`DROWSY`) 감지:** 눈 감김 점수 기반 모델(MediaPipe Face Landmarker 등) 전환 및 1~2초 주기 부하 대응
- [x] **정적 파일 해시 캐시:** 파일 이름에 내용 해시를 붙여 1년 캐시하고 `html`만 재검증
  - #120: `web/Containerfile` 빌드 단계(`web/build/hash_assets.py`)가 `*.js · *.css`를 `이름.<해시 10자>.확장자`로 한 벌 더 복사하고, `index.html`의 CSS 링크 · 진입 스크립트를 해시 이름으로, importmap에 `"/scene.js": "/scene.<해시>.js"` 대응표를 넣는다. JS 안의 import 경로는 그대로라 파일 하나를 고치면 그 파일 이름만 바뀐다. 원본 폴더의 `web/`는 바뀌지 않는다
  - nginx: 해시 이름은 `public, max-age=31536000, immutable`, `html`과 원래 이름은 지금처럼 `no-cache`. 롤링 배포 중 다른 버전의 `index.html`이 가리킨 해시 이름이 없으면 원래 이름 파일로 대신 응답한다(그 응답은 `no-cache`). Route가 고정 세션 쿠키를 줘서 한 브라우저는 보통 같은 파드로 간다
  - 2026-12-17 로컬 확인(실제 nginx 설정 + 헤드리스 Chrome): 첫 방문 JS · CSS 33건 모두 해시 이름 · 원래 이름 요청 0건, importmap 모듈 28개 모두 불러짐. 두 번째 방문 27건 모두 캐시에서(서버 요청 0건). `ui.js`만 바꿔 다시 빌드하면 그 파일 1건만 새로 받음. `/admin/` 요청은 그대로 admin으로 감
  - 남은 확인: dev 배포 뒤 같은 확인, 이후 prod 승격
- [ ] **WebRTC P2P 캠:** WebSocket 기반 실시간 시그널링 (채팅 이관은 2.3)

### 7.1 기술 범위(01~12) 밖 추가 후보 — 지금 권한으로 가능

팀 권한(네임스페이스 `admin`)으로 바로 할 수 있는 항목이다. 괄호 안 지표는 [PRD.md](PRD.md) 3장 M1~M6.

- [ ] **점진적 배포 (Argo Rollouts 카나리, `M3` · `M6`):** `api`를 `Rollout`으로 바꿔 10% → 50% → 100% 순서로 배포한다. 단계마다 `AnalysisTemplate`이 `team1` Prometheus의 5xx 비율을 조회하고, 기준을 넘으면 자동으로 중단 · 롤백한다
  - 먼저 확인: `oc api-resources | grep -iE 'rollout|analysistemplate'`, `oc auth can-i create rolloutmanagers.argoproj.io -n team1-dev`. OpenShift GitOps는 `RolloutManager`로 Argo Rollouts를 지원하지만 이 클러스터에서 쓸 수 있는지는 아직 모른다. 없으면 7.2로 요청한다
  - Route 트래픽 플러그인 없이 레플리카 비율 카나리로 시작한다. `api` HPA의 `scaleTargetRef`는 `Rollout`으로 바꾼다
  - CRD를 못 쓰면 대안: OpenShift Route `alternateBackends` 가중치로 직접 카나리 · 블루그린
  - 시연 효과: "에러 버전 배포 → 알림 → `git revert`로 3분 안에 복구"를 "10% 단계에서 자동 중단"으로 바꿀 수 있다
- [ ] **이미지 취약점 스캔 · SBOM (Trivy, CI 가산점):** `push-main` 파이프라인에서 이미지 빌드 직후 Trivy로 스캔하고, CRITICAL이 있으면 `update-dev-values`(deploy 커밋)를 막는다. SBOM(CycloneDX)은 결과물로 남긴다
  - Trivy 이미지는 k6처럼 `ImageStream`으로 내부 레지스트리에 미러링한다 (#30). 취약점 DB를 받으려면 외부 접속이 필요하다
  - Tekton Chains(이미지 서명 · 출처 증명)가 OpenShift Pipelines에서 켜져 있는지 확인: `oc -n team1 get taskrun -o yaml | grep chains.tekton.dev`. 켜져 있으면 서명까지 같이 내세운다
- [ ] **Policy as Code (conftest/OPA · kube-linter · hadolint):** PR 파이프라인 `chart-test`에서 Helm 렌더 결과를 정책으로 검사한다
  - 규칙 예: 모든 컨테이너에 `resources` · probe · `securityContext` 필수, `latest` 태그 금지, `api` `maxUnavailable: 0` 유지. 기존 `tests/helm` pytest 검사와 겹치는 것은 한쪽으로 정리한다
  - `hadolint`로 `Containerfile` 3종을 검사한다
  - 배포 시점에 강제하는 클러스터 정책 엔진(Kyverno · Gatekeeper)은 7.2. 그 전까지는 CI에서 대신 막는다
- [ ] **SLO · 에러 버짓 · burn-rate 알림 (`M5` · `M6`):** 가용성(5xx)과 하트비트 p95 500ms 이하를 SLO로 정의하고, 다중 윈도우 burn-rate 알림 규칙을 추가한다
  - Sloth CLI로 `PrometheusRule`을 생성해 커밋한다 (컨트롤러 설치 불필요). 생성물의 `apiVersion`은 COO에 맞게 `monitoring.rhobs/v1`로 바꾼다
  - Grafana에 에러 버짓 잔량 패널을 추가한다
  - M6(알림 1분 이내)용 기존 "5xx 1% 초과 30초" 알림은 그대로 둔다
- [ ] **외부 합성 모니터링 (blackbox_exporter, `M3` · `M4`):** `team1`에 blackbox_exporter를 띄워 dev · prod Route 외부 주소(`/api/healthz`)를 5초마다 호출하고, 성공률 · 응답 시간을 Grafana에 그린다
  - "배포 · 부하 중에도 외부에서 끊김이 없었다"는 근거로 6장 After 측정에 쓴다
  - COO `Probe`(`monitoring.rhobs`)를 쓸 수 있는지 확인하고, 안 되면 `ServiceMonitor` + `params`로 붙인다
- [ ] **k6 성능 회귀 게이트 (`M5`):** dev 스모크 테스트 뒤에 짧은 k6(1분 이내, `http_req_duration` `p(95)<500`)를 돌려 실패하면 prod 승격을 막는다
  - k6 이미지는 #30 미러를 쓴다. 공용 노드를 같이 쓰므로([ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md) 7장) 가상 사용자 수를 작게 잡는다
- [ ] **무중단 DB 마이그레이션 (expand/contract, `M3`):** 롤링 중에는 구버전 · 신버전 파드가 같은 스키마를 쓴다. 그래서 컬럼 삭제 · 이름 변경은 "추가 → 코드 전환 → 삭제"처럼 두 번 이상의 배포로 나누는 규칙을 [CONTRIBUTING.md](CONTRIBUTING.md)에 적는다
  - 지금은 앱이 뜰 때 Flyway가 돈다 (`spring.flyway.enabled: true`). Argo CD `PreSync` Hook Job으로 분리할지 검토한다 (마이그레이션이 실패하면 롤링 자체가 시작되지 않는다)
  - CI에서 "직전 버전 이미지 + 새 스키마"로 테스트를 돌려 호환성을 확인하는 방법을 검토한다
- [ ] **알림 기반 자동 복구 (`M6`):** Alertmanager webhook → Tekton `EventListener` → 마지막 deploy 커밋을 되돌리는 revert PR을 자동으로 만든다 (머지는 사람이)
  - `EventListener` 생성 권한은 확인됨 ([ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md) 3장). 카나리 자동 롤백이 안 될 때의 대안
- [ ] **Feature Flag (OpenFeature + flagd, `M2`):** 채팅 폴링/웹소켓 서버 스위치(2.3)처럼 배포와 기능 공개를 분리하는 방식을 일반화한다. flagd를 네임스페이스에 띄우고 플래그는 ConfigMap으로 관리한다
- [ ] **의존성 자동 업데이트 (Renovate 또는 Dependabot):** Gradle · pip · 베이스 이미지 업데이트 PR을 자동으로 만든다
  - `pr-rules.yml`의 브랜치 이름 · PR 제목 규칙(`Feature/#...`)에 걸리므로 봇 브랜치(`renovate/*` · `dependabot/*`) 예외를 추가해야 한다
- [ ] **대시보드 GitOps (Argo CD Application, `team1`):** Grafana 대시보드(`k8s/monitoring/dashboards`)도 머지하면 Argo CD가 적용하게 한다. 지금은 `oc -n team1 apply -k`로 직접 적용해서, 머지 전 내용이 먼저 올라가거나 머지 뒤 적용을 잊으면 클러스터와 저장소가 어긋난다
  - AppProject `team1`(대상 `team1`만, 클러스터 범위 리소스 제외)로 Application을 만든다. dev · prod 앱처럼 Argo CD UI에서 만들고 매니페스트는 `argocd/`에 둔다. 팀 계정으로 만들 수 있는지, 동기화되는지는 아직 확인하지 않았다 (1.1)
  - 대시보드 ConfigMap 하나로 시작한다. Prometheus · Grafana가 dev · prod를 읽는 Role · RoleBinding은 다른 네임스페이스에 있어 `team1` 프로젝트로 배포할 수 없고, Secret(`studypals-grafana-admin` 등)은 손으로 관리한다 ([SECRETS.md](SECRETS.md))
  - 옮길 때 첫 동기화에서 기존 ConfigMap을 Argo CD가 그대로 넘겨받는지 확인하고, `k8s/monitoring/README.md`의 적용 절차를 고친다

### 7.2 클러스터 설치가 필요한 후보 — 강사님께 요청

팀 권한으로는 클러스터 범위 리소스(CRD · ClusterRole · Operator)를 만들 수 없다 ([ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md) 3 · 4장). Sealed Secrets(#32)처럼 강사님께 설치를 요청한 뒤 진행한다.

- [ ] **Argo Rollouts (7.1 확인 결과 못 쓸 때):** 요청: OpenShift GitOps `RolloutManager`(네임스페이스 범위)를 `team1-dev` · `team1-prod`에서 쓸 수 있게 해 달라고 하거나 Argo Rollouts 설치
- [ ] **이벤트 기반 오토스케일링 (KEDA / Custom Metrics Autoscaler):** CPU 대신 하트비트 RPS · `vision` 요청 수 같은 앱 지표로 `api` · `vision`을 확장한다. 시험 기간 피크에 CPU보다 먼저 반응한다
  - 요청: Custom Metrics Autoscaler Operator 설치. `ScaledObject`가 `team1` Prometheus를 조회하도록 `TriggerAuthentication`으로 연결한다
- [ ] **VPA (Vertical Pod Autoscaler):** 실측 사용량으로 `requests`/`limits` 추천값을 받아 차트 값을 조정한다
  - 요청: VPA Operator 설치. HPA(CPU)와 같은 리소스를 자동으로 바꾸면 충돌하므로 `updateMode: "Off"`(추천만)로 쓴다
- [ ] **클러스터 정책 엔진 (Kyverno 또는 Gatekeeper):** 7.1 Policy as Code 규칙을 배포 시점(admission)에도 강제한다. Tekton Chains · cosign과 묶으면 서명 안 된 이미지 거부까지 할 수 있다
- [ ] **Service Mesh (OpenShift Service Mesh / Istio):** 서비스 간 mTLS, 트래픽 가중치 카나리, 재시도 · 타임아웃 · 서킷 브레이커를 설정으로 처리한다
  - 사이드카 때문에 파드마다 메모리가 늘어나므로 공용 노드 부하 상한과 같이 검토한다
- [ ] **PR별 프리뷰 환경 (Argo CD ApplicationSet PR generator):** PR마다 임시 네임스페이스에 차트를 띄우고, PR이 닫히면 지운다
  - 요청: `openshift-gitops`에 ApplicationSet 생성 권한, 임시 네임스페이스의 `managed-by` 라벨 · AppProject 허용 (지금은 팀 계정으로 못 한다)
- [ ] **Argo CD Notifications:** 동기화 성공 · 실패 · Degraded를 메일이나 Discord로 받는다
  - 요청: `openshift-gitops`의 notifications 설정(템플릿 · 트리거 · 서비스 시크릿) 추가
- [ ] **카오스 엔지니어링 (Chaos Mesh 또는 Litmus):** 파드 삭제(5장 `[방 죽이기]`) 말고도 네트워크 지연 · 패킷 손실 · Redis/PostgreSQL 장애를 주입해 공부시간 끊김(`M4`)을 검증한다
  - 요청: 오퍼레이터 설치와 팀 네임스페이스 한정 권한. 설치가 안 되면 Toxiproxy 사이드카로 Redis · PostgreSQL 지연만 주입하는 방법도 있다
