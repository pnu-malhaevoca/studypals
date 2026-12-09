# StudyPals 고도화 기획 명세서

시험 기간, 사람이 몰린 상태에서도 끊기지 않고 고쳐서 다시 배포하기

| 항목 | 내용 |
| --- | --- |
| 과목 | 지능형 IoT 플랫폼 · 팀 프로젝트 (Module 6 · 8) |
| 트랙 | B — 중간고사 앱에 DevOps 붙이기 |
| 대상 앱 | StudyPals (중간 과제 「나만의 컨테이너 만들기」 결과물) |
| 팀 · 역할 | 팀명: 말해보카 / PO: (기입) / 이번 주 진행자: (기입) |
| 작성 · 갱신 | 2026-11-27 Sprint 1 초안 v1 · 2026-11-30 스택 전환 반영 v2 · 2026-11-30 CI/CD 공지 반영 v3 |

이 문서는 Sprint 1 과제 정의서를 겸한다. 1단계 스택 전환 상세 설계는 [STACK_MIGRATION_PLAN.md](STACK_MIGRATION_PLAN.md)에 있으며, 내용이 바뀌면 갱신하고 Showcase에서 무엇이 왜 바뀌었는지 설명한다.

---

## 0. 한눈에 보기

- **무엇을**: 중간 과제로 만든 3D 온라인 독서실 StudyPals를, 시험 기간에 접속이 몰린 상태에서도 버그를 고쳐 끊김 없이 다시 배포할 수 있게 만든다.
- **왜**: 중간 과제 버전은 배포가 개인 환경의 수작업이고 API가 Python 단일 파드(`replicas: 1`)·Redis 단독 구조였다. 배포하는 순간 모든 사용자의 요청이 실패하고, 부하 상태도 보이지 않는다.
- **어떻게**:
  1. **스택 전환 (완료)**: API를 Spring Boot 3.5(Java 21)로 재작성하고, 저장소를 PostgreSQL 16 + Redis 7로 분리했으며, 자리 감지를 `vision` 서비스(FastAPI + YuNet)로 분리하고 방 안 채팅을 추가했다.
  2. **DevOps 고도화 (진행)**: Helm + ArgoCD(GitOps, **필수**)로 배포하고, CI(Tekton 기반 OpenShift Pipelines, **가산점**)로 테스트·이미지 빌드를 자동화한다. `api` HPA·Prometheus/Grafana·LokiStack·관리자 대시보드로 부하와 배포를 관측·검증한다.
- **어떻게 보여주나**: 관리자 대시보드의 [접속 폭증] · [배포] · [방 죽이기] · [비전 폭증] · [무작위] 버튼으로 "기말 전날 밤 11시"를 재현하고, 같은 시나리오를 중간 과제 기준선(Before)과 고도화 후(After)로 비교한다.
- **목표 수치**: 배포 리드타임 10분 이내, **하루 10회 이상 무중단 배포**, 부하 중 배포 실패율 1% 미만, 공부시간 끊김 0명.

---

## 1. 배경: StudyPals와 스택 전환 현황

### 1.1 중간 과제는 무엇이었나

중간 과제 「나만의 컨테이너 만들기」(`students/202355536/`)는 Red Hat Developer Sandbox(개인용 OpenShift 무료 환경)에 서비스를 배포하고, 배포에 쓴 YAML과 소개 문서를 Git에 올리는 과제였다.

- 이미지를 직접 빌드하지 않고 공개 이미지(`ubi9/nginx-124`, `ubi9/python-312`, `sclorg/redis-7`)에 ConfigMap으로 코드를 주입했다.
- Sandbox 할당량 제약으로 얼굴 감지는 브라우저(MediaPipe)에서 돌렸다.
- 운영, 무중단 재배포, 부하 대응은 평가 대상이 아니었다.

기말 팀 프로젝트는 트랙 B로 이 앱을 골라 컨테이너화, ROSA(수업용 Red Hat OpenShift Service on AWS 클러스터) 배포, DevOps 자동화와 완료 기준(DoD)을 적용한다.

### 1.2 StudyPals는 어떤 서비스인가 (스택 전환 반영)

여러 학생이 동물 캐릭터로 3D 도서관에 앉아 함께 공부하는 온라인 독서실(스터디윗미) 서비스다. 웹캠으로 자리에 있는지 확인해 실제로 앉아 있던 시간만 공부시간으로 기록한다.

| 기능 | 내용 |
| --- | --- |
| 가입 · 로그인 | 아이디 · 비밀번호로 가입. 비밀번호는 bcrypt 해시, 세션은 HttpOnly 쿠키 기반 JWT(30일) |
| 공부방 | 공개방 / 비공개방(6자리 코드), 정원 4 · 6 · 8명. 3D 도서관의 빈 자리를 클릭해 앉는다. 만든 사람은 방장(👑)이 되어 목록에서 방 이름 · 정원을 수정하거나 방을 삭제한다 (현재 접속 인원보다 적게는 줄일 수 없고, 삭제하면 방 안 사람은 목록으로 나간다) |
| 함께 공부 & 채팅 | 브라우저가 3초마다 서버에 하트비트를 보내고, 같은 방 사람들의 자리·상태(공부 중 · 자리 비움 · 휴식 · 대기)와 방 안 채팅(Redis Stream)을 받아 반영한다. 채팅은 하트비트에 얹어 받거나 웹소켓(Redis Pub/Sub)으로 실시간 전달하며, 서버 스위치로 전환한다 |
| 자리 감지 | 브라우저가 320×240 저해상도 JPEG를 주기적으로 `vision` 서비스(`/vision/detect`, OpenCV YuNet)에 보내 판정한다. 연속 2번 안 보이면 자리 비움으로 바꾸고 타이머를 멈춘다. 프레임은 메모리에서 판정 후 즉시 폐기하며 저장·로깅하지 않는다 |
| 공부시간 | 하트비트마다 Redis 해시에 실시간 누적하고, 1분마다 PostgreSQL(`study_*`)에 반영한다. 하루 총합, 과목별, 10분 칸별로 저장 |
| 플래너 | 과목, 할 일, 데일리 플래너, 시간표, D-DAY. 공부방에서 '지금 하는 일'을 고르면 이름표와 과목별 공부시간에 반영된다 |

더 자세한 내용은 [README.md](../README.md)에 있다.

### 1.3 기준선(Before) 대상: 중간 과제 배포 구조

```mermaid
flowchart LR
    U["브라우저<br/>3D 화면 · MediaPipe 얼굴 감지"] -->|HTTPS| R["Route"]
    R --> W["web: nginx ×1<br/>정적 파일 + /api 프록시"]
    W -->|"/api"| A["api: Python ×1<br/>로그인 · 방 · 하트비트 · 플래너"]
    A --> D[("redis ×1<br/>PVC 1Gi · AOF")]
    CM["ConfigMap ×4<br/>HTML·JS·CSS / nginx 설정 / 파이썬 코드 / 환경값"] -.마운트.-> W
    CM -.마운트.-> A
```

- 매니페스트 13개: Deployment 3, Service 3, Route 1, ConfigMap 4, Secret 1, PVC 1
- 코드를 고치면 개발자 노트북에서 아래를 직접 실행해야 했다.

```bash
python3 scripts/gen_configmaps.py      # src/ → ConfigMap YAML 재생성 (1MiB 제한 검사)
oc login --token=<토큰> --server=<API 주소>
oc apply -f k8s/
oc rollout restart deploy/studyroom-web deploy/studyroom-api
```

