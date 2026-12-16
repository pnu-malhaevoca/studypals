# ROSA 환경 확인 결과 (`S2-1`)

확인일 2026-11-30 · 확인 계정 `team12` · 관련 이슈 #9

- 조회 명령(`get` · `describe` · `auth can-i` · `api-resources`)만 실행했고 클러스터에 새로 만든 리소스는 없다.
- 공개 저장소라 클러스터 API 주소와 Argo CD 주소는 적지 않는다.
  - API 주소: 웹 콘솔 우측 상단 사용자 이름 → **Copy login command**
  - Argo CD: 웹 콘솔 우측 상단 점 9개 메뉴 → **Cluster Argo CD**
- 로그인 토큰(`sha256~...`)은 비밀번호와 동일하므로 채팅 · 문서 · 커밋에 남기지 않는다.

## 1. 한눈에 보기

| 항목 | 결과 | 비고 / 영향 |
| --- | --- | --- |
| 계정 · 네임스페이스 | `team11`~`team14`가 그룹 `team1` 소속이며, 그룹이 `team1` · `team1-dev` · `team1-prod` 네임스페이스 `admin` | 4명이 네임스페이스 3개를 같은 권한으로 공유. `team1`은 빌드 · CI용, `team1-dev` · `team1-prod`는 배포용 |
| 할당량 | `ResourceQuota` · `LimitRange` 없음 | `api` HPA 8파드까지 할당량 제약 없음. 공용 노드이므로 부하 상한은 자체 준수 |
| 앱 배포 권한 | Deployment · Service · Route · PVC · HPA · PDB · Job · NetworkPolicy · Role · RoleBinding · SA 토큰 · 파드 삭제 모두 가능 | 관리자 대시보드 SA 권한, NetworkPolicy(10) 모두 적용 가능 |
| 이미지 빌드 | BuildConfig · Docker 전략 빌드(`builds/docker`) 가능 | 기존 `k8s/buildconfig.yaml` 그대로 사용 가능 |
| ArgoCD (필수) | OpenShift GitOps 1.22.4. `team1` · `team1-dev` · `team1-prod`에 `managed-by: openshift-gitops` 라벨 및 Argo CD 컨트롤러 권한 있음. `team1` 내 Application 생성 가능, `openshift-gitops`에는 불가 | 클러스터 Argo CD로 세 네임스페이스 모두 배포 가능. Argo CD UI에 OpenShift 계정 로그인 시 팀 전용 AppProject는 `team1` · `team1-dev` · `team1-prod` 세 개다 (2026-11-30 조교 추가). dev Application은 `team1-dev`, prod는 `team1-prod` 프로젝트로 만든다. 모든 저장소(`*`)와 네임스페이스 리소스 허용 (클러스터 범위 리소스 · `ResourceQuota` · `LimitRange`만 제외). `team1`에 직접 만든 Application은 동기화 안 될 가능성이 커서 **UI · CLI로 생성한다** |
| dev · prod 분리 | 조교가 `team1-dev` · `team1-prod`를 만들어 줌 (2026-11-30). `managed-by` 라벨, 그룹 `team1` 권한, Argo CD 컨트롤러 권한, `pipeline` SA 모두 `team1`과 같음. Argo CD AppProject `team1-dev` · `team1-prod`도 추가됨 | **dev · prod는 네임스페이스로 분리 확정.** `team1`은 이미지 빌드 · CI용 (비교는 5장) |
| CI | OpenShift Pipelines 1.24.4. `pipeline` SA, 공용 Task(`buildah`, `git-clone`, `git-cli`, `helm-upgrade-from-source`, `argocd-task-sync-and-wait` 등), Pipelines as Code `Repository` 생성 가능 | CI 도구는 Tekton으로 확정 (6장) |
| 레지스트리 | 내부 레지스트리만 존재 (외부 노출 주소 없음) | 외부(GitHub Actions 등)에서 이미지 push 불가. 빌드는 클러스터 내부(Tekton `buildah` 또는 BuildConfig)에서 처리 |
| 모니터링 | UWM용 `ServiceMonitor`(`monitoring.coreos.com`) 권한 없음. Cluster Observability Operator 1.5.5의 `MonitoringStack` · `ServiceMonitor`(`monitoring.rhobs`) 생성 가능 | 팀 네임스페이스에 COO로 Prometheus 띄워서 수집. Grafana는 직접 배포 |
| 로깅 | OpenShift Logging 6.7.0 · Loki Operator 6.7.0 설치됨. 그룹 `team1`에 `cluster-logging-application-view` 권한 있음 (세 네임스페이스 모두) | LokiStack에서 앱 로그 조회 가능할 것으로 보임 (첫 배포 후 확인, 7장) |
| 트레이싱 | Tempo 없음 | 09 트레이싱(P3)은 제외. JSON 로그 `trace_id`는 유지 |
| 스토리지 | `gp3-csi`(기본) · `gp2-csi`, EBS(단일 노드 마운트), `WaitForFirstConsumer`, 볼륨 확장 가능 | postgres · redis가 이미 `Recreate` 전략이라 문제없음 |
| 메트릭 API | `metrics.k8s.io` 있음 | HPA 동작 가능 |

