# 모니터링 (Prometheus · Grafana · 알림)

`team1`에 Prometheus, Alertmanager, Grafana를 띄워 `team1-dev` · `team1-prod`의 `api` · `vision`을 관측한다 (#38, TODO 4.2, PRD `S3-4`).

- UWM `ServiceMonitor`(`monitoring.coreos.com`)는 팀 계정으로 만들 수 없어서 Cluster Observability Operator(COO)의 `MonitoringStack` · `ServiceMonitor`(`monitoring.rhobs`)를 쓴다 (S2-1).
- 저장소는 모두 컨테이너 안이다. Prometheus는 `emptyDir`(72시간 또는 1GB), Grafana는 내장 SQLite다. 파드가 다시 뜨면 메트릭 이력과 Grafana UI에서 바꾼 내용은 사라진다. 측정 결과는 끝날 때마다 문서로 옮긴다.
- 데이터소스 · 대시보드는 ConfigMap으로 이 디렉토리에서 관리한다. 파드가 다시 떠도 그대로 복구된다.
- Argo CD가 아니라 `oc apply`로 적용한다. `team1`은 dev · prod AppProject의 배포 대상이 아니다.

## 구성

```mermaid
flowchart LR
    subgraph APP["team1-dev · team1-prod"]
        API["api :8081/actuator/prometheus"]
        VIS["vision :8000/metrics"]
    end
    subgraph MON["team1"]
        PROM["Prometheus<br/>(MonitoringStack)"]
        AM["Alertmanager"]
        GF["Grafana"]
    end
    TQ["클러스터 모니터링<br/>thanos-querier :9092"]
    PROM -->|"15초마다 수집<br/>(ServiceMonitor)"| API
    PROM --> VIS
    PROM -->|"5xx 1% 초과 30초 · api 파드 2분 다운"| AM
    AM -->|"Gmail SMTP"| MAIL["알림 메일"]
    GF -->|"앱 메트릭"| PROM
    GF -->|"파드 · HPA · CPU"| TQ
    GF -->|"알림 목록 · 무음"| AM
```

| 파일 | 만드는 것 | 역할 |
|---|---|---|
| `monitoringstack.yaml` | MonitoringStack `studypals` | Prometheus 1개 · Alertmanager 1개, 15초 수집, `monitoring.studypals/stack: studypals` 라벨이 붙은 ServiceMonitor · PrometheusRule만 읽는다 |
| `prometheus-rbac.yaml` | Role · RoleBinding (`team1-dev` · `team1-prod`) | Prometheus가 두 네임스페이스의 Service · Endpoints · Pod를 읽는 권한 (읽기 전용) |
| `servicemonitors.yaml` | ServiceMonitor `studyroom-api` · `studyroom-vision` | `team1`에 두고 `namespaceSelector`로 dev · prod를 고른다. 시계열의 `namespace` 라벨로 환경을 구분한다. 수집 대상을 더하면 차트 NetworkPolicy에서도 그 포트를 Prometheus에 연다 (#98, 차트 테스트가 확인) |
| `prometheusrule.yaml` | PrometheusRule `studypals-alerts` | `StudypalsApiHigh5xxRate`: api 5xx 비율 1% 초과가 30초 이어지면 알림 (M6). `StudypalsApiTargetDown`: api 파드가 2분 넘게 수집되지 않으면 알림 (새 버전이 뜨지 못하는 배포, #135) |
| `alertmanager-email.yaml.example` | AlertmanagerConfig `studypals-email` | 알림 메일 설정 예시. 실제 주소를 채운 복사본은 커밋하지 않는다 |
| `grafana-platform-rbac.yaml` | ServiceAccount · 토큰 Secret · RoleBinding(`view` · 로그 읽기) | Grafana가 플랫폼 메트릭과 앱 로그를 읽는 전용 계정. dev · prod 읽기 전용 (`view`, `cluster-logging-application-view`) |
| `grafana.yaml` | ImageStream · ConfigMap · Deployment · Service · Route | Grafana 13.3.2, 데이터소스 5개(Prometheus · Alertmanager · OpenShift dev/prod · Loki) |
| `dashboards/` | ConfigMap `studypals-grafana-dashboards` | 대시보드 JSON 3개: "studypals 서비스 현황" · "studypals 채팅 · 웹소켓" · "studypals 로그 (에러 · 느린 요청)" (`oc apply -k`) |

## 처음 설치

순서대로 한 번만 실행한다. 권한은 `team1` · `team1-dev` · `team1-prod` admin이면 된다.

```bash
# 1. Prometheus · Alertmanager
oc -n team1 apply -f k8s/monitoring/monitoringstack.yaml
# 2. 수집 대상과 권한
oc apply -f k8s/monitoring/prometheus-rbac.yaml
oc -n team1 apply -f k8s/monitoring/servicemonitors.yaml
# 3. 알림 규칙
oc -n team1 apply -f k8s/monitoring/prometheusrule.yaml
# 4. Grafana 관리자 계정 (저장소에 두지 않는다)
oc -n team1 create secret generic studypals-grafana-admin \
  --from-literal=GF_SECURITY_ADMIN_USER=admin \
  --from-literal=GF_SECURITY_ADMIN_PASSWORD="$(openssl rand -base64 18)"
# 5. Grafana
oc apply -f k8s/monitoring/grafana-platform-rbac.yaml
oc -n team1 apply -k k8s/monitoring/dashboards
oc -n team1 apply -f k8s/monitoring/grafana.yaml
# 6. 알림 메일: alertmanager-email.yaml.example 머리말의 순서대로 (앱 비밀번호 Secret → 복사본 적용)
```

## 사용

- **Grafana 주소:** `oc -n team1 get route studypals-grafana -o jsonpath='https://{.spec.host}'` (공개 저장소라 주소는 문서에 적지 않는다)
- **로그인:** `oc -n team1 extract secret/studypals-grafana-admin --to=-`. 팀이 admin 계정 하나를 같이 쓴다. 비밀번호는 팀 DM 같은 비공개 경로로만 공유한다
- **비밀번호 바꾸기:**
  ```bash
  oc -n team1 create secret generic studypals-grafana-admin \
    --from-literal=GF_SECURITY_ADMIN_USER=admin \
    --from-literal=GF_SECURITY_ADMIN_PASSWORD="$(openssl rand -base64 18)" \
    --dry-run=client -o yaml | oc -n team1 apply -f -
  oc -n team1 rollout restart deploy/studypals-grafana
  ```
- **대시보드:** Dashboards → `studypals` → "studypals 서비스 현황". 위쪽 "환경"에서 `team1-prod` / `team1-dev`를 고르면 앱 메트릭과 플랫폼 메트릭이 같이 바뀐다
- **채팅 · 웹소켓 대시보드:** Dashboards → `studypals` → "studypals 채팅 · 웹소켓". 연결 · 메시지 · 네트워크 · 메모리 패널. 채팅 전달 방식 전환 스위치(`config:chat:transport`)를 바꿔 같은 부하에서 폴링과 웹소켓을 비교한다. 웹소켓 지표는 #46이 배포된 뒤부터 값이 나온다
- **로그 대시보드:** Dashboards → `studypals` → "studypals 로그 (에러 · 느린 요청)". 위쪽 "환경"에서 네임스페이스를 고른다. 한 요청의 로그는 줄을 펼쳐 `trace_id`를 복사해 변수 `trace_id`에 넣으면 api · vision 로그가 시간순으로 모인다. 로그가 안 나오면 변수 "네임스페이스 라벨" · "파드 라벨"을 `k8s_namespace_name` · `k8s_pod_name`으로 바꿔 본다 (로그 수집 설정에 따라 라벨 이름이 다르다)
- **알림 확인 · 무음:** Grafana Alerting → Alert groups / Silences에서 데이터소스 `Alertmanager`를 고른다. 부하 테스트나 일부러 에러를 내는 시연 전에는 무음을 걸어 둔다

## 대시보드 패널

| 줄 | 패널 | 출처 |
|---|---|---|
| 요약 | 동시 접속자(추정), RPS, 하트비트 p95(M5), 5xx 에러율(M3), api · vision 파드 수 | Prometheus |
| 트래픽 · 지연 · 에러 | 동시 접속자 추이, 경로별 RPS 상위 8개, 하트비트 p50 · p95 · 최대, 5xx 비율 · 상태 코드별 건수 | Prometheus |
| 파드 · HPA · 리소스 | HPA 레플리카(현재 · 목표 · 최대), HPA CPU 사용률(현재 · 목표), Deployment 가용 파드 수, 파드별 CPU · 메모리, Redis CPU | 클러스터 모니터링 |
| 커넥션 | HikariCP 커넥션(사용 중 · 유휴 · 대기 · 최대), Redis 명령 평균 응답 시간(api 기준) | Prometheus |
| vision | 감지 요청(결과별), 감지 응답 시간 p50 · p95 | Prometheus |

- **동시 접속자는 추정값이다.** 성공한 하트비트의 초당 건수 × 3(하트비트 간격 3초)이다. TODO의 "최근 20초 내 하트비트 인원"과 정확히 같지는 않다.
- **하트비트 p95**는 api가 `http.server.requests` 히스토그램을 내보내야 나온다 (`application.yml`, #38). 이 설정이 들어간 api 이미지가 배포된 뒤부터 값이 생긴다.
- **Redis 연결 수는 보지 않는다.** Redis 자체 메트릭(`redis_exporter`)이 없다. 필요하면 차트에 사이드카를 붙이는 별도 작업으로 한다.
- **대시보드 고치기:** Grafana UI에서 고친 내용은 저장되지 않는다(`allowUiUpdates: false`). `dashboards/studypals-overview.json`을 고치고 `oc -n team1 apply -k k8s/monitoring/dashboards`로 적용하면 30초 안에 반영된다.

### 채팅 · 웹소켓 대시보드 (#48)

| 줄 | 패널 | 출처 |
|---|---|---|
| 요약 | 웹소켓 연결 수, 채팅 전송, 웹소켓 메시지, 비정상 끊김, 핸드셰이크 거절, api 힙 사용 | Prometheus |
| 연결 | 연결 수(파드별), 열림 · 닫힘(사유별), 연결 유지 시간, 핸드셰이크 거절(사유별) | Prometheus |
| 메시지 | 채팅 전송(전달 방식 · 결과별), 채팅 전달(전달 방식별), 웹소켓 메시지(방향 · 종류별), 메시지 평균 크기 | Prometheus |
| 네트워크 | 웹소켓 송수신 바이트(앱 기준), api · web 파드 네트워크 | Prometheus · 클러스터 모니터링 |
| 메모리 · 스레드 | api 파드별 메모리, JVM 힙 사용과 연결 수(연결 수는 오른쪽 축), api JVM 스레드 | 클러스터 모니터링 · Prometheus |

- 지표 이름과 태그는 [docs/TODO.md](../../docs/TODO.md) 2.3에 있다. `transport` 태그(`http` · `websocket`)로 폴링과 웹소켓을 같은 패널에서 비교한다.
- 파드 네트워크는 컨테이너 네트워크 지표(`container_network_*`)를 쓴다. 클러스터에서 값이 나오는지는 적용 후 확인한다.

### 로그 대시보드 (#48)

| 줄 | 패널 | 출처 |
|---|---|---|
| 요약 | api 5xx, 느린 요청(500ms 초과), ERROR 로그, vision 5xx · 느린 요청 건수 (선택한 시간 범위) | Loki |
| 추이 | api 5xx · 느린 요청 건수(분당) | Loki |
| 로그 | api 5xx, 느린 요청, ERROR 레벨, vision 5xx · 느린 요청 | Loki |
| 한 요청 따라가기 | `trace_id`로 api · vision 로그 모아 보기 | Loki |

## 플랫폼 메트릭 연결 방식

파드 수 · HPA · 컨테이너 CPU/메모리는 클러스터 모니터링이 모으는 플랫폼 메트릭이라 우리 Prometheus에는 없다. Grafana가 클러스터 모니터링의 `thanos-querier` 네임스페이스 조회 포트(`:9092`)에 직접 질의한다.

- 이 포트는 `namespace` 쿼리 파라미터를 받고, 그 네임스페이스에 `view` 권한이 있는 토큰만 통과시킨다. 그래서 데이터소스를 dev · prod 두 개로 나눴다 (`OpenShift (dev)` · `OpenShift (prod)`).
- 토큰은 Grafana 전용 ServiceAccount `studypals-grafana-platform`의 만료 없는 토큰이다. 권한은 dev · prod `view`뿐이다. 필요 없어지면 `oc -n team1 delete secret studypals-grafana-platform-token`으로 바로 무효가 된다.
- TLS는 OpenShift가 네임스페이스마다 넣어 주는 서비스 CA(`openshift-service-ca.crt`)로 검증한다.
- 대시보드 변수 `env`는 표시값(text)이 네임스페이스, 실제 값(value)이 플랫폼 데이터소스 uid다. 앱 쿼리는 `${env:text}`, 플랫폼 패널의 데이터소스는 `${env}`를 쓴다.

## 로그(Loki) 연결 방식

앱 로그는 OpenShift Logging의 LokiStack이 모은다. Grafana가 그 게이트웨이(`logging-loki-gateway-http.openshift-logging.svc:8080`)의 `application` 테넌트에 직접 질의한다.

- 토큰은 플랫폼 메트릭과 같은 ServiceAccount(`studypals-grafana-platform`)를 쓴다. 그 계정에 dev · prod `cluster-logging-application-view`를 더해서 해당 네임스페이스의 앱 로그만 읽는다 (읽기 전용).
- TLS는 서비스 CA로 검증한다. 데이터소스는 하나이고, 네임스페이스는 쿼리의 라벨로 고른다.
- 게이트웨이 접속은 `team1`의 임시 파드에서 확인했다(2026-12-06, HTTP 200). Grafana 적용 뒤 Explore에서 `{kubernetes_namespace_name="team1-dev"}`로 `team1-dev` 로그가 읽히는 것을 확인했다. 쓸 수 있는 라벨은 `kubernetes_namespace_name` · `kubernetes_pod_name` · `kubernetes_container_name`(`k8s_*` 이름도 같이 있다) · `log_type`이다.
- **로그 형식:** OpenShift Logging은 앱이 찍은 JSON 한 줄을 `message` **문자열** 안에 넣어 저장한다 (`{"kubernetes":{...},"level":"info","message":"{\"status\":200,...}"}`). 그래서 `| json | status >= 500`만으로는 앱 필드(`status` · `latency_ms` · `trace_id`)가 안 읽힌다. 대시보드는 먼저 `message`를 꺼내 줄로 바꾼 뒤 한 번 더 읽는다: `| json app="message" | line_format "{{.app}}" | json | __error__="" | json app_level="level", app_message="message"`. JSON이 아닌 줄(redis 등)은 `__error__`로 걸러 낸다.
- **쿼리 접두사는 하나로 통일했다.** 대시보드의 로그 쿼리 11개가 모두 위 접두사를 쓴다. 로그 형식이 바뀌면 `studypals-logs.json`에서 이 접두사를 일괄 교체한다(개수 확인: `grep -o 'json app=' k8s/monitoring/dashboards/studypals-logs.json | wc -l`). 앱의 `level` · `message`는 로그 시스템의 라벨과 이름이 겹치면 Loki가 `level_extracted` 같은 이름으로 바꿔 버려서 필터가 어긋나므로, 접두사 끝에서 `app_level` · `app_message`로 따로 꺼내 쓴다. 로그 패널의 한 줄은 `line_format`으로 `GET /api/rooms → 500 · 40ms · trace ...`처럼 줄여 보이고, ERROR 로그는 `stack_trace`가 있으면 아래에 함께 보인다.
- **라벨 필터에 `or`를 쓰지 않는다.** 이 클러스터의 로그 게이트웨이를 거치면 `| status >= 500 or latency_ms > 500`이 조건과 상관없이 모든 줄을 통과시킨다 (2026-12-17 확인: 12/10 dev api 접근 로그 192줄이 모두 잡힘, 실제 5xx 84 · 느린 요청 4). 괄호로 묶으면 게이트웨이가 쿼리를 읽지 못해 `permission to access this tenant`로 실패한다. 두 조건 중 하나라도 맞는 줄은 `label_format`으로 표시를 붙여 고른다: `` | label_format bad=`{{ if or (ge (int .status) 500) (gt (int .latency_ms) 500) }}1{{ else }}0{{ end }}` | bad = "1" `` (vision 5xx · 느린 요청 패널). 조건을 모두 만족해야 하면 `| status >= 500 | latency_ms > 500`처럼 이어 쓰면 된다.
- **Save & test가 실패하는 것은 정상이다.** 데이터소스 설정 화면의 "Save & test"는 `You don't have permission to access this tenant`로 실패한다. 상태 확인이 네임스페이스를 지정하지 않는 요청을 보내는데, 로그 읽기 권한(`cluster-logging-application-view`)이 `team1-dev` · `team1-prod` 네임스페이스 안으로만 한정되어 있어서다. 네임스페이스 라벨이 있는 실제 쿼리(대시보드 · Explore)는 정상이다. Builder의 라벨 목록 · Label browser도 같은 이유로 비어 있을 수 있어서 Explore에서는 Code 모드로 쿼리를 직접 쓴다.
- 이미 설치한 환경에 이 변경을 적용하는 순서 (데이터소스는 Grafana 파드가 다시 떠야 읽는다):
  ```bash
  oc apply -f k8s/monitoring/grafana-platform-rbac.yaml
  oc -n team1 apply -f k8s/monitoring/grafana.yaml
  oc -n team1 apply -k k8s/monitoring/dashboards
  oc -n team1 rollout restart deploy/studypals-grafana
  ```

## 알림 (M6)

- 규칙 `StudypalsApiHigh5xxRate`: `team1-dev` · `team1-prod` 중 한 곳이라도 api 5xx 비율이 최근 1분 기준 1%를 넘는 상태가 30초 이어지면 발생한다.
- 1분 목표 계산: 수집 15초 + 규칙 평가 15초 간격(기본 30초에서 줄임) + `for` 30초 + Alertmanager `groupWait` 10초.
- 메일은 Gmail SMTP(`smtp.gmail.com:587`)와 앱 비밀번호로 보낸다. 앱 비밀번호는 Secret `studypals-alertmanager-smtp`에 있다.
- 기본 메일의 "View in Alertmanager" 링크는 클러스터 안 주소라 열리지 않는다. COO `MonitoringStack`에는 외부 주소 설정이 없어서 메일 본문을 직접 만들고 Grafana 링크(알림 목록 · 대시보드 · 무음)를 넣었다. Alertmanager는 로그인이 없어서 Route로 열지 않는다.
- 2026-12-02 테스트 알림: Alertmanager 발송(19:56:07 KST) 후 같은 분 안에 메일 도착. 5xx 발생부터 메일 도착까지 전체 구간은 k6 부하 테스트 때 잰다 (TODO 6).

## 리소스 (2026-12-02, 트래픽 거의 없음)

| 파드 | request | 사용량 |
|---|---|---|
| `prometheus-studypals-0` (사이드카 포함) | CPU 160m · 메모리 434Mi | CPU 5m · 메모리 90Mi |
| `alertmanager-studypals-0` | CPU 60m · 메모리 178Mi | CPU 1m · 메모리 23Mi |
| `studypals-grafana` | CPU 50m · 메모리 128Mi (한도 512Mi) | 시작 직후 메모리 278Mi |

부하 테스트 때 다시 확인한다.
