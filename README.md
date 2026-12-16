# StudyPals - 3D 온라인 스터디윗미

여러 사용자가 동물 캐릭터로 3D 도서관에 앉아 함께 공부하는 웹 서비스입니다. 웹캠으로 자리에 있는지 확인해 실제 공부시간을 기록하고, 같은 방에 있는 사용자들과 상태 및 채팅을 공유합니다.

![공부방 화면](images/room.png)

- **트랙:** B (중간 과제 「나만의 컨테이너 만들기」 고도화)
- **배포 환경:** Red Hat OpenShift (ROSA)
- **구성:** `web` (nginx) · `api` (Spring Boot, HPA 2~8) · `vision` (FastAPI + YuNet, HPA 1~4) · `postgres` (PostgreSQL 16) · `redis` (Redis 7)

---

## 1. 중간 과제 대비 변경 사항

자세한 전환 설계와 기준은 [docs/STACK_MIGRATION_PLAN.md](docs/STACK_MIGRATION_PLAN.md)에 정리되어 있습니다.

| 영역 | 중간 과제 | 현재 (`studypals/`) |
|---|---|---|
| API 서버 | Python 표준 라이브러리 단일 Pod (`replicas: 1`) | **Spring Boot 3.5 (Java 21)**, 다중 레플리카 (CPU 기반 HPA 2~8, `maxUnavailable: 0`, graceful shutdown) |
| 저장소 | Redis 단일 저장소 | **PostgreSQL 16** (계정·플래너·방·확정 공부 기록, Flyway) + **Redis 7** (접속 상태·채팅·분산 락·캐시·실시간 공부시간) |
| 자리 감지 | 브라우저 MediaPipe (클라이언트 추론) | **서버 `vision` 서비스** (FastAPI + OpenCV YuNet ONNX, CPU 기반 HPA 1~4) |
| 방 안 소통 | 상태 공유만 지원 | **방 안 채팅** 추가 (Redis Stream). 3초 하트비트 폴링 또는 웹소켓(Redis Pub/Sub)으로 전달하고, 서버 스위치로 전환 (기본 폴링) |
| 이미지 · 배포 | 공개 이미지 + ConfigMap 코드 마운트 (`gen_configmaps.py`) | 서비스별 **Containerfile** 빌드 (`BuildConfig` · `ImageStream`) |

### 주요 기능