## 2. 계정과 네임스페이스

- 처음에는 4개 계정 모두 `oc projects`에 `team1` 하나만 조회됐다. 2026-11-30 조교가 `team1-dev` · `team1-prod`를 추가해 지금은 세 개가 조회된다.
- `team1` RoleBinding 현황
  - 그룹 `team1`: `admin`, `cluster-logging-application-view`
  - SA `pipeline`: `edit`, `pipelines-scc-clusterrole`
  - Argo CD: `openshift-gitops-argocd-application-controller`, `openshift-gitops-argocd-server`
    - 컨트롤러 Role은 `team1`에서 사실상 admin 수준이다. Deployment · Service · Route · ConfigMap · Secret · PVC · HPA · PDB · Job · NetworkPolicy · Role · RoleBinding · BuildConfig · ImageStream · Tekton · `monitoring.rhobs`(MonitoringStack · ServiceMonitor) 전부 생성 가능해 앱 리소스를 모두 Argo CD로 배포할 수 있다
    - 팀 계정으로 못 만드는 UWM `ServiceMonitor`(`monitoring.coreos.com`)도 컨트롤러는 생성 가능
  - `system:serviceaccounts:team1`: `system:image-puller`
- 네임스페이스 라벨: `argocd.argoproj.io/managed-by: openshift-gitops`, Pod Security `baseline`(audit · warn만 적용, enforce 없음)
- SCC UID 범위: `1000850000/10000`. 컨테이너는 임의 UID로 뜬다 (S2-3에서 임의 UID 동작 확인 완료)
- 현재 세 네임스페이스 모두 비어 있음 (배포된 리소스 없음)
- `team1-dev` · `team1-prod` (조교 생성, 2026-11-30)
  - RoleBinding이 `team1`과 같다: 그룹 `team1`(`admin`, `cluster-logging-application-view`), SA `pipeline`(`edit`, `pipelines-scc-clusterrole`), Argo CD 컨트롤러 · 서버. 컨트롤러 Role 규칙도 `team1`과 같다
  - `system:image-puller`는 각자 자기 SA 그룹(`system:serviceaccounts:team1-dev` 등)에만 있다. `team1`에서 빌드한 이미지를 가져오려면 `team1`에서 권한을 따로 줘야 한다 (TODO 3.3)
  - 라벨: `managed-by: openshift-gitops`, Pod Security `baseline`. `team1`에 있는 `workshop=pnu2026` 라벨은 없다 (7장)
  - `ResourceQuota` · `LimitRange` 없음
- Kubernetes v1.35.9 (OpenShift 버전은 `clusterversions` 조회 권한이 없어 확인 못 함)

## 3. 권한 (`oc auth can-i`, 네임스페이스 `team1`)

