# admin (관리자 대시보드)

시연 · 운영용 관리자 화면 (`S2-8`, `S3-6`). FastAPI 서버가 화면(`static/`)과 API를 함께 제공한다. 경로는 모두 `/admin` 아래이고, web(nginx)이 `/admin/`을 그대로 넘긴다.

## 엔드포인트

| 경로 | 인증 | 설명 |
| --- | --- | --- |
| `GET /admin/` | 없음 | 화면. 데이터는 아래 API가 로그인을 확인한 뒤 준다 |
| `GET /admin/healthz` | 없음 | 프로브 (접근 로그 제외) |
| `POST /admin/api/login` | 없음 | `{"username", "password"}` → `admin_sid` 쿠키 |
| `POST /admin/api/logout` | 없음 | 쿠키 삭제 |
| `GET /admin/api/session` | 관리자 | 아이디 · 환경 · 버튼 활성화 여부 |
| `GET /admin/api/status` | 관리자 | 버전 · 배포 · 파드 · HPA · 앱 지표 (화면이 5초마다 부른다) |
| `GET /admin/api/loadtests` | 관리자 | 부하 Job 목록 (최근 순) |
| `POST /admin/api/loadtests/{surge\|vision\|chat}` | 관리자 + 버튼 플래그 | `{"count", "rampSeconds", "holdSeconds"}`로 k6 Job 시작. 채팅 폭증은 `chatIntervalSeconds`(2~60, 기본 10)도 받고, 다른 부하에 보내면 400 |
| `GET /admin/api/loadtests/{name}/result` | 관리자 | k6 결과 요약 (Job 파드 로그 끝 80줄) |
| `DELETE /admin/api/loadtests/{name}` | 관리자 | 부하 멈추기 (플래그가 꺼져 있어도 가능) |
| `POST /admin/api/actions/restart` | 관리자 + 버튼 플래그 | `{"targets": ["api", "web"]}` 롤링 재시작 (비우면 api · web) |
| `POST /admin/api/actions/kill-pod` | 관리자 + 버튼 플래그 | 준비된 api 파드 1개 무작위 삭제 |
| `GET /admin/api/pipeline` | 관리자 | main 파이프라인 최근 3회 상태 (가장 최근 실행은 단계별) |
| `GET /admin/api/events` | 관리자 | 이벤트 기록 (최근 순, 최대 200개) |
| `GET /admin/api/random` | 관리자 | [무작위] 실행 상태 |
| `POST /admin/api/random` | 관리자 + 버튼 플래그 | `{"durationSeconds", "minIntervalSeconds", "maxIntervalSeconds", "actions"}`로 [무작위] 시작 |
| `DELETE /admin/api/random` | 관리자 | [무작위] 멈추기 (플래그가 꺼져 있어도 가능) |
| `GET /admin/api/chat-transport` | 관리자 | 채팅 전송 방식 (`websocket` / `polling`) |
| `PUT /admin/api/chat-transport` | 관리자 + 버튼 플래그 | `{"transport"}`로 채팅 전송 방식 변경 |

## 부하 버튼 (#57)

| 버튼 | 스크립트 | 하는 일 | 기본값 | 상한 |
| --- | --- | --- | --- | --- |
| 접속 폭증 | `students.js` | 가상 학생 가입 → 8명씩 방 입장 → 3초마다 하트비트 (웹과 같은 본문) | 100명, 60초 늘리고 240초 유지 | 700명, 늘리기 300초, 유지 900초 (B2 약 325명의 2배인 M5를 잴 수 있게) |
| 비전 폭증 | `vision.js` | 학생마다 로그인 쿠키로 320×240 JPEG를 1초마다 `/vision/detect` | 20명, 30초 늘리고 180초 유지 | 60명, 늘리기 300초, 유지 600초 |
| 채팅 폭증 | `chat.js` | 가상 학생 가입 → 방 입장 → 3초 하트비트 + 채팅 주고받기. 하트비트 응답의 `chatTransport`를 따라 폴링 · 웹소켓으로 동작하고 전달 지연을 잰다 | 40명, 30초 늘리고 180초 유지, 채팅 평균 10초 간격 | 300명, 늘리기 300초, 유지 600초, 채팅 간격 2~60초 |

