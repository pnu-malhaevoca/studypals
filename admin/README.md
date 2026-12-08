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