| 결과 | 대상 |
| --- | --- |
| yes | `create` deployments, services, routes, configmaps, secrets, persistentvolumeclaims, horizontalpodautoscalers, poddisruptionbudgets, jobs, networkpolicies |
| yes | `create` serviceaccounts, roles, rolebindings, `serviceaccounts/token` |
| yes | `create` imagestreams, buildconfigs, `builds/docker` |
| yes | `delete` pods |
| yes | `create` pipelines, pipelineruns, eventlisteners, repositories(Pipelines as Code) |
| yes | `create` applications(argoproj.io) in `team1` |
| yes | `create` monitoringstacks · servicemonitors (`monitoring.rhobs`) |
| yes | `create` projectrequests (프로젝트 직접 생성) |
| yes | `update` projects/team1 (라벨 수정까지 되는지는 미확인) |
| no | `create` servicemonitors · podmonitors · prometheusrules (`monitoring.coreos.com`) |
| no | `create` applications in `openshift-gitops` |
| no | `patch` namespaces/team1 (네임스페이스 라벨 수정) |
| no | `list` routes · appprojects · argocds in `openshift-gitops`, `list` clusterversions |

`team1-dev` · `team1-prod`에서도 Deployment · Service · Route · Secret · RoleBinding · MonitoringStack · PipelineRun 생성이 모두 yes로 `team1`과 같다.

GitHub 저장소 `pnu-malhaevoca/studypals` 권한은 **admin**이다 (`gh api`). webhook · Deploy key · Ruleset 직접 설정 가능.

## 4. 설치된 Operator와 세부 확인

| Operator | 버전 |
| --- | --- |
| Red Hat OpenShift GitOps | 1.22.4 |
| Red Hat OpenShift Pipelines | 1.24.4 |
| Red Hat OpenShift Logging | 6.7.0 |
| Loki Operator | 6.7.0 |
| Cluster Observability Operator | 1.5.5 |

API 그룹: `argoproj.io`, `tekton.dev`, `triggers.tekton.dev`, `pipelinesascode.tekton.dev`, `monitoring.coreos.com`, `monitoring.rhobs`, `loki.grafana.com`, `observability.openshift.io`, `logging.openshift.io`, `metrics.k8s.io` 확인됨. `tempo.grafana.com` 없음.

### Argo CD (OpenShift GitOps)

- 로그인: 웹 콘솔 우측 상단 점 9개 메뉴 → **Cluster Argo CD** → **LOG IN VIA OPENSHIFT** (Dex `openshift` 커넥터, OpenShift 계정)
- UI Project 목록에 `team1`이 있고, **NEW APP**의 Destination 네임스페이스에 `team1` 지정 가능 (2026-11-30 확인, 실제 생성은 안 함)
- 2026-11-30 조교가 dev · prod용 AppProject `team1-dev` · `team1-prod`를 따로 만들었다. 처음에는 팀 계정에 볼 권한(Argo CD RBAC)이 빠져 있어 목록에 안 보였고, 조교가 추가한 뒤 세 프로젝트 모두 보인다 (설명은 모두 "Team 1 (team11-team14)")
- `team1` 네임스페이스에 직접 만든 Application은 동기화 안 될 가능성이 높다. 비로그인 공개 설정(`/api/v1/settings`)에 `appsInAnyNamespaceEnabled`가 빠져 있는데, 이 응답은 비활성 옵션을 생략해서 내려준다(`execEnabled` 등도 동일). 따라서 Application은 UI나 `argocd` CLI로 생성한다
- 컨트롤러 권한은 `team1` 기준 admin에 가까움 (2장)

AppProject `team1` 규칙 (Argo CD UI → Settings → Projects → `team1`, 2026-11-30)

| 항목 | 값 | 의미 |
| --- | --- | --- |
| Source repositories | `*` | 모든 저장소 사용 가능 |
| Destinations | `https://kubernetes.default.svc` / `team1` | `team1`에만 배포 가능. dev · prod는 별도 AppProject `team1-dev` · `team1-prod`로 배포한다 (아래) |
| Cluster resource allow list | 비어 있음 | 클러스터 범위 리소스(Namespace · ClusterRole · ClusterRoleBinding · CRD 등) 배포 불가 |
| Namespace resource allow list | 비어 있음 | 네임스페이스 리소스 전체 허용 |
| Namespace resource deny list | `ResourceQuota`, `LimitRange` | 이 둘만 차단. Role · RoleBinding · NetworkPolicy · ServiceMonitor 등 앱 리소스는 모두 허용 |
| 수정 권한 | 없음 | 팀 계정으로 수정 시 `permission denied: projects, update` |