### 1.4 중간 과제 구조의 한계와 스택 전환(1단계) 현황

중간 과제 구조는 사람이 몰린 상태에서 자주 고쳐 배포할 때 아래 한계가 있었다. 1단계 스택 전환으로 코드·DB·컨테이너 구조의 병목은 해소했고, 이제 **CI/CD·GitOps·관측성·오토스케일링(API)·부하/장애 시연**을 붙인다.

| 영역 | 중간 과제 기준 (Before) | 시험 기간에 생기는 일 | 현재 현황 (`studypals/`) |
| --- | --- | --- | --- |
| 배포 | ConfigMap 코드 주입 + 수동 `oc apply` · `restart` | 개인 환경 의존, 단계 누락 시 옛 코드 실행, ConfigMap 1MiB 제한 | **전환 완료**: `Containerfile` 3종 + `BuildConfig` (ArgoCD GitOps · Helm · Tekton CI 전환 예정) |
| API 확장 | Python `replicas: 1`, 프로세스 전역 `threading.Lock` | 파드를 늘리면 좌석 중복 배정, 모든 방 하트비트가 Lock 1개에 대기 | **전환 완료**: Spring Boot `replicas: 2` + Redis 방 단위 분산 락(`LockRedisUtil`) |
| 배포 중 가용성 | `api` 파드 1개, `SIGTERM` 즉시 종료 | 재시작 중 요청 실패, 15초 이상 공백 시 공부시간 유실 · 20초 이상 시 좌석 해제 | **전환 완료**: `maxUnavailable: 0`, `preStop`, `graceful shutdown`, `:8081` 프로브 |
| 저장소 · 쓰기 | Redis 단독 + 플래너 JSON 통째 저장 (`planner.lock`) | 단일 장애점, 파드 확장 시 플래너 동시 수정 락 불가 | **전환 완료**: PostgreSQL 16(영구·트랜잭션) + Redis 7(실시간) + 1분 Flush |
| 로그인 · 인증 | PBKDF2-SHA256 20만 회, 서명 쿠키 | 정각 로그인 집중 시 CPU 고갈 위험 | **전환 완료**: bcrypt + HttpOnly JWT 쿠키 |
| 관측 | 평문 접근 로그만 존재, 메트릭 없음 | 병목 구간(`web → api → db/redis`)과 동시 접속자 파악 불가 | **일부 완료**: `/actuator/prometheus`, `vision /metrics` 노출, `api` · `vision` JSON 한 줄 로그, Prometheus · Grafana 대시보드 · 5xx 메일 알림 (LokiStack 필터는 S3-5) |

---

## 2. 문제 정의

### 2.1 상황: 기말 전날 밤 11시

시험 기간 공부는 "11시부터 다시 시작", "50분 공부 10분 휴식"처럼 시각을 맞춰서 한다. 평소보다 몇 배 많은 학생이 정각에 한꺼번에 로그인하고, 방에 들어가고, 카메라를 켠다.

사람이 많을수록 버그도 빨리 드러난다. "이름표 공부시간이 이상하다"는 제보가 들어오면, 가장 많은 사람이 쓰고 있는 바로 그 시간에 고쳐서 배포해야 한다.

### 2.2 문제 문장

> **StudyPals 개발 · 운영팀**은 **시험 기간처럼 접속이 몰린 시간에 버그를 고쳐 바로 배포해야 하는 상황**에서 **배포가 수작업이고 API가 파드 하나뿐이라, 배포하는 순간 서비스가 끊기고 부하 상태도 볼 수 없는 문제**를 겪는다. 그래서 **학생은 공부 도중 자리와 공부시간 기록을 잃고, 팀은 가장 바쁜 시간에 배포를 미루거나 장애를 늦게 알아채는 결과**가 생긴다.

### 2.3 문제를 나눠 보면

| 문제 | 겪는 사람 | 결과 |
| --- | --- | --- |
| ① 배포 병목: 빌드와 반영이 수작업이고, 로그인된 개인 환경에서만 배포할 수 있다 | 개발자 | 고친 코드가 늦게 반영되고, 급하게 하다 단계를 빠뜨린다 |
| ② 부하에 약한 구조: 단일 파드, 전역 Lock, 즉시 종료, 오토스케일링 부재 | 학생 | 피크에 느려지고, 배포나 장애 순간 요청이 실패해 공부시간이 빠진다 |
| ③ 보이지 않는 운영: 메트릭, 구조화된 로그, 알림이 없다 | 운영자 | 무엇이 병목인지, 배포가 사용자에게 영향을 줬는지 모른다 |

### 2.4 근거: 기준선 측정 (Before)

같은 조건에서 비교하려고 **중간 과제의 매니페스트 13개(`students/202355536/k8s/`)**를 그대로 ROSA에 올려서 잰다. Sprint 2 초에 측정하고 결과 칸을 채운다.

| ID | 측정 | 방법 | 기록할 값 | 결과 |
| --- | --- | --- | --- | --- |
| B1 | 수동 배포 | 코드 한 줄 수정 → 1.3의 절차 → 새 버전 확인 | 사람이 치는 단계 수, 반영 확인 수단, 되돌리기 방법, 배포 이력 (처음엔 회당 시간이었으나 비교에 맞지 않아 바꿈. 아래 B1 상세) | **로그인 + 수동 4단계, 확인은 눈으로만.** 1회 시도에서 수정이 반영되지 않았는데 끝난 것으로 판단함 |
| B2 | 처리 한계 | k6 가상 학생(로그인 → 입실 → 3초 하트비트)을 단계적으로 늘린다 | p95가 1초를 넘거나 에러율이 1%를 넘는 동시 접속자 수 | **약 325명** (325명 통과, 400명 실패. 아래 B2 상세) |
| B3 | 부하 중 배포 | B2 한계의 70% 부하를 유지하면서 `oc rollout restart` | 실패 요청 비율, 하트비트 공백이 15초를 넘은 인원 | **실패 0.015%, 15초 끊김 0회** (아래 B3 · B4 상세) |
| B4 | 파드 장애 | B3과 같은 부하에서 api 파드 강제 삭제 | 다시 정상 응답할 때까지 걸린 시간 | **약 12초** (그동안 실패 3.9%, 15초 끊김 244회) |

**B1 상세: 비교 기준을 바꾼 과정 (2026-12-09)**

1. **처음 계획:** 1.3의 절차(코드 수정 → `gen_configmaps.py` → `oc apply` → `oc rollout restart` → 확인)를 3회 반복하며 회당 걸린 시간을 재서 M1(배포 리드타임)과 비교하려 했다.
2. **준비하며 찾은 위험:** 원래 절차의 `oc apply -f k8s/`는 폴더 전체를 적용한다. 이 폴더에는 저장소에 커밋된 Secret과 Route도 있어서, 그대로 치면 실행 중인 redis와 다른 비밀번호로 api Secret을 덮어써 서비스가 깨지고, Route가 생겨 원본이 인터넷에 공개된다. 그래서 측정에서는 ConfigMap 4개만 적용하도록 절차를 고쳤다. 절차서가 없으면 사람마다 다르게 칠 수 있는 단계다.
3. **1회 시도:** 팀원이 절차서대로 명령을 쳐서 1분 56초 만에 끝났다고 판단했다. 그런데 클러스터를 확인해 보니 ConfigMap `studyroom-web-files`는 처음 배포한 뒤 한 번도 바뀌지 않았고 화면 제목도 그대로였다. 재시작만 되고 수정은 반영되지 않은 것이다. 정확한 원인(파일 저장 전에 생성 스크립트를 돌렸는지 등)은 알 수 없지만, `oc apply`가 `unchanged`로 끝나도 에러가 아니고 확인은 사람이 눈으로 하기 때문에 실패를 알아채지 못했다.
4. **기준을 바꾼 이유:**
   - 명령을 이어서 치면 1~2분이면 끝난다. After(M1)에는 이미지 빌드 · 테스트 · dev 반영 · prod 승격이 들어가 목표가 10분이라, 시간만 비교하면 After가 더 느려 보이고 개선을 보여 주지 못한다.
   - 재시작 자체는 원본도 잘 된다(B3, 실패 0.015%). 원본 배포의 문제는 속도가 아니라 3번처럼 **실패해도 모르는 것**, 2번처럼 **한 번의 실수로 서비스가 깨지는 것**, 그리고 되돌리기와 이력이 없다는 것이다.
   - 그래서 시간 측정을 반복하는 대신, 기록할 값을 아래처럼 절차 · 확인 · 되돌리기 · 이력으로 바꿨다.