- **채팅 폭증:** 폴링과 웹소켓을 같은 부하로 비교하려고 만들었다. 어느 방식으로 도는지는 이 버튼이 아니라 아래 [채팅 전송 방식 스위치](#무작위--이벤트-기록--채팅-전송-방식-스위치-59)가 정하고, 부하 중에 바꿔도 가상 학생이 따라간다. 이벤트 기록에는 인원과 채팅 간격이 남는다.
  - 인원 상한이 접속 폭증보다 낮은 이유: 웹소켓은 연결을 오래 잡는다. 로컬에서 300명(웹소켓)이 k6 메모리 약 200MiB · CPU 약 12%여서 Job 한도는 `1` CPU · `512Mi`로 뒀다.
  - 채팅 간격이 2초 아래로 안 내려가는 이유: 서버가 방 + 회원 기준 10초에 5건까지만 받아서, 더 빠르면 부하가 아니라 거절(`chat_rate_limited`)만 늘어난다.
  - 결과 요약의 `chat_delivery_websocket_ms` · `chat_delivery_polling_ms`가 방식별 전달 지연(p95는 두 지표의 `p(95)`), `chat_errors`가 전송 실패다. 지표 이름은 `chat.js` 맨 위 주석에 있다.
- 스크립트는 `charts/studypals/files/k6/`에 있고 ConfigMap `studyroom-k6-scripts`로 Job에 마운트된다. 이미지는 `team1/k6:2.4.0`(미러링).
- 대상은 공용 Router를 거치지 않는 `studyroom-web:8080` Service. nginx 경유라 `/vision/` 속도 제한(쿠키당 초당 2회)도 실제와 같다.
- 부하는 한 번에 하나만 돈다 (서버가 409로 막는다). Job에 `activeDeadlineSeconds`(늘리기 + 유지 + 180초)를 걸어 관리자 대시보드가 죽어도 끝난다. 끝난 Job은 30분 뒤 지워진다.
- 가상 학생 계정 · 방은 실행마다 새로 만든다 (`lt<실행 id>v<번호>`, 방 `부하 <실행 id> <번호>`). 비밀번호도 실행마다 무작위. 부하가 끝나도 방은 지우지 않는다. api의 비활성 방 정리(`RoomCleanupScheduler`, 1시간마다)가 3일 넘게 빈 방만 지우므로 그동안은 방 목록에 남는다. 부하는 dev에서만 돌고 측정값에도 영향이 없어 k6에서 따로 지우지 않기로 했다. 시연 화면에 남은 방은 Showcase 직전에 한 번 정리한다.
- 결과 요약의 `heartbeat_gap_over_15s`가 M4(공부시간 15초 끊김) 횟수, `http_req_failed`가 에러율, `heartbeat_gap_ms`가 하트비트 간격이다. 하트비트 p95는 대시보드 지표 칸(Prometheus)에서 본다.
- k6 스크립트만 직접 돌릴 때: `k6 run -e TARGET=http://localhost:8080 -e STUDENTS=5 -e HOLD_SECONDS=30 charts/studypals/files/k6/students.js`
- 채팅 부하 스크립트 `chat.js` (버튼은 #118에서 추가): `k6 run -e TARGET=http://localhost:8080 -e STUDENTS=8 -e HOLD_SECONDS=30 -e CHAT_INTERVAL_SECONDS=4 charts/studypals/files/k6/chat.js`
  - 폴링 · 웹소켓은 서버 스위치(`config:chat:transport`)를 따른다. 가상 학생이 하트비트 응답의 `chatTransport`를 보고 웹소켓을 맺거나 닫으므로 부하 중에 바꿔도 된다. 지표 이름은 스크립트 맨 위 주석에 있다
  - 채팅은 방 + 회원 기준 10초에 5건까지라 간격을 2초보다 짧게 하면 거절(`chat_rate_limited`)만 늘어난다. 거절(429)은 `http_req_failed`에 넣지 않는다

## 배포 · 방 죽이기 버튼, 파이프라인 표시 (#58)

| 버튼 | 하는 일 | 막는 경우 |
| --- | --- | --- |
| 배포 (롤링 재시작) | 고른 서비스(api · web · vision, 기본 api · web) Deployment의 파드 템플릿에 `kubectl.kubernetes.io/restartedAt`을 patch. `oc rollout restart`와 같다 | 고른 서비스 중 하나라도 이미 배포 중이면 409 (아무것도 바꾸지 않음) |
| 방 죽이기 | 준비된(`Ready`) api 파드 중 1개를 무작위로 기본 유예 시간으로 삭제 (B4와 같은 조건) | 준비된 api 파드가 2개 미만이면 409 |

- **새 버전 배포는 버튼이 아니라 main 머지**로 한다 (Tekton → `deploy` 커밋 → Argo CD). 같은 커밋으로 파이프라인을 다시 돌려도 이미지 태그가 같아 롤링 업데이트가 일어나지 않으므로, 버튼은 "부하 중 롤링 업데이트가 끊김 없이 지나가는지"를 바로 보여 주는 재시작 모드만 둔다.
- Argo CD는 last-applied 기준으로 비교해서, 차트에 없는 `restartedAt` 주석을 차이로 보지 않는다 (되돌리지 않음).
- `api` PodDisruptionBudget(`minAvailable: 1`)은 축출(eviction)에만 적용되고 직접 삭제에는 적용되지 않는다. 그래서 마지막 파드를 지우지 않도록 서버가 준비된 파드 수를 확인한다.
- **파이프라인 표시(읽기 전용):** `team1`의 PipelineRun(`tekton.dev/pipeline=studypals-main`) 최근 3회의 커밋 · 제목 · 시작 시각 · 걸린 시간 · 상태, 가장 최근 실행의 단계별 상태(✓ 성공, … 진행 중, ✗ 실패). 시연 3단계(머지 → 파이프라인 → 롤링 업데이트)를 화면 하나에서 본다.
  - Tekton은 dev 네임스페이스 밖이라 차트로 권한을 줄 수 없다. `team1` 관리자가 한 번 적용한다: `oc apply -n team1 -f k8s/admin-pipeline-viewer.yaml` (PipelineRun · TaskRun 조회만). 없으면 화면에 이유만 표시한다.

## [무작위] · 이벤트 기록 · 채팅 전송 방식 스위치 (#59)

- **[무작위]:** 정해진 시간(30~900초) 동안 고른 버튼([배포] · [방 죽이기])을 무작위 순서로, 최소~최대 간격(20~300초) 사이 무작위 간격으로 누른다. 한 번에 하나만 돌고 언제든 멈출 수 있다. 부하([접속 폭증])는 따로 켠다.
  - 각 동작은 버튼과 같은 검사를 거친다. 이미 배포 중이거나 준비된 api 파드가 2개 미만이면 그 차례는 건너뛰고(이벤트에 "건너뜀") 계속한다.
  - admin 파드 안의 작업이라 admin 파드가 다시 뜨면 멈춘다(다시 시작하지 않는다).
- **이벤트 기록:** 버튼(부하 시작 · 멈춤, 배포, 방 죽이기, [무작위] 시작 · 동작 · 끝, 채팅 전송 방식)마다 시각 · 누른 사람 · 내용 · 성공 여부와 그때의 5xx 에러율 · 하트비트 p95를 남긴다. 거절된 요청도 "실패"로 남긴다.
  - DB 없이 admin 파드 메모리에 최근 200개만 둔다. 파드가 다시 뜨면 비워진다. 측정 기록은 k6 결과와 Prometheus에 남는다.
- **채팅 전송 방식 스위치:** Redis `config:chat:transport`를 `websocket` / `polling`으로 바꾼다. 학생 화면은 다음 하트비트(3초)에 따라 바꾼다.
  - admin은 Redis 비밀번호를 모르게 해 두었으므로 api의 내부 API(`/api/internal/chat-transport`)를 클러스터 안에서 `studyroom-api:8080`으로 부르고, 두 서비스만 아는 토큰을 `X-Internal-Token` 헤더로 보낸다.
  - 토큰은 앱 Secret의 `INTERNAL_API_TOKEN` 한 키다. api는 Secret 전체를 `envFrom`으로 받고, admin은 이 키 하나만 받는다(`optional`). 키가 없으면 api 내부 API는 404로 꺼지고, 화면은 이유만 보여 준다.
  - 외부 Route에서는 nginx가 `/api/internal/`을 404로 막는다.

## 상태 · 지표 출처 (#56)

| 화면 항목 | 출처 |
| --- | --- |
| 현재 버전 | `studyroom-api:8080/api/version` (외부 Route에서는 막혀 있어 클러스터 안에서 호출) |
| 마지막 배포 · 배포 상태 · 파드 수 · 이미지 태그 | Kubernetes API Deployment (`kubectl rollout status`와 같은 완료 조건) |
| HPA 현재 · 범위 · CPU | Kubernetes API HPA (`autoscaling/v2`) |
| 동시 접속자 · RPS · 하트비트 p95 · 5xx 에러율 · 웹소켓 연결 · 비정상 끊김 | `team1` Prometheus, Grafana 대시보드와 같은 PromQL (`prometheus.py`) |

- 앱 지표는 admin 파드의 네임스페이스(`namespace` 라벨)로 거른다. dev admin은 dev 지표만 본다.
- 출처 하나가 실패해도 나머지는 보여 주고, 실패한 출처는 화면 위쪽에 짧게 표시한다 (응답 본문은 노출하지 않음).
- 여러 탭이 동시에 열려 있어도 2초 동안은 같은 결과를 돌려준다.
- p95 500ms 초과(M5), 에러율 1% 이상(M3)이면 빨갛게 표시한다.
- 로컬 실행에서는 Kubernetes API를 쓰지 않는다 (파드 · HPA 칸이 비고 안내 문구가 뜬다).

## 인증

- 일반 사용자 로그인(`sid` 쿠키 · `JWT_SECRET`)과 분리했다. 계정 하나(`ADMIN_USERNAME` · `ADMIN_PASSWORD`)와 별도 세션 키(`ADMIN_SESSION_SECRET`)로 HS256 토큰을 만들고, audience `studypals-admin`이 없는 토큰은 받지 않는다.
- 쿠키는 `HttpOnly` · `SameSite=Strict` · `Path=/admin` · `Secure`(로컬만 끔). 상태를 바꾸는 API는 `Content-Type: application/json`만 받아 다른 사이트의 form 전송을 막는다.
- 로그인 실패마다 1초 늦게 응답한다. 비밀번호 · 요청 본문은 로그에 남기지 않는다.
- 화면은 `X-Frame-Options: DENY`와 CSP(`'self'`만)로 다른 사이트에 끼워 넣거나 외부 스크립트를 실행할 수 없다.

## 부하 · 장애 버튼 플래그

`ADMIN_ACTIONS_ENABLED`(기본 `false`)가 꺼져 있으면 버튼 API가 403으로 거절한다. 버튼 API는 `app.state.require_actions_enabled` 의존성을 붙인다.

## 환경변수

| 이름 | 기본값 | 설명 |
| --- | --- | --- |
| `ADMIN_USERNAME` · `ADMIN_PASSWORD` | (필수) | 관리자 계정. Secret으로 주입 |
| `ADMIN_SESSION_SECRET` | (필수) | 세션 토큰 서명 키, 32바이트 이상. Secret으로 주입 |
| `ADMIN_SESSION_TTL_SECONDS` | `28800` (8시간) | 세션 유지 시간 |
| `ADMIN_COOKIE_SECURE` | `true` | 로컬 http에서만 `false` |
| `ADMIN_ACTIONS_ENABLED` | `false` | 부하 · 장애 버튼 활성화 |
| `APP_ENV` | `local` | 화면 상단 환경 표시 (`dev` · `prod`) |
| `PROMETHEUS_URL` | `http://studypals-prometheus.team1.svc:9090` | 앱 지표. 비우면 지표를 조회하지 않는다 |
| `API_VERSION_URL` | `http://studyroom-api:8080/api/version` | 현재 버전 |
| `METRICS_NAMESPACE` | 파드의 네임스페이스 | 지표 · Kubernetes 조회 대상 네임스페이스 |
| `ADMIN_REQUEST_TIMEOUT_SECONDS` | `3` | 출처별 요청 제한 시간 |
| `K6_IMAGE` | `.../team1/k6:2.4.0` | 부하 Job 이미지 |
| `K6_SCRIPTS_CONFIGMAP` | `studyroom-k6-scripts` | k6 스크립트 ConfigMap |
| `LOADTEST_TARGET` | `http://studyroom-web:8080` | 부하 대상 |
| `PIPELINE_NAMESPACE` | `team1` | 파이프라인 표시: PipelineRun이 있는 네임스페이스 |
| `PIPELINE_NAME` | `studypals-main` | 파이프라인 표시: 대상 Pipeline 이름 (`tekton.dev/pipeline` 라벨) |
| `INTERNAL_API_TOKEN` | (없음) | 채팅 전송 방식 스위치: api 내부 API 토큰. 앱 Secret에서 이 키만 주입 |
| `CHAT_TRANSPORT_URL` | `http://studyroom-api:8080/api/internal/chat-transport` | 채팅 전송 방식 스위치 대상 |

## 배포

Helm 차트(`charts/studypals`)의 `admin`으로 배포한다. Secret · 권한 · 켜고 끄기는 [차트 README "관리자 대시보드"](../charts/studypals/README.md#관리자-대시보드-admin-55) 참고.

- 외부 주소: 앱 Route의 `/admin/` (web nginx가 `studyroom-admin:8000`으로 경로 그대로 넘긴다)
- 이미지: `team1/studypals-admin:<SHA>`, main 머지 파이프라인이 빌드

## 로컬 실행 · 테스트

```bash
cd admin
python -m venv .venv && . .venv/bin/activate   # Windows: .venv\Scripts\activate
pip install -r requirements-dev.txt
python -m pytest

ADMIN_USERNAME=admin ADMIN_PASSWORD=local-pw \
ADMIN_SESSION_SECRET=local-only-session-secret-0123456789abc \
ADMIN_COOKIE_SECURE=false \
uvicorn app:build_app --factory --port 8000 --log-config log_config.json --no-access-log
# http://localhost:8000/admin/
```

클러스터 Prometheus로 지표를 보려면 `oc -n team1 port-forward svc/studypals-prometheus 19090:9090`을 띄우고 `PROMETHEUS_URL=http://localhost:19090 METRICS_NAMESPACE=team1-dev`를 더한다.

이미지는 `ubi9/python-312`, `USER 1001`이고 임의 UID(`restricted-v2`)로 동작한다. 로그는 vision과 같은 JSON 한 줄 형식(`request_log.py`)이다.