AppProject `team1-dev` · `team1-prod`: 조교가 dev · prod용으로 따로 만들었다 (2026-12-01 확인). 두 프로젝트 모두 Source repositories `*`, Destinations는 `https://kubernetes.default.svc`의 같은 이름 네임스페이스 하나, Cluster resource allow list 비어 있음(클러스터 범위 리소스 불가), Namespace resource deny list `ResourceQuota` · `LimitRange`. 공개 저장소라 Repositories 등록 없이 동작한다.

### Pipelines as Code

- 버전 v0.50.3
- **클러스터에 GitHub App이 설정되어 있지 않다.** 공개 조회 가능한 ConfigMap `openshift-pipelines/pipelines-as-code-info`의 `provider`가 비어 있고, 콘솔 GitHub App 설정 메뉴도 "클러스터 정책으로 인해 액세스할 수 없음"으로 막혀 있다
- 컨트롤러 공개 주소(`controller-url`)는 존재한다. 주소는 같은 ConfigMap에서 확인한다 (공개 저장소라 여기에는 미기재)

따라서 **webhook 방식**으로 붙인다. 필요한 권한(`Repository` 생성, 저장소 admin)은 다 있다 (TODO 3.3 트리거 연결).
- `team1`에 `Repository`를 생성하고 `git_provider.secret`에 GitHub fine-grained 토큰(이 저장소 한정)과 `webhook_secret`(임의 문자열)을 넣는다. 토큰 권한은 PaC v0.50.3 문서 기준 Administration · Contents · Metadata 읽기, Commit statuses · Pull requests · Webhooks 읽기/쓰기다 (2026-12-02 연결하며 확인, [.tekton/README.md](../.tekton/README.md) 2장)
- 저장소 Settings → Webhooks에 `controller-url` 등록 (PR · push 이벤트, 동일 webhook secret). 웹 콘솔 Developer → Pipelines → Repositories → Create 화면의 webhook 설정으로도 생성 가능
- 실행 결과는 GitHub App Checks가 아니라 commit status로 올라간다. 브랜치 보호 필수 체크에는 해당 status 이름을 넣는다
- 토큰은 발급자 계정에 귀속되며 만료일이 있으므로 발급자와 만료일을 TODO 3.3에 기록해 둔다

### Jenkins

Operator와 기동 중인 서버는 없다. `openshift` 네임스페이스에 템플릿 `jenkins-ephemeral` · `jenkins-persistent`(각각 `-monitored` 포함)와 이미지스트림 `jenkins`(`jenkins-rhel8:v4.13.0`) · `jenkins-agent-base`가 있어 `team1`에 직접 띄울 수는 있다. `jenkins-persistent` 기본 사양은 메모리 1Gi, PVC 1Gi, OpenShift 계정 로그인(OAuth)이며 `DeploymentConfig` · Route · ServiceAccount · RoleBinding을 생성한다.

## 5. 계획에 주는 영향