| 항목 | Before (원본, B1) | After (M1 · M6 목표) |
| --- | --- | --- |
| 사람이 치는 명령 | `oc login` + 4단계 (생성 스크립트 · apply · restart · 확인) | 0회 (main 머지만) |
| 반영 확인 | 사람이 화면을 보고 판단. 1회 시도에서 반영 실패를 놓침 | CI가 `/api/version`이 새 SHA로 바뀐 것을 확인 |
| 빌드 · 테스트 | 없음 (코드를 ConfigMap으로 바로 주입) | PR CI, main 빌드 |
| 실수했을 때 | 폴더 전체 apply 한 번으로 Secret이 덮어써져 서비스가 깨질 수 있음 | Git에 없는 변경은 Argo CD가 되돌림 |
| 되돌리기 | 이전 버전이 저장되지 않아 코드를 다시 고쳐 다시 배포 | `git revert` → 자동 반영 (목표 3분) |
| 배포 이력 | 남지 않음 (누가 언제 무엇을 배포했는지 모름) | 커밋 · PipelineRun · Argo CD 동기화 이력 |

**B2 상세 (2026-12-09 측정)**

- 환경: 원본 매니페스트(web 1 · api 1 · redis 1, api CPU 한도 500m)를 `team1` 네임스페이스에 그대로 배포했다. Route는 빼고, k6 Job이 같은 네임스페이스의 `studyroom-web` Service로 직접 요청했다.
- 시나리오: `charts/studypals/files/k6/students.js`(#57)를 그대로 썼다. 원본 API와 경로 · 본문 · 쿠키가 같다. 측정할 때는 하트비트 요청만 따로 기준(p95 1초, 에러율 1%)을 걸고, 인원을 늘리는 구간과 유지하는 구간을 나눠 집계했다.
- 단계: 가입 속도를 초당 약 3명으로 맞춰 목표 인원까지 늘린 뒤 2분 유지. 단계마다 1회 측정.

| 인원 | 하트비트 p95 (유지 구간) | 하트비트 p95 (전체) | 에러율 | 15초 끊김 (회) | api CPU (유지 중) | 판정 |
| --- | --- | --- | --- | --- | --- | --- |
| 25 | 4ms | 4ms | 0% | 0 | 15m | 통과 |
| 100 | 24ms | 25ms | 0% | 0 | 77m | 통과 |
| 250 | 11ms | 13ms | 0% | 0 | 163m | 통과 |
| 325 | 11ms | 364ms | 0% | 24 | 206m | 통과 |
| 400 | 1.89s | 8.8s | 6.7% | 461 | 213m | 실패 |
| 600 | 10.3s | 31s | 27% | 743 | 322m | 실패 |

- 서서히 느려지지 않고 한 번에 무너진다. 250명까지 p95가 10ms대였다가 400명에서 1.9초가 된다.
- 무너진 시점에도 api CPU는 한도의 40~60%였다. 하트비트가 프로세스 안의 전역 락(`_lock`, `replicas: 1` 전제)으로 한 줄로 처리되는데, 같은 프로세스에서 가입 · 로그인의 PBKDF2 해시(20만 회)가 함께 돌아 하트비트가 그 뒤에 밀린다. 325명에서도 유지 구간은 괜찮았지만 가입이 몰린 구간에서 15초 끊김이 24번 났다.
- 락이 프로세스 안에 있어서 파드를 늘려 대응할 수도 없다.

**B3 · B4 상세 (2026-12-09 측정)**

- 환경 · 시나리오는 B2와 같다. B2의 70%인 230명을 80초에 걸쳐 채우고 300초 유지하면서, 유지 시작 약 1분 뒤에 동작을 실행했다. 별도 파드가 0.5초마다 api Service와 web Service의 `/api/healthz`를 확인했다.

| ID | 동작 | 실패 요청 | 15초 끊김 (회) | `/api/healthz` 확인 |
| --- | --- | --- | --- | --- |
| B3 | `oc rollout restart deploy/studyroom-web deploy/studyroom-api` | 0.015% (26,411건 중 4건) | 0 | 재시작 14초 동안 실패 없음 |
| B4 | `oc delete pod` (api 파드 1개) | 3.9% (25,924건 중 1,010건) | 244 (학생 230명, 사실상 전원) | 삭제 후 2초부터 13초까지 실패, 약 12초 뒤 회복 |

- B3: 파드가 1개여도 기본 롤링 업데이트(`maxSurge` 25%)가 새 파드를 먼저 띄우고 옛 파드를 내려서 끊김이 거의 없었다. 원본 배포의 문제는 재시작 자체보다 손으로 하는 절차(B1)와 늘릴 수 없는 구조(B2)다. 또 재시작하는 동안 잠깐 api 파드가 2개 떠서, 프로세스 안의 락으로 막던 좌석 배정이 겹칠 수 있다 (k6로는 확인하지 못함).
- B4: 대신 받을 파드가 없어 새 파드가 준비될 때까지 약 12초 동안 api가 응답하지 않았다. 사용자 쪽 피해는 더 길어서, 일부 하트비트는 최대 60초 동안 응답 없이 기다리다 실패했다. 그 결과 학생 거의 전원에게 15초 넘는 공백이 생겼다 (60초는 nginx가 사라진 파드로 연결을 기다린 시간으로 추정).

---

## 3. 목표 아웃컴

핵심 지표는 M1·M2(배포 속도와 빈도)와 M3·M4(배포해도 사용자가 안 끊김)이다. M5·M6는 보조 지표다.

| ID | 지표 | 정의 | 현재값 | 목표값 | 측정 방법 |
| --- | --- | --- | --- | --- | --- |
| M1 | 배포 리드타임 (DORA) | main 머지부터 prod에서 새 버전이 응답할 때까지 | 로그인 + 수동 4단계, 반영 확인은 눈으로만 (B1) | **10분 이내**, 수동 단계 0회 | CI가 머지 시각과 `/api/version` 응답이 바뀐 시각을 기록 |
| M2 | 배포 빈도 (DORA) | 부하가 있는 상태에서 안전하게 배포할 수 있는 횟수 | 하루 1~2회 한계 (수작업 부담) | **하루 10회 이상 무중단 배포 가능** | CI/ArgoCD 배포 이력 + 부하 중 연속 배포 시연 |
| M3 | 부하 중 배포 실패율 (변경 실패율) | 피크를 재현한 부하 속에서 배포하는 동안 실패한 요청 비율 | 0.015% (B3), 파드 장애 시 3.9% (B4) | **1% 미만** | k6 `http_req_failed` |
| M4 | 공부시간 끊김 | 배포 · 장애 중 하트비트 공백이 15초를 넘은 가상 학생 수 | 배포 0회 (B3), 파드 장애 244회 (B4, 230명 중 사실상 전원) | **0명** | k6 가상 학생별 하트비트 간격 기록 |
| M5 | 피크 응답 시간 | B2 한계의 2배 접속자(약 650명)에서 하트비트 p95 | 600명에서 10.3초 (B2 상세) | **500ms 이하** | k6, Prometheus 히스토그램 |
| M6 | 복구 시간 (MTTR · DORA) | 잘못된 버전이 배포된 뒤 알아채고 이전 버전으로 되돌리기까지 | 사람이 직접 발견 + 코드를 다시 고쳐 수동 재배포 (이전 버전 저장 없음, B1) | 알림 **1분 이내**, 복구 **3분 이내** | 알림 발생 시각, ArgoCD 동기화 이력 |

---

## 4. 범위

**다루는 것 (In)**

- `web` · `api` · `vision` Containerfile 이미지화(완료) 및 `admin` 대시보드 컨테이너 추가
- ArgoCD GitOps 배포(**필수**) + Helm 차트(`k8s/` 17개 패키징), `dev` / `prod` 분리
- CI 파이프라인(테스트 · 빌드 · 푸시, Tekton 기반 OpenShift Pipelines, **가산점**)
- Spring Boot 무상태 API(좌석 처리 Redis 분산 락, PostgreSQL 16 + Redis 7 분리, 다중 레플리카, 무중단 롤링 업데이트, 완료) + `api` HPA
- 메트릭(`api` `/actuator/prometheus`, `vision` `/metrics`) · Grafana 대시보드 · 알림, JSON 구조화 로그 · LokiStack
- 관리자 대시보드: 부하 · 배포 · 장애 버튼과 지표 표시
- 자리 감지 모델 서버(`vision`) 분리(완료) 및 향후 졸음(`DROWSY`) 감지 확장
- 방 안 채팅(3초 하트비트 + Redis Stream, 완료)
- k6 부하 시나리오와 Before / After 측정
- 디자인 변경: 배포 시연에서 "눈에 보이는 수정"으로 사용

**다루지 않는 것 (Out)**

- 얼굴 영상을 서버가 중계하는 기능. 방 인원의 제곱으로 트래픽이 늘고, 영상이 서버를 거쳐 개인정보 부담이 크다
- 실제 사용자 대규모 모집. 부하는 k6로 재현한다
- Redis 클러스터 · Sentinel 같은 분산 DB 수평 확장. PostgreSQL 1개 + Redis 1개 + 백업으로 한정한다
- 여러 클러스터 · 리전, 외부 CDN
- 랭킹 같은 새 학습 기능. 목표 아웃컴과 연결되지 않으면 넣지 않는다
- 분산 트레이싱(Tempo). 클러스터에 Tempo가 없다 (S2-1). 요청 추적은 JSON 로그 `trace_id`로 한다

**여유가 있을 때만 (P3)**: NetworkPolicy, PostgreSQL·Redis 백업 CronJob, 졸음(`DROWSY`) 판정, WebRTC P2P 캠, 정적 파일 해시 캐시

---

## 5. 사용자와 유스케이스

| 행위자 | 목표 |
| --- | --- |
| 학생 (앱 사용자) | 시험 기간 밤에도 끊기지 않고 공부방에 앉아 공부시간을 기록하고 채팅한다 |
| 개발자 | 고친 코드를 기다림이나 수작업 없이 하루에도 여러 번 안전하게 운영에 반영한다 |
| 운영자 (관리자) | 부하 · 배포 · 장애가 사용자에게 어떤 영향을 주는지 보고, 문제가 생기면 바로 되돌린다 |

| ID | 유스케이스 | 성공 조건 | 시점 |
| --- | --- | --- | --- |
| UC1 | 개발자가 버그 수정을 main에 머지하면 운영에 자동으로 반영된다 | 수동 `oc` 명령 없이 새 버전이 응답 (M1 · M2) | **MVP** · Sprint 2 |
| UC2 | 운영자가 접속 폭증을 일으킨 상태에서 배포하거나 파드를 죽여도 학생의 공부방은 끊기지 않는다 | 실패율 1% 미만, 공부시간 끊김 0명 (M3 · M4) | Sprint 3 |
| UC3 | 운영자가 잘못된 배포를 알림으로 알아채고 이전 버전으로 되돌린다 | 알림 1분, 복구 3분 (M6) | Sprint 3 |

**MVP — Sprint 2가 끝나는 12/4까지 ROSA에서 동작할 범위**

- UC1: main 머지 → CI(Tekton) 이미지 빌드 → ArgoCD가 ROSA dev에 자동 배포 (prod는 승격 PR 머지로 반영)
  - ArgoCD 배포는 필수 요건이므로 먼저 완성한다. CI가 늦어지면 BuildConfig로 빌드하고 이미지 태그를 직접 커밋하는 방식으로도 GitOps 배포가 성립하게 한다.
- 관리자 대시보드 최소판: 현재 버전과 파드 수 표시, [접속 폭증] 버튼
- 중간 과제 기준선 B1~B4 측정 완료

---

## 6. 시험 기간 부하 지점

시험 기간에 몰리는 요청을 StudyPals 현재 구조에 맞춰 정리했다. 마지막 열은 관리자 대시보드에서 그 상황을 재현하는 버튼이다.

| 부하 지점 | StudyPals에서 일어나는 일 | 대응 | 재현 버튼 |
| --- | --- | --- | --- |
| 정각 동시 입실 | 로그인(bcrypt)과 방 목록 5초 폴링, 입실 직후 3초 하트비트가 한꺼번에 몰린다 | `api` HPA와 최소 레플리카(`replicas: 2`), 방 목록 응답 짧은 Redis 캐시 | 접속 폭증 |
| 하트비트 누적 & DB 쓰기 폭증 | 접속자 N명이면 초당 N/3 요청이 온다. 매번 DB를 조회·기록하면 PostgreSQL이 먼저 병목이 된다 | 하트비트 경로는 **PostgreSQL 미경유**(Redis 락·presence·채팅·캐시·공부시간만 사용), 공부시간은 1분마다 DB 일괄 반영(`StudyRecordFlushScheduler`, 최대 1분 유실 허용) | 접속 폭증 |
| 파드를 늘렸더니 DB 커넥션 고갈 | `api` HPA로 파드가 늘면 DB 커넥션(`파드 수 × HikariCP 풀 10개`)이 PostgreSQL `max_connections`(기본 100)를 넘을 수 있다 | `api` HPA 최대치를 8파드(최대 80커넥션)로 제한하고, Redis CPU·연결 수와 함께 관찰 ("확장이 만능은 아니다" 시연) | 접속 폭증 |
| 배포 중 파드 교체 | 구버전 파드 종료 중 진행 중이던 요청이 실패하고 공부시간 공백이 생긴다 | `replicas: 2`, `maxUnavailable: 0`, `preStop` sleep, `server.shutdown=graceful`, `:8081` readiness 프로브 | 배포 |
| 파드 장애 | 특정 파드가 갑자기 죽으면 그 파드가 처리하던 요청이 다른 파드로 넘어가야 한다 | 무상태 API(상태는 PostgreSQL/Redis에 분리), `PodDisruptionBudget`, 자가 복구 | 방 죽이기 |
| 비전 요청 몰림 & 업로드 대역폭 | 입실 직후 다 같이 카메라를 켜면 첫 감지 요청이 몰린다. 모델 로딩 시간(콜드 스타트)과 프레임 업로드 대역폭·메모리 누적 위험. (향후 졸음 `DROWSY` 1~2초 주기 도입 시 수십 배 증가) | `vision` 전용 HPA(1~4), `startup`·`readiness` probe, nginx 쿠키 기준 `limit_req` 및 `64KB` 본문 제한, `cv2.setNumThreads(1)` | 비전 폭증 |
| 디자인 변경 배포 직후 | 현재 `html · js · css`가 `Cache-Control: no-cache`라 새 버전 배포 시 접속자 전원이 파일을 재검증·다운로드한다 | 파일 이름에 내용 해시를 붙여 장기 캐시하고 `html`만 재검증 (P3) | 배포 |

해당 없어서 뺀 것

- 랭킹 · 통계 조회 몰림: 그런 기능이 없다
- 로그인 토큰 동시 만료: JWT 만료가 30일이라 영향이 작다
- 핫 룸: 정원이 최대 8명이라 방 하나에 몰리는 양이 작다

---

## 7. 해결 방안

### 7.1 목표 아키텍처

```mermaid
flowchart LR
    DEV["개발자"] -->|"main 머지"| GIT["Git 저장소<br/>studypals (앱 · Helm 차트)"]
    GIT -->|"웹훅"| CI["CI (가산점)<br/>Tekton · OpenShift Pipelines<br/>테스트 · 이미지 빌드"]
    CI -->|"이미지 push"| REG[("내부 레지스트리<br/>(ImageStream)")]
    CI -->|"이미지 태그 커밋"| GIT
    GIT -->|"변경 감지"| ARGO["CD (필수)<br/>ArgoCD · OpenShift GitOps"]
    subgraph NS["ROSA 네임스페이스 (dev · prod)"]
        RT["Route<br/>edge TLS"] --> WEB["web: nginx ×2"]
        WEB -->|"/api"| API["api: Spring Boot ×2~8<br/>HPA · :8081 Actuator"]
        WEB -->|"/vision"| VIS["vision: FastAPI ×1~4<br/>HPA · YuNet"]
        WEB -->|"/admin"| ADM["admin 대시보드"]
        API --> PG[("PostgreSQL 16<br/>PVC 1Gi")]
        API --> RDS[("Redis 7<br/>PVC 1Gi · AOF")]
        ADM -->|"실행"| K6["k6 부하 Job"]
        ADM -.->|"장애 주입"| API
        K6 --> WEB
    end
    ARGO -->|"동기화"| NS
    MON["Prometheus · Grafana<br/>LokiStack"] -.->|"수집"| API
    MON -.->|"수집"| VIS
    ADM -.->|"지표 조회"| MON
```

### 7.2 배포 흐름

1~3은 CI(가산점), 4~6은 CD(필수)다. CD는 CI 없이도 동작해야 한다.

1. PR을 열면 GitHub 웹훅으로 Tekton 파이프라인이 실행되어 테스트(Gradle/pytest)와 이미지 빌드만 확인한다.
2. main에 머지하면 Tekton 파이프라인이 `web` · `api` · `vision` · `admin` 이미지를 빌드해 커밋 SHA 태그로 내부 레지스트리에 푸시한다.
3. 파이프라인이 `values-dev.yaml`의 이미지 태그를 새 SHA로 바꿔 커밋한다. (CI 구축 전에는 BuildConfig로 빌드한 뒤 이 커밋을 사람이 한다.)
4. ArgoCD가 변경을 감지해 dev를 동기화한다. 롤링 업데이트(`maxUnavailable: 0`)는 새 파드가 Ready가 된 뒤 옛 파드를 내린다.
5. dev 스모크 테스트(`/api/healthz`, `/api/version`)를 통과하면 `values-prod.yaml` 태그를 승격하고 prod가 동기화된다. Sprint 2에는 승격 PR을 사람이 머지하고, Sprint 3에 자동화한다.
6. 롤백은 태그 커밋을 `git revert`하는 것이다. ArgoCD가 이전 버전으로 되돌린다. (PostgreSQL Flyway 마이그레이션은 트랜잭션 롤백이 지원돼 실패 시 스키마가 반쯤 남지 않는다.)

### 7.3 앱 · 인프라 변경 현황

| 변경 | 상태 | 내용 | 목적 |
| --- | --- | --- | --- |
| 컨테이너 이미지화 | **완료** | `web` · `api` · `vision` Containerfile 작성, `gen_configmaps.py` 삭제 | 1MiB 제한 및 수동 생성 제거 |
| 좌석 · 상태 무상태화 | **완료** | Redis 방 단위 분산 락(`LockRedisUtil`) + PostgreSQL/Redis 분리 + 1분 Flush | `api` 다중 레플리카, 무중단 |
| 무중단 종료 · 프로브 | **완료** | `server.shutdown=graceful`, `preStop` sleep, `:8081` startup/readiness/liveness | 배포 중 요청 유실 방지 |
| 메트릭 엔드포인트 | **완료** | `api`(`/actuator/prometheus`), `vision`(`/metrics`) 노출 | 07 모니터링, M3 · M5 |
| 방 안 채팅 | **완료** | 3초 하트비트 + Redis Stream(`chat:{roomId}`), 분당 속도 제한. 웹소켓 전달(Redis Pub/Sub)과 전환 스위치는 #46 | 소통 기능 추가 (DB 미경유) |
| `/api/version` | **진행** | 이미지 태그와 커밋 SHA 반환 엔드포인트 추가 완료(외부 Route는 차단, 클러스터 내부 호출). k8s 환경변수 주입은 Helm 전환 시(#5) | M1 측정, 대시보드 표시 |
| JSON 구조화 로그 | **완료** | `api`(Spring Boot 구조화 로그 + Micrometer Tracing trace id) · `vision`(uvicorn 로그 포함) JSON 한 줄 로그(경로, 상태, `latency_ms`, `trace_id`). LokiStack 조회 · 필터는 S3-5 | 08 로깅, M6 |
| 방 목록 캐시 · keepalive | **예정** | 방 목록 조회 짧은 Redis 캐시, `nginx` `upstream keepalive` | 정각 동시 입실 부하 완화 |
| 정적 파일 해시 캐시 | **P3** | 파일명 해시 + 장기 캐시, `html`만 재검증 | 디자인 배포 직후 다운로드 완화 |

### 7.4 관리자 대시보드

시험 기간 상황을 버튼 하나로 재현하고, 그때 지표가 어떻게 움직이는지 한 화면에서 본다.

**화면 구성**

- 상단: 환경(dev / prod), 현재 버전(이미지 태그 · 커밋), 마지막 배포 시각
- 지표: 동시 접속자, 초당 요청, p95 응답 시간, 에러율, 파드 수(`api` · `web` · `vision`)와 HPA 목표치, 배포 진행 상태
- 버튼 5개 (아래 표)
- 이벤트 기록: 누른 버튼, 시각, 그동안의 에러율과 p95. Before / After 비교에 그대로 쓴다

| 버튼 | 하는 일 | 재현하는 상황 | 기대하는 동작 | 볼 지표 |
| --- | --- | --- | --- | --- |
| 접속 폭증 | k6 Job 실행. 가상 학생 N명이 1분 안에 로그인 → 입실 → 3초 하트비트 | 정각 동시 입실 | 최소 레플리카가 첫 충격을 받고 HPA가 `api`를 늘린다 (최대 8파드) | p95, 에러율, 파드 수, DB 커넥션 |
| 배포 | Tekton 파이프라인(PipelineRun)을 실행해 실제 배포 경로를 그대로 탄다. 시연 시간이 짧으면 롤링 업데이트만 바로 일으키는 '재시작' 모드를 쓴다 | 피크 중 긴급 핫픽스 | 무중단 롤링 업데이트 | 배포 중 실패율, 15초 공백 인원, 리드타임 |
| 방 죽이기 | `api` 파드 하나를 골라 강제 삭제 | 그 방 사람들의 요청을 처리하던 서버가 갑자기 죽음 | 다른 파드가 이어받고(상태가 PostgreSQL/Redis에 있음) 새 파드가 뜬다 | 복구 시간, 에러율 |
| 비전 폭증 | 가상 학생들이 자리 감지 프레임을 한꺼번에 보낸다 | 입실 직후 다 같이 카메라를 켬 | `vision` HPA(1~4), 로딩 전 파드에는 트래픽이 가지 않음 | vision p95, 메모리, 파드 수 |
| 무작위 | 위 버튼들을 무작위 순서와 간격으로 정해진 시간 동안 실행 | 실제 시험 기간처럼 여러 일이 겹침 | 겹쳐도 지표가 목표 안에 있다 | 전체 에러율 |

**안전장치**

- 관리자 계정만 접근한다. 일반 로그인과 권한을 분리한다.
- 대시보드의 ServiceAccount는 자기 네임스페이스 안에서 필요한 권한(파드 조회 · 삭제, Job 생성, Deployment 조회)만 가진다.
- 수업 클러스터는 다른 팀과 같이 쓴다. 부하 버튼은 가상 학생 수와 실행 시간에 상한을 두고(기본값은 B2 측정 후 결정), k6는 클러스터 공용 Router 대신 `web` Service로 직접 요청한다.
- 장애 · 부하 버튼은 설정값으로 켜고 끈다. 평소에는 꺼 둔다.

### 7.5 자리 감지 모델 컨테이너화 (구현 완료 · 확장 예정)

- **구현 내용**: `vision` Deployment(FastAPI + OpenCV YuNet ONNX, 모델 이미지 내장). 브라우저는 320×240 저해상도 JPEG 프레임을 `/vision/detect`로 전송하고, 서버(`detector.py`)가 중앙 정사각형 크롭 → 전체 화면 순으로 2단계 얼굴 감지를 수행해 `{detected, score}`를 반환한다.
- **개인정보 · 장애 대응**: 프레임은 메모리에서 판정 후 즉시 버리며 디스크 저장이나 본문 로깅을 하지 않는다. 서버 판정이 실패·타임아웃되면 미감지 횟수에 넣지 않고 직전 상태를 유지한다.
- **향후 확장(P3)**: **졸음(`DROWSY`) 판정**을 위해 눈 감김 점수를 주는 모델과 `1~2초` 짧은 주기를 적용할 경우 요청이 수십 배 증가해 `vision` HPA와 `[비전 폭증]` 시나리오가 실제 부하 상황으로 연결된다.

---

## 8. DevOps 기술 범위 (01~12)

우선순위: P1 = Sprint 2 (MVP), P2 = Sprint 3, P3 = 여유가 있을 때

> **공지 반영 (2026-11-30)**
> - CD(GitOps)는 **필수**다. 트랙 A/B 모두 ArgoCD 기반 GitOps로 애플리케이션을 배포한다.
> - CI 파이프라인은 **선택(가산점)**이다. 소스 빌드나 컨테이너 이미지 생성에 CI 파이프라인을 쓰면 가산점을 받는다. ROSA에서는 Tekton 기반 OpenShift Pipelines를 쓸 수 있고, Jenkins 등 다른 CI 도구도 허용된다.

| 번호 | 항목 | 구분 | StudyPals 적용 내용 | 연결 지표 | 우선순위 |
| --- | --- | --- | --- | --- | --- |
| 01 | 컨테이너 & 도커 | 필수 | `web`(nginx) · `api`(ubi9/openjdk-21) · `vision`(python-312) Containerfile **완료**, `admin` 추가 예정. 비루트 · 임의 UID 동작 | M1 · M2 | P1 |
| 02 | 오픈시프트 클러스터 | 선택 | ROSA `dev`/`prod` 네임스페이스 구성, `ResourceQuota` · `LimitRange` · `restricted-v2` SCC 정합성 검증 | — | P1 |
| 03 | 파드 배포 & 구성 | 필수 | `api` · `vision` · `web` · `postgres` · `redis` 매니페스트 17개(프로브·`preStop`·`maxUnavailable: 0`) **완료**, `PodDisruptionBudget` 추가 | M3 · M4 | P1 |
| 04 | CI/CD | CD 필수 · CI 가산점 | CD는 06(ArgoCD)으로 충족. CI는 Tekton(OpenShift Pipelines)으로 PR마다 테스트·빌드, main 머지 시 이미지 빌드·푸시와 태그 커밋 | M1 · M2 | P1 (06 다음) |
| 05 | Operator / Helm | 선택 | `k8s/` 매니페스트 17개를 Helm 차트로 묶고 `values-dev.yaml` · `values-prod.yaml`로 환경 분리 | M1 | P1 |
| 06 | GitOps (ArgoCD) | **필수 (공지)** | 차트와 이미지 태그 변경을 감지해 자동 동기화(`selfHeal`). 롤백은 `git revert`. CI 없이도 동작해야 한다 | M1 · M2 · M6 | P1 (최우선) |
| 07 | 모니터링 | 선택 | `/actuator/prometheus` · `/metrics` **완료**, COO Prometheus 수집 · Grafana 대시보드(RPS·p95·에러율·HPA·DB 커넥션) · 5xx 메일 알림 **완료** ([k8s/monitoring](../k8s/monitoring/README.md)) | M3 · M5 · M6 | P2 |
| 08 | 로깅 | 선택 | JSON 한 줄 로그(경로·상태·`latency_ms`·trace id) **완료**, LokiStack에서 에러·느린 요청 필터 | M6 | P2 |
| 09 | 트레이싱 | 선택 | **제외**: 클러스터에 Tempo가 없다 (S2-1). Micrometer Tracing은 JSON 로그 `trace_id`를 만드는 데만 쓴다 | — | 제외 |
| 10 | 네트워크 심화 | 선택 | Route edge TLS 유지, `NetworkPolicy`로 `web → api:8080`, `web → vision:8000`, `api → postgres:5432`, `api → redis:6379`만 허용 | — | P3 |
| 11 | 고가용성 & 백업 | 선택 | 좌석 Redis 분산 락 · `api` 다중 레플리카 **완료**. PostgreSQL(`pg_dump`) · Redis AOF 백업 CronJob | M3 · M4 | P2 (백업은 P3) |
| 12 | 클라우드 Native | 선택 | 무상태 API · 12-Factor 환경변수 분리 **완료**. `vision` HPA **완료**, `api` HPA(2~8) 추가 | M3 · M5 | P2 |

---

## 9. 스프린트 계획과 백로그

| 스프린트 | 기간 | Sprint Goal | 점검 때 보여줄 것 |
| --- | --- | --- | --- |
| Sprint 1 | ~11/27 | 문제를 검증하고 과제를 정의한다 | 이 명세서, 백로그 보드 |
| Sprint 2 | 11/27~12/4 | 스택 전환을 마치고, 개발자가 main에 머지하면 사람 손 없이 ROSA에 반영되며, 바꾸기 전 수치가 잡혀 있다 | 스택 전환 완료본, 머지 → 자동 배포 데모, 기준선 B1~B4 |
| Sprint 3 | 12/4~12/18 | 시험 기간 피크를 재현한 상태에서 배포하고 파드를 죽여도 공부방이 끊기지 않고, 그 과정을 지표로 보여준다 | 최종 Showcase, Before / After 비교 |

| ID | 항목 | 상태 | 인수 조건 | 기술 | 스프린트 |
| --- | --- | --- | --- | --- | --- |
| S2-0 | 스택 전환 (Spring Boot · PostgreSQL · Redis · vision · 채팅) | **완료** | API 포팅, 통합·단위 테스트 통과, `k8s/` 17개 매니페스트 및 BuildConfig 준비 | 01 · 03 · 11 | 2 |
| S2-1 | ROSA 권한 · 도구 · 쿼터 확인 | **진행** | 네임스페이스 생성, `ResourceQuota`·`LimitRange`·`restricted-v2` SCC, OpenShift GitOps·Pipelines·모니터링·LokiStack 설치 여부 표로 정리. 결과는 [ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md), dev · prod 프로젝트(`team1-dev` · `team1-prod`) 구성 완료, 남은 확인은 같은 문서 7장 | 02 | 2 |
| S2-2 | 중간 과제 기준선 측정 | 예정 | 중간 과제(`students/202355536/k8s/`)를 ROSA에 배포, k6 시나리오 작성, B1~B4 결과 기입 | 측정 | 2 |
| S2-3 | Containerfile (`web` · `api` · `vision`) | **완료** | 임의 UID(`1000680000:0`)에서 빌드·실행 확인, ConfigMap 코드 주입 제거 | 01 | 2 |
| S2-4 | Helm 차트 | dev 검증 완료 | `charts/studypals/` 패키징, dev/prod values 분리, `team1-dev` 배포·health·기능 smoke test 성공. 검증 내역은 차트 README 참고 | 05 | 2 |
| S2-5 | CI 파이프라인 (Tekton, 가산점) | **진행** (2026-12-02 PR 파이프라인 · main 머지 파이프라인 동작 확인, webhook 연결. #33 머지 후 실제 머지로 자동 실행 확인 남음) | main 머지 시 테스트·이미지 푸시와 dev 태그 커밋이 자동으로 이어진다. S2-6 이후 진행 | 04 | 2 |
| S2-6 | ArgoCD 연결 (필수) | 완료 (2026-12-01, dev · prod 등록, CI 없이 태그 커밋 배포 확인) | 태그 커밋 후 사람 손 없이 dev에 반영. Git과 클러스터가 다르면 자동으로 맞춘다. CI 없이 수동 태그 커밋으로도 동작 | 06 | 2 |
| S2-7 | `/api/version` | **진행** (k8s 주입 #5 확인 2026-12-02, CI가 `deploy` 커밋에 머지 시각 기록. 반영 시각 기록 남음) | 엔드포인트 반영 완료. 응답에 이미지 태그와 커밋이 있고(k8s 주입 #5), CI가 머지 시각과 반영 시각을 기록한다 | M1 | 2 |
| S2-8 | 관리자 대시보드 최소판 | 예정 | 버전 · 파드 수 표시. [접속 폭증]이 k6 Job을 실행하고 상한을 지킨다 | 대시보드 | 2 |
| S3-1 | 좌석 처리 Redis 분산 락 · 무상태 API | **완료** | 전역 Lock 제거. 동시 입실 테스트에서 중복 좌석 0건, `api` 2개 이상으로 동작 | 11 · 12 | 3 |
| S3-2 | 무중단 종료 검증 | **진행** | 코드/프로브(`graceful shutdown`, `preStop`) 반영 완료. 부하 중 롤링 업데이트 실패율 1% 미만(M3), 공백 0명(M4) 실측 | 03 · 11 | 3 |
| S3-3 | `api` HPA (`2~8`) | **진행** (차트 반영 #35, 클러스터 확인 남음) | 접속 폭증 때 `api`가 최대 8파드까지 늘고, 부하가 끝나면 줄어든다 | 12 | 3 |
| S3-4 | 메트릭 · 대시보드 · 알림 | **완료** (#38) | `team1` COO Prometheus · Grafana에서 M3 · M5 · DB 커넥션 · HPA 실시간 확인, 5xx 알림 메일 1분 내 도착(Alertmanager → 메일 구간 확인, 전체 구간은 S3-9). Redis 연결 수는 범위 밖 | 07 | 3 |
| S3-5 | 구조화된 로그 | **진행** | `api` · `vision` JSON 한 줄 로그 적용 완료. LokiStack에서 5xx와 느린 요청 필터 | 08 | 3 |
| S3-6 | 나머지 버튼 | 예정 | [배포] · [방 죽이기] · [무작위] 동작, 이벤트 기록 | 대시보드 | 3 |
| S3-7 | `vision` 컨테이너 · HPA · 버튼 | **진행** | `vision` 서비스 및 HPA(1~4) 완료. [비전 폭증] 버튼 연동 및 부하 시연 | 01 · 12 | 3 |
| S3-8 | prod 자동 승격 · 롤백 | 진행 중 (수동 승격 #23 · revert 롤백 #21 확인, 자동 승격 남음) | dev 스모크 테스트 통과 시 prod 반영(M1 10분 이내), revert로 3분 안에 복구(M6) | 06 | 3 |
| S3-9 | After 측정 · Showcase | 예정 | B1~B4와 같은 시나리오로 M1~M6 측정, Before / After 표 작성 | 측정 | 3 |
| P3 | 여유가 있을 때 | — | `NetworkPolicy`, PostgreSQL·Redis 백업 CronJob, 졸음(`DROWSY`) 판정, WebRTC P2P 캠, 정적 파일 해시 캐시 | 10 · 11 | — |

---

## 10. 완료 기준 (DoD)

백로그 항목 하나가 "완료"가 되려면 아래를 모두 만족해야 한다.

- [ ]  main에 머지됐다 (PR 리뷰 1명 이상)
- [ ]  CI가 통과했다 (빌드 · 테스트). CI 구축 전에는 로컬 `./gradlew test` · `pytest` 통과로 대신한다
- [ ]  수동 `oc` 명령 없이 ArgoCD GitOps로 ROSA dev에 배포되어 동작을 확인했다 (필수 요건)
- [ ]  설정과 비밀값이 이미지에 들어가지 않았다 (ConfigMap · Secret으로 분리)
- [ ]  모든 컨테이너에 requests · limits와 restricted-v2 SCC에 맞는 securityContext가 있다
- [ ]  관련 지표가 대시보드에 보이거나 측정 결과가 기록됐다
- [ ]  README 또는 이 명세서를 갱신했다

---

## 11. 최종 시연 시나리오: 기말 전날 밤 11시

1. **평소**: 대시보드에 `api` 파드 2개, `vision` 파드 1개, 접속자 몇 명. 현재 버전 v1.
2. **23:00 [접속 폭증]**: 1분 안에 가상 학생들이 입실한다. p95가 오르고 HPA가 `api` 파드를 늘린다.
3. **버그 제보**: 이름표 공부시간 표시나 UI 디자인을 고쳐 main에 머지한다. 부하가 계속되는 중에 Tekton 파이프라인 → ArgoCD → 롤링 업데이트가 진행된다. 대시보드에서 버전이 v2로 바뀌는 동안 에러율 1% 미만, 공부시간 끊김 0명을 확인한다.
4. **[방 죽이기]**: `api` 파드 하나를 지운다. 학생 화면은 끊기지 않고 새 파드가 뜬다.
5. **[비전 폭증]**: `vision` 파드가 따로 늘어난다(1~4). 로딩 중인 파드에는 트래픽이 가지 않는다.
6. **잘못된 배포**: 에러를 내는 버전을 배포한다. 1분 안에 알림이 오고, revert로 3분 안에 되돌린다. (Flyway 마이그레이션 실패 시 PostgreSQL 트랜잭션 롤백 포함)
7. **Before / After**: 같은 시나리오를 중간 과제 구조(파드 1개, 수동 배포)에서 잰 B1~B4 결과와 나란히 보여준다.

---

## 12. 위험과 대응

| 위험 | 영향 | 대응 |
| --- | --- | --- |
| ArgoCD(OpenShift GitOps) 권한이 부족 | 필수 요건 06 미충족 | S2-1에서 가장 먼저 확인하고, 막히면 바로 수업 운영진에 문의. **S2-1 결과:** GitOps 1.22.4 설치, `team1`이 클러스터 Argo CD 관리 대상. Argo CD UI(OpenShift 계정 로그인)에 팀 전용 AppProject `team1`이 있고 Destination `team1`로 Application을 만들 수 있다. dev · prod용 AppProject `team1-dev` · `team1-prod`도 있다. AppProject는 모든 저장소와 네임스페이스 리소스를 허용한다 (클러스터 범위 리소스 · `ResourceQuota` · `LimitRange`만 불가). `team1` 네임스페이스에 직접 만든 Application은 동기화되지 않을 가능성이 높아 UI · CLI로 등록한다. 실제 동기화는 S2-6에서 확인 |
| ROSA에 모니터링 · LokiStack Operator가 없거나 권한이 부족 | 07 · 08 지연 | S2-1에서 먼저 확인. 없으면 팀 네임스페이스 안에 경량 Prometheus/Grafana를 직접 설치하고, 08 · 09는 빼는 것을 검토. **S2-1 결과:** UWM `ServiceMonitor`는 권한 없음 → Cluster Observability Operator `MonitoringStack`으로 `team1`에 Prometheus, Grafana는 직접 설치. LokiStack은 있고 앱 로그 조회 권한도 있어 08은 진행. Tempo가 없어 09는 제외 |
| CI(Tekton) 구축 지연 | 가산점 · M1 자동화 지연 | CD(ArgoCD)를 CI와 따로 먼저 완성. BuildConfig로 빌드하고 `values` 태그를 직접 커밋해도 GitOps 배포는 성립 |
| dev / prod 네임스페이스를 따로 만들 수 없음 | 환경 분리 불가 | 한 네임스페이스에 Helm 릴리스 이름으로 나누거나 dev만 운영. **S2-1 결과 · 해소:** 새 프로젝트에 Argo CD `managed-by` 라벨을 붙일 권한이 없어 조교에게 요청했고, 2026-11-30 `team1-dev` · `team1-prod`가 만들어졌다 (라벨 · 그룹 권한 · Argo CD 컨트롤러 권한 확인). Argo CD AppProject `team1-dev` · `team1-prod`도 추가됨 |
| `api` HPA 확장 시 PostgreSQL 커넥션 고갈 | 확장했는데 오히려 DB 장애 | HikariCP 풀 10개 × 최대 8파드 = 80개로 기본 `max_connections`(100) 이내 유지. **#36 결과:** dev 한도 100 (관리자 예약 3 → 앱 97). 파드마다 정확히 10개를 잡고, 롤링 배포 중에도 종료 중인 파드가 새 파드보다 먼저 반납해 `(파드 수 + 1) × 10`을 넘지 않는다 → 8파드에서 배포해도 최대 90개. Grafana에서 `hikaricp_connections_*`로 관찰 |
| 공유 클러스터 할당량 | 부하 테스트 · HPA 확장 제한 | `ResourceQuota` 확인, 부하 상한, 시연 시간 조율. **S2-1 결과:** `team1`에 `ResourceQuota` · `LimitRange` 없음. 노드는 다른 팀과 같이 쓰므로 부하 상한과 시연 시간 조율은 유지 |
| 부하 테스트가 다른 팀에 영향 | 수업 클러스터 전체 성능 저하 | k6 가상 학생 수 · 시간 상한, 공용 Router 우회 |
| `vision` 모델 메모리 · 로딩 시간 | OOM, 콜드 스타트 | 경량 YuNet ONNX 내장, `startupProbe`, nginx `limit_req` · `64KB` 제한 |
| 서버 비전으로 프레임이 서버를 거침 | 개인정보 신뢰 | 320×240 저해상도, 메모리 판정 후 즉시 폐기, 사용자 안내 |
| k6 이미지가 Docker Hub에 있음 | 다운로드 횟수 제한으로 pull 실패 | 팀 레지스트리에 복사해서 사용 |
| 3주라는 기간 | 범위 초과 | P1 → P2 순서로 진행. 10 · 졸음 · WebRTC는 여유가 있을 때만 |

---

## 13. 결정 사항 및 남은 결정

| 항목 | 상태 | 결정 / 선택지 | 비고 |
| --- | --- | --- | --- |
| 팀명 · PO · 진행자 | 일부 확정 | 팀명: 말해보카 / PO · 진행자 기입 필요 | — |
| CD 방식 | **확정** | ArgoCD(OpenShift GitOps) 기반 GitOps | 과제 필수 요건 (2026-11-30 공지) |
| CI 도구 · 레지스트리 | **확정** | Tekton(OpenShift Pipelines) + 내부 레지스트리 | 공지로 ROSA에서 OpenShift Pipelines를 쓸 수 있음이 확인됨. 클러스터 안에서 빌드하므로 arm64 맥 → amd64 노드 문제와 외부 레지스트리 시크릿이 없다. S2-1(2026-11-30)에서 Pipelines 1.24.4, `Pipeline` · `PipelineRun` · Pipelines as Code 권한, 공용 `buildah` Task 확인. 내부 레지스트리는 외부 주소가 없어 클러스터 밖 CI로는 이미지를 올릴 수 없다. 고른 이유는 [ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md) 6장 |
| prod 반영 방식 | 결정 중 | Sprint 2는 승격 PR, Sprint 3에 스모크 테스트 통과 시 자동 | Sprint 3 시작 |
| dev · prod 분리 방식 | **확정** | 별도 프로젝트 `team1-dev` · `team1-prod`. `team1`은 이미지 빌드 · CI용 | 2026-11-30 조교가 구성 (`managed-by` 라벨, 그룹 `team1` 권한). Argo CD AppProject `team1-dev` · `team1-prod` 추가. 두 방식 비교는 [ROSA_ENV_CHECK.md](ROSA_ENV_CHECK.md) 5장 |
| 모니터링 수집 경로 | **확정** (2026-12-02, #38) | **Cluster Observability Operator `MonitoringStack`** (`team1`) / 팀 네임스페이스에 Prometheus 직접 설치 | `team1`에 띄워 dev · prod를 수집. 저장소는 컨테이너 안(Prometheus `emptyDir`, Grafana 내장 SQLite). 플랫폼 메트릭은 Grafana가 클러스터 모니터링 `thanos-querier`에서 읽는다 |
| P3 확장 (졸음 · WebRTC) | 보류 | Sprint 3 핵심(M1~M6) 완료 후 여유가 있으면 진행 | Sprint 3 중간 |