| 기능 | 내용 |
|---|---|
| 가입 · 로그인 | 아이디·비밀번호 가입(bcrypt), HttpOnly 쿠키 기반 JWT 인증(30일) |
| 공부방 | 공개방 / 비공개방(6자리 코드 입장), 정원 4·6·8명. 3D 도서관 빈 자리를 클릭해 착석. 만든 사람이 방장(👑)이 되어 목록에서 방 이름과 정원을 수정하거나 방을 삭제할 수 있음 |
| 함께 공부 & 채팅 | 3초마다 하트비트로 방 인원의 자리·상태(공부 중 · 자리 비움 · 휴식 · 대기)를 주고받고, 채팅은 하트비트에 얹어 받거나 웹소켓으로 실시간 전달 ([채팅 전달 방식 전환](#채팅-전달-방식-전환)) |
| 자리 감지 | 켜면 1초 뒤 첫 감지, 이후 1분마다(미감지 시 10초 뒤 재확인) `/vision/detect`로 판정. 연속 2회 미감지 시 자리 비움 전환 및 타이머 정지 |
| 공부시간 | Redis 해시에 실시간 누적 후 1분마다 PostgreSQL(`study_*`)에 반영. 하루 총합·과목별·10분 칸별 조회 |
| 플래너 | 과목, 할 일, 데일리 플래너, 시간표, D-DAY, 최근 7일 기록 |
| 캐릭터 · 3D 환경 | 5종 동물 캐릭터 커스터마이징, 실제 시각에 따른 창밖 낮/밤 조명, Web Audio lo-fi 합성 |

> **개인정보 및 카메라 프레임 처리 안내**
> 자리 감지를 켜면 브라우저가 320×240 저해상도 JPEG 한 장을 주기적으로 `/vision/detect`에 전송합니다. `vision` 서비스는 메모리에서 얼굴 감지(`detected`, `score`)만 수행한 뒤 프레임을 즉시 폐기하며, 디스크 저장이나 요청 본문 로깅을 하지 않습니다. 서버 판정 오류·타임아웃 시에는 직전 상태를 유지합니다.

| 로그인 | 공부방 목록 | 플래너 | 캐릭터 |
|---|---|---|---|
| ![로그인](images/login.png) | ![공부방 목록](images/rooms.png) | ![플래너](images/planner.png) | ![캐릭터](images/character.png) |

---

## 2. 아키텍처

```mermaid
flowchart LR
    U["브라우저<br/>(Three.js 3D · 카메라 캡처)"]
    subgraph OpenShift["OpenShift / ROSA (namespace)"]
        R["Route: studyroom<br/>edge TLS, http→https"]
        SW["Service: studyroom-web :8080"]
        W["Deployment: studyroom-web<br/>nginx - 정적 파일 + 프록시"]
        SA["Service: studyroom-api :8080"]
        A["Deployment: studyroom-api (HPA 2~8)<br/>Spring Boot (:8081 Actuator)"]
        SV["Service: studyroom-vision :8000"]
        V["Deployment: studyroom-vision (HPA 1~4)<br/>FastAPI + YuNet"]
        SP["Service: studyroom-postgres :5432"]
        P["Deployment: studyroom-postgres<br/>PostgreSQL 16 (PVC 1Gi)"]
        SR["Service: studyroom-redis :6379"]
        D["Deployment: studyroom-redis<br/>Redis 7 AOF (PVC 1Gi)"]
    end
    U -->|HTTPS| R --> SW --> W
    W -->|"/api/*"| SA --> A
    W -->|"/vision/*"| SV --> V
    A --> SP --> P
    A --> SR --> D
```

### 요청 및 데이터 흐름

1. **외부 진입:** Route(`edge` TLS)가 HTTPS를 종료해 `studyroom-web`(nginx)으로 전달합니다.
2. **정적 파일 · 프록시:** `web`은 3D 화면·정적 파일을 제공하고, `/api/*`는 `studyroom-api`로, `/vision/*`은 쿠키 기준 속도 제한(`limit_req`)과 64KB 본문 제한을 거쳐 `studyroom-vision`으로 프록시합니다.
3. **하트비트 최적화:** 3초마다 오는 하트비트 경로는 PostgreSQL을 조회하지 않고 Redis(접속 상태, 분산 락, 채팅 Stream, 프로필·플래너 캐시, 실시간 공부시간)만 사용합니다. 웹소켓 채팅은 하트비트와 별개의 연결이라 공부시간 기록에 영향을 주지 않습니다.
4. **지속성:** PostgreSQL과 Redis는 각각 1Gi RWO PVC를 사용하며, `StudyRecordFlushScheduler`가 1분마다 Redis의 공부시간을 PostgreSQL에 반영합니다.

---

## 3. 디렉토리 구조

```
studypals/
├── api/            Spring Boot 3.5 (Java 21, Gradle, Flyway, Actuator/Prometheus)
├── vision/         FastAPI + OpenCV YuNet ONNX 얼굴 감지 서비스 + pytest
├── web/            nginx 설정(api-proxy.conf, limit-zone.conf, upstream.conf) 및 프론트엔드 정적 파일
├── charts/studypals/ Helm 차트 및 dev/prod values
├── k8s/            기존 OpenShift 매니페스트 · BuildConfig · Secret 예제
│   └── monitoring/ Prometheus · Alertmanager · Grafana (team1, oc apply)
├── tests/helm/     Helm 렌더링 검증 테스트
├── .tekton/        Tekton 파이프라인: PR 검사 · main 머지 후 이미지 빌드와 dev 배포 커밋 (Pipelines as Code)
├── argocd/         Argo CD Application 정의 (dev · prod)
├── docs/           설계 문서 (STACK_MIGRATION_PLAN.md)
├── images/         README 스크린샷
└── compose.yaml    로컬 개발용 PostgreSQL 16 · Redis 7
```

### `k8s/` 매니페스트 구성

| 파일 | Kind | 이름 | 역할 |
|---|---|---|---|
| `buildconfig.yaml` | BuildConfig, ImageStream | `studypals-{api,vision,web}` | 클러스터 내 Docker 전략 바이너리 빌드 |
| `k6-imagestream.yaml` | ImageStream | `k6` | 부하 테스트용 k6 이미지를 Docker Hub에서 한 번 가져와 내부 레지스트리로 제공 (`team1`에만 적용) |
| `route.yaml` | Route | `studyroom` | 외부 HTTPS 진입 (`edge` TLS, `Redirect`) |
| `web-deployment.yaml`, `web-service.yaml` | Deployment, Service | `studyroom-web` | nginx 정적 파일 및 `/api`, `/vision` 프록시 |
| `api-deployment.yaml`, `api-service.yaml` | Deployment, Service | `studyroom-api` | Spring Boot API (`replicas: 2`, `maxUnavailable: 0`, `preStop`, `:8081` 프로브) |
| `vision-deployment.yaml`, `vision-service.yaml`, `vision-hpa.yaml` | Deployment, Service, HPA | `studyroom-vision` | YuNet 얼굴 감지, CPU 70% 기준 1~4 파드 오토스케일링 |
| `postgres-deployment.yaml`, `postgres-service.yaml`, `postgres-pvc.yaml` | Deployment, Service, PVC | `studyroom-postgres` | PostgreSQL 16 (`Recreate`, 1Gi PVC) |
| `redis-deployment.yaml`, `redis-service.yaml`, `redis-pvc.yaml` | Deployment, Service, PVC | `studyroom-redis` | Redis 7 AOF (`Recreate`, 1Gi PVC) |
| `app-configmap.yaml`, `secret.yaml` | ConfigMap, Secret | `studyroom-config`, `studyroom-secret` | DB/Redis 접속 정보, `JWT_SECRET`, 비밀번호 분리 |
| `monitoring/` | MonitoringStack, ServiceMonitor, PrometheusRule, Grafana 등 | `studypals`, `studypals-grafana` | `team1`의 Prometheus · Grafana · 5xx 메일 알림. dev · prod를 수집한다. 설치 · 사용법은 [k8s/monitoring/README.md](k8s/monitoring/README.md) |

---

## 4. 로컬 실행 방법

### 1) DB · Redis 실행

```bash
cd studypals
docker compose up -d
```

### 2) API 서버 실행 (`:8080`, Actuator `:8081`)

`JWT_SECRET`은 32바이트 이상 키를 표준 Base64로 인코딩한 값이어야 합니다. api는 시작할 때 이 값을 Base64로 디코딩하므로 일반 문자열을 넣으면 뜨지 않습니다. 아래 값은 CI · 테스트와 같은 로컬 전용 값이고, api와 vision은 같은 값을 써야 합니다.

```bash
cd studypals/api
JWT_SECRET=c3R1ZHlwYWxzLWRldi1vbmx5LWp3dC1zZWNyZXQta2V5LTI1Ni1iaXRzLWxvbmc= ./gradlew bootRun
```

테스트 실행(Testcontainers 사용):

```bash
cd studypals/api
./gradlew test
```

### 3) Vision 서비스 실행 (`:8000`)

```bash
cd studypals/vision
pip install -r requirements.txt
JWT_SECRET=c3R1ZHlwYWxzLWRldi1vbmx5LWp3dC1zZWNyZXQta2V5LTI1Ni1iaXRzLWxvbmc= uvicorn app:app --host 0.0.0.0 --port 8000
```

테스트 실행:

```bash
cd studypals/vision
pip install -r requirements-dev.txt
JWT_SECRET=c3R1ZHlwYWxzLWRldi1vbmx5LWp3dC1zZWNyZXQta2V5LTI1Ni1iaXRzLWxvbmc= python -m pytest
```

컨테이너와 같은 JSON 한 줄 로그로 보려면 `--log-config log_config.json --no-access-log`를 붙입니다. `api`는 로컬에서도 항상 JSON 로그를 출력합니다.

### 채팅 전달 방식 전환

채팅은 두 방식으로 받을 수 있고, Redis 키 하나로 전환합니다. 키가 없으면 하트비트 폴링입니다 (머지만으로는 동작이 바뀌지 않음).

```bash
redis-cli SET config:chat:transport websocket   # 웹소켓으로 받기 (연결 주소: /api/ws/chat?roomId=)
redis-cli DEL config:chat:transport             # 하트비트 폴링으로 되돌리기
```

- 클라이언트는 하트비트 응답의 `chatTransport`를 보고 3초 안에 따라갑니다. 웹소켓이 끊기면 하트비트가 채팅을 다시 실어 보내고(폴링 폴백), 재연결하면 놓친 채팅을 이어받습니다. 웹소켓 연결은 방에 입장한(하트비트를 보낸) 사람만 할 수 있습니다.
- `api` 파드가 여러 개여도 같은 방 사람에게 전달되도록 Redis Pub/Sub(`chat:room:{roomId}`)을 씁니다.
- 방장이 방을 지우면 같은 채널로 "방 닫힘" 이벤트를 보내 모든 파드가 그 방의 연결을 바로 `4404 room_deleted`로 닫습니다. 클라이언트는 이 코드를 받으면 다시 붙지 않고, 남은 사람은 다음 하트비트의 404로 목록으로 돌아갑니다.
- 연결 · 메시지 · 네트워크 지표는 `/actuator/prometheus`의 `studypals_room_chat_*`(채팅), `studypals_room_chat_ws_*`(연결)로 나옵니다. 지표 이름과 태그는 [docs/TODO.md](docs/TODO.md) 2.3에 있습니다.

---

## 5. OpenShift (ROSA) 빌드 및 배포

### CI/CD 흐름

평소 배포는 사람이 클러스터에 명령을 치지 않고 Git으로 합니다. 자세한 규칙은 [CONTRIBUTING.md](docs/CONTRIBUTING.md) 4장에 있습니다.

1. PR을 열면 Tekton PR 파이프라인이 바뀐 서비스의 테스트와 Containerfile 빌드를 확인합니다 ([.tekton/README.md](.tekton/README.md)).
2. `api/` · `vision/` · `web/`이 바뀐 PR이 `main`에 머지되면 main 머지 파이프라인이 세 이미지를 커밋 SHA 태그로 빌드하고, `values-dev.yaml` 태그를 바꾸는 `deploy` 커밋을 올립니다.
3. Argo CD가 그 커밋을 보고 `team1-dev`에 반영합니다 ([argocd/README.md](argocd/README.md)).
4. prod는 `Release/prod-<SHA>` PR을 머지해 승격하고, 롤백은 `deploy` 커밋을 `git revert`한 PR로 합니다.

### Helm 배포 (dev/prod)

애플리케이션 배포는 `charts/studypals/`에 패키징했습니다. `team1`에서 이미지를 빌드하고
`team1-dev` · `team1-prod`에 환경별 values로 배포합니다. Secret 목록과 관리 방법(Sealed Secrets)은 [docs/SECRETS.md](docs/SECRETS.md)에 있습니다.
로컬 테스트, 이미지 pull 권한, 서버 dry-run, 설치 및 동작 확인은
[Helm 배포 및 검증 가이드](charts/studypals/README.md)에 정리했습니다.

```bash
helm lint charts/studypals --strict -f charts/studypals/values-dev.yaml
helm template studypals-dev charts/studypals \
  -n team1-dev -f charts/studypals/values-dev.yaml
```

### 기존 매니페스트 배포 방식

아래는 기존 `k8s/` 직접 배포 절차입니다. Helm을 설치한 네임스페이스에는 이 방식으로 중복 적용하지 않습니다. 파이프라인이 멈췄을 때 이미지만 손으로 빌드하려면 1번의 `oc start-build`만 씁니다.

`k8s/secret.yaml.example`을 `k8s/secret.yaml`로 복사하고 비밀번호·`JWT_SECRET` 값을 운영 환경에 맞게 채운 뒤 실행합니다. (`k8s/secret.yaml`은 git에 올리지 않습니다.)

```bash
cp k8s/secret.yaml.example k8s/secret.yaml
```

```bash
cd studypals

# 1. BuildConfig / ImageStream 생성 및 클러스터 내 이미지 빌드
oc apply -f k8s/buildconfig.yaml
oc start-build studypals-api --from-dir=api --follow
oc start-build studypals-vision --from-dir=vision --follow
oc start-build studypals-web --from-dir=web --follow

# 2. 전체 매니페스트 배포
oc apply -f k8s/
oc get pods -w
```

### 동작 확인

```bash
HOST=$(oc get route studyroom -o jsonpath='{.spec.host}')
curl -s "https://${HOST}/api/healthz"
curl -s "https://${HOST}/vision/healthz"
```

---

## 6. 다음 단계 (Sprint 2~3 예정)

[docs/STACK_MIGRATION_PLAN.md](docs/STACK_MIGRATION_PLAN.md) 기준 스택 전환 이후 단계에서는 아래 DevOps 고도화를 진행합니다. Helm 차트, Argo CD GitOps 배포(**필수**), Tekton CI(**가산점**)는 연결을 마쳤고 진행 상황은 [docs/TODO.md](docs/TODO.md)에 있습니다.

- dev 스모크 테스트 후 prod 자동 승격, 에러 버전 롤백 검증
- `api` HPA, JSON 구조화 로그 · LokiStack 필터 (Prometheus · Grafana 대시보드 및 알림은 완료, [k8s/monitoring](k8s/monitoring/README.md))
- 관리자 대시보드 및 k6 부하 시나리오를 통한 Before/After (M1~M5) 측정