- **ArgoCD:** Application은 Argo CD UI나 `argocd` CLI로 로그인해 만든다 (`openshift-gitops` 쪽에 저장됨). dev는 AppProject `team1-dev` · 대상 네임스페이스 `team1-dev`, prod는 AppProject `team1-prod` · 대상 네임스페이스 `team1-prod`로 만든다. Application YAML은 기록용으로 저장소에 남기고 `argocd app create -f`로 등록한다. 실제 생성·동기화는 첫 dev 배포(S2-6)에서 검증한다.
- **Helm 차트:** AppProject 제약상 클러스터 범위 리소스(Namespace · ClusterRole 등)와 `ResourceQuota` · `LimitRange`는 차트에서 뺀다. 포함 시 Argo CD 동기화가 거부된다.
- **dev · prod:** `team1-dev` · `team1-prod`로 나눈다 (확정, 2026-11-30 조교 구성). `team1`은 이미지 빌드(BuildConfig · Tekton)와 CI(Pipelines as Code `Repository`)용으로 쓴다. 그래서 dev · prod는 `team1`의 이미지를 전체 레지스트리 경로로 참조하고, `team1`에서 두 네임스페이스에 `system:image-puller`를 준다. `studyroom-secret`은 두 네임스페이스에 같은 이름으로 따로 만든다 (TODO 3.1 · 3.3).
- **CI:** Tekton(OpenShift Pipelines) + 내부 레지스트리로 확정한다 (6장 참고). 이미지 빌드는 클러스터 안에서 돌린다.
  - PR 테스트만 GitHub Actions에서 돌리는 건 가능하다 (이미지 push가 없으므로)
  - `api` 통합 테스트는 Testcontainers라 Docker가 필요하다. Tekton에서 돌리려면 postgres · redis sidecar가 있어야 한다 (#8)
- **모니터링:** COO `MonitoringStack`으로 Prometheus를 띄운다 (2026-12-02 `team1`에 두고 dev · prod를 수집하기로 확정, [k8s/monitoring](../k8s/monitoring/README.md)). 수집 대상은 `ServiceMonitor`(`monitoring.rhobs/v1`)로 `api` `:8081/actuator/prometheus`, `vision` `:8000/metrics`이며, Grafana는 직접 배포한다.
- **로깅:** 계획대로 LokiStack을 사용한다. `api` · `vision` JSON 로그(#4)를 `| json`으로 필터링한다.
- **트레이싱:** Tempo가 없어 09 항목은 범위에서 제외한다.

### dev · prod 분리 방식 비교 (A로 확정)

| | A. 추가 프로젝트 (예: `team1-dev`, `team1-prod`) | B. `team1` 하나에 Helm 릴리스 2개 |
| --- | --- | --- |
| 나누는 방식 | 네임스페이스로 분리. 같은 매니페스트를 그대로 두 번 배포 | 같은 네임스페이스 안에서 이름과 라벨로만 구분 |
| 조교 도움 | 필요 (아래 두 가지) | 필요 없음 |
| 차트 작업량 | 적음. 이름이 겹치지 않음 | 많음. 모든 리소스 이름과 연결 주소를 릴리스마다 분리 |
| 실수했을 때 | dev가 망가져도 prod는 영향 없음 | 라벨 하나만 빠져도 dev와 prod가 섞임 |
| 시연 | "dev 배포 → 확인 → prod 승격"이 화면에서 분명히 나뉨 | 한 네임스페이스에 섞여 보여서 대시보드가 릴리스별로 걸러 보여 줘야 함 |
| 이미지 참조 | `team1`에서 빌드한 이미지를 전체 레지스트리 경로로 참조하고 `system:image-puller` 권한 필요 | 같은 네임스페이스라 지금처럼 짧은 이름 사용 가능 |
| Secret | 네임스페이스마다 같은 이름(`studyroom-secret`)으로 따로 생성 | 이름이 겹쳐서 릴리스마다 다른 이름으로 만들고 차트가 참조 |

B에서 섞이는 곳 (현재 `k8s/` 기준)
- Service selector가 `app: studyroom`, `component: <이름>`뿐이라, dev용 `studyroom-api` Service가 prod의 api 파드까지 고른다. 모든 Service와 Deployment에 릴리스 라벨(예: `app.kubernetes.io/instance`)을 넣어야 한다
- 이름이 고정돼 있다: ConfigMap `studyroom-config`, PVC `studyroom-postgres-data` · `studyroom-redis-data`, Route `studyroom`, `web/nginx/upstream.conf`의 `studyroom-api:8080`, `web/nginx/api-proxy.conf`의 `studyroom-vision:8000`, `k8s/app-configmap.yaml`의 `studyroom-postgres` · `studyroom-redis`
- 특히 nginx 설정은 `web/Containerfile`이 이미지 안에 복사한다. dev와 prod가 같은 이미지(같은 태그 승격)를 쓰므로, 차트가 ConfigMap으로 `upstream.conf` · `api-proxy.conf`를 덮어써서 릴리스마다 다른 주소를 넣어야 한다
- postgres · redis와 PVC도 릴리스마다 따로 둬야 dev 데이터가 prod에 섞이지 않는다
- 관리자 대시보드의 [방 죽이기] 같은 버튼이 의도한 릴리스의 파드만 고르도록 라벨로 걸러야 한다

A에 필요했던 두 가지 (둘 다 팀 계정으로는 할 수 없어 조교에게 요청했고, 2026-11-30 모두 구성됐다)
- **`argocd.argoproj.io/managed-by` 라벨 (쿠버네티스 쪽):** 이 라벨이 붙으면 GitOps Operator가 그 네임스페이스에 Argo CD 컨트롤러 권한(`team1`에 있는 Role)을 만든다. 없으면 Argo CD가 리소스를 실제로 만들 수 없다
- **Argo CD 쪽 배포 허용 (AppProject):** Argo CD 자체 규칙에서 그 네임스페이스로 배포를 허용해야 한다. AppProject `team1`은 `team1`만 허용해서, 조교가 dev · prod용 AppProject `team1-dev` · `team1-prod`를 따로 만들었다

결론: A로 확정했다 (2026-11-30 조교가 `team1-dev` · `team1-prod` 구성). 위 "B에서 섞이는 곳"은 A를 고른 이유로 남겨 둔다.

## 6. CI 도구로 Tekton을 고른 이유

PRD 13장에서 S2-1 권한 확인 후 CI 도구를 확정하기로 했고, 이번 점검 결과에 따라 Tekton(OpenShift Pipelines)으로 정한다. 비교 후보는 Tekton, GitHub Actions + `quay.io`, Jenkins 세 가지였다.

**가산점 및 운영 편의**
- 가산점 요건("소스 빌드 또는 컨테이너 이미지 생성에 CI 활용")을 클러스터 내 `buildah` 빌드로 충족한다.
- 공지에서도 "ROSA에서 쓸 수 있다"고 명시한 도구다 (Jenkins는 "사용 가능" 수준으로만 언급). Operator로 관리되고 `team1`에 `pipeline` SA까지 준비되어 있어 별도 CI 서버 운영 부담이 없고, 문제 시 조교 지원 받기도 수월하다.
- OpenShift 콘솔에서 PipelineRun 단계와 로그를 바로 확인할 수 있어 Showcase에서 "머지 → 빌드 → ArgoCD 반영" 흐름을 한 화면으로 시연할 수 있다.

**기존 작업과의 연계**
- 관리자 대시보드 [배포] 버튼(PRD 7.4)은 PipelineRun 리소스 하나를 생성하는 구조인데, 대시보드 SA에 Role · RoleBinding으로 권한 부여가 가능함을 확인했다.
- PipelineRun에 시작 · 완료 시각이 기록되어 대시보드가 쿠버네티스 API만으로 M1(배포 리드타임)을 계산할 수 있다.
- 공용 Task(`git-cli`, `argocd-task-sync-and-wait`)로 `values-dev.yaml` 태그 커밋과 ArgoCD 동기화 대기를 바로 연결할 수 있다.
- 파이프라인 정의도 YAML로 Git에 두고 PR 리뷰가 가능하다 (Pipelines as Code는 PR 브랜치의 `.tekton/` 폴더를 읽음).
- 빌드 · 레지스트리 · ArgoCD가 모두 같은 클러스터 안에 있어 외부 레지스트리 계정이나 push 토큰을 GitHub에 관리할 필요가 없다.

**다른 후보의 한계**

| 후보 | 문제 |
| --- | --- |
| GitHub Actions + `quay.io` | 내부 레지스트리 외부 주소가 없어 GitHub Actions에서 직접 push할 수 없다. `quay.io` 계정을 만들고 push 시크릿(GitHub)과 pull 시크릿(클러스터)을 이중으로 관리해야 한다 |
| Jenkins | 떠 있는 Jenkins 서버가 없어 `openshift` 네임스페이스 템플릿(`jenkins-persistent` 등)으로 `team1`에 직접 올려야 한다 (4장). 템플릿 이미지가 2023년 버전(`jenkins-rhel8:v4.13.0`)이고 deprecated된 `DeploymentConfig` 기반이다. 상시 기동으로 메모리 1Gi · PVC 1Gi를 계속 점유하며 플러그인 · 보안 패치도 직접 챙겨야 한다. OpenShift 역시 Jenkins Pipeline 빌드 전략을 deprecated 처리하고 OpenShift Pipelines를 권장한다 |

**리스크 및 대안**
- CI는 가산점 항목이고 CD(ArgoCD)는 CI 없이도 동작하도록 설계돼 있어(PRD 7.2) Tekton에 문제가 생겨도 필수 요건에는 영향이 없다.
- 클러스터 GitHub App이 없지만 Pipelines as Code를 webhook으로 연결할 수 있고(4장), 이마저 안 되면 Tekton Triggers(`EventListener` + Route)로 받으면 된다. 두 리소스 모두 생성 권한을 확인했다.
- 할당량이 없어 빌드 파드가 쿼터에 막힐 걱정도 없다.

**트레이드오프**
- YAML 작성량이 많고 초기 트러블슈팅이 Jenkins보다 번거롭다.
- `api` 통합 테스트(Testcontainers)는 Task 파드에 Docker가 없어 그대로 실행되지 않는다. postgres · redis sidecar를 붙이거나 PR 테스트만 GitHub Actions로 분리해야 한다. 이미지 빌드는 Tekton이 맡으므로 역할이 충돌하지 않는다 (#8).
  - 결과: sidecar로 해결했다. `TEST_DB_URL`이 있으면 통합 테스트가 sidecar DB에 붙는다 (#8, 2026-12-02 클러스터에서 통과)
- *(참고로 실무 범용성 자체는 Jenkins가 더 넓다.)*

## 7. 남은 확인

- [x] **Argo CD 첫 동기화 (필수):** 2026-12-01 `studypals-dev`(AppProject `team1-dev`) · `studypals-prod`(AppProject `team1-prod`)를 UI로 등록해 동기화 확인. dev는 기존 Helm 리소스를 수동 동기화로 인수한 뒤 자동 동기화로 전환 ([argocd/README.md](../argocd/README.md))
- [x] **AppProject `team1-dev` · `team1-prod` 규칙:** 2026-12-01 확인. Destinations 각각 `team1-dev` / `team1-prod`, Source repositories `*`, 리소스 규칙은 `team1`과 같음 (3장)
- [x] **부하 테스트 상한:** 같은 메일에는 답변에 없어 다시 문의했다. 강사님 답변(2026-12-17 기록): 접속 폭증 700명 · 15분을 포함해 부하는 편하게 정하면 된다
- [x] **COO MonitoringStack:** 실제로 만들어 Prometheus가 뜨는지, 리소스를 얼마나 쓰는지 확인한다 (TODO 4.2)
  - 2026-12-02 `team1`에 생성, `Available=True`. Prometheus request CPU 160m · 메모리 434Mi(사이드카 포함), 사용량 CPU 5m · 메모리 90Mi. 다른 네임스페이스 수집은 `createClusterRoleBindings: NoClusterRoleBindings`로 두고 dev · prod에 Role · RoleBinding을 직접 만들었다
  - 플랫폼 메트릭: 클러스터 모니터링 `thanos-querier` 네임스페이스 조회 포트(`:9092`)가 `view` 권한 있는 ServiceAccount 토큰으로 dev · prod 조회된다
- [x] **UWM 활성 여부 (선택):** 웹 콘솔 Observe → Metrics에서 `team1` 메트릭이 조회되는지 본다. Argo CD는 UWM `ServiceMonitor`도 만들 수 있어서, UWM이 켜져 있고 조교가 허용하면 COO 대신 쓸 수도 있다 (TODO 4.2)
  - COO로 확정해 확인하지 않았다
- [x] **LokiStack 조회:** 첫 배포 후 웹 콘솔 Observe → Logs에서 `team1-dev` · `team1-prod` 앱 로그가 보이는지 확인한다. 새 네임스페이스에는 `team1`에 있는 `workshop=pnu2026` 라벨이 없으므로, 로그가 안 보이면 이 라벨이 로그 수집 대상 선택에 쓰이는지 조교에게 문의한다 (TODO 4.3)
  - 2026-12-02 두 네임스페이스 모두 보인다. 라벨 없이도 수집된다. 네임스페이스를 지정하지 않으면 "Select a namespace" 안내만 뜨므로 `{ kubernetes_namespace_name="team1-dev" }`처럼 지정한다
- [x] **restricted-v2 SCC:** 첫 dev 배포(`team1-dev`) 때 모든 파드가 그대로 뜨는지 확인한다 (Helm 첫 배포 때 전체 Pod `restricted-v2`로 기동, TODO 3.1)
