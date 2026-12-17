# StudyPals Helm 배포 및 검증

`k8s/`의 애플리케이션 리소스를 Helm으로 패키징한다. 실행 환경은 계속 OpenShift(ROSA)다.
명령은 저장소 루트에서 실행한다. Helm 3.17.3 및 4.3.2로 로컬 검증했다.

## 구성

- `values.yaml`: 공통 설정, 이미지 저장소, requests/limits, PVC 용량
- `values-dev.yaml`: `team1-dev` 배포 설정
- `values-prod.yaml`: `team1-prod` 배포 설정
- `templates/`: Deployment 5개(+ admin), Service 6개, PVC 2개, ConfigMap, Route, HPA 2개(api · vision), api PDB, admin ServiceAccount · Role · RoleBinding, SealedSecret(`sealedSecret.enabled`일 때), NetworkPolicy(`networkPolicy.enabled`일 때), 백업 CronJob · PVC(`backup.enabled`일 때)
- `files/`: 관리자 부하 버튼의 k6 스크립트(`k6/`), 백업 CronJob이 실행하는 스크립트(`backup/`)
- `tests/helm/` (저장소 루트): 렌더링된 리소스의 참조 관계와 버전 주입 등을 검증하는 테스트

기존 nginx 이미지가 `studyroom-api` · `studyroom-vision` 이름을 사용하므로 이름을 유지한다.
**네임스페이스 하나에 이 차트 릴리스 하나만 설치한다.** 환경은 릴리스 이름이 아니라 네임스페이스로 분리한다.
HPA가 켜진 api · vision Deployment에는 `replicas`를 쓰지 않아 Helm/ArgoCD가 HPA의 조정을 덮어쓰지 않는다.
그래서 HPA를 처음 켜는 동기화에서는 `replicas`가 빠지며 기본값 1로 한 번 줄었다가 HPA가 `minReplicas`로 되돌린다.
줄어드는 파드도 graceful shutdown으로 요청을 마치지만, 부하 시연 중에는 이런 변경을 머지하지 않는다.
api HPA 최대치는 DB 커넥션 한도에서 정했다. 파드마다 HikariCP 풀이 10개라 `(maxReplicas + maxSurge 1) × 10`이
PostgreSQL `max_connections`(100)에서 관리자 예약 3개를 뺀 97 이하여야 한다 (8파드 기준 90). 테스트가 이를 확인한다.
종료 중인 파드는 다음 새 파드가 커넥션을 열기 전에 반납해서 계산에 넣지 않는다 (dev 실측 #36).
vision은 종료 전 5초 동안 Service 엔드포인트 변경 전파를 기다린다.
web은 종료 전 10초 동안 엔드포인트 변경 전파를 기다리고 `nginx -s quit`으로 기존 요청을 마친다.
종료 유예는 60초다. `maxUnavailable: 0`과 함께 설정해도 실제 무중단 여부는 환경별로 측정해야 한다.
근거: [Kubernetes Pod 종료](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/#pod-termination),
[nginx graceful shutdown](https://nginx.org/en/docs/control.html).

API Pod 템플릿의 `checksum/config`는 렌더링된 ConfigMap을 해시한다.
`config.COOKIE_SECURE` · `config.DB_HOST` 등을 바꾸면 Pod 템플릿도 바뀌어 기존 API 파드가 새 설정으로 교체된다.
`sealedSecret.enabled`이면 api · vision · admin Pod 템플릿의 `checksum/secret`이 각자 읽는 키의 암호문을 해시한다.
`JWT_SECRET`을 바꾸면 api · vision이(같은 키로 토큰을 검증), `INTERNAL_API_TOKEN`을 바꾸면 api · admin이 같이 교체된다.
DB · Redis 계정 값은 해시하지 않는다. postgres · redis는 다시 떠야 새 비밀번호를 쓰므로 api만 먼저 교체되면 접속이 실패한다.
이 값들은 [docs/SECRETS.md](../../docs/SECRETS.md) 4.1의 순서대로 바꾼다.
차트 밖에서 만든 Secret의 값 변경에는 체크섬이 적용되지 않아 `oc rollout restart`를 직접 해야 한다.
API의 HTTP 컨테이너 포트는 `config.PORT`와 연동한다. Service의 외부 포트는 계속 8080이며,
이름이 `http`인 컨테이너 포트를 대상으로 연결하므로 nginx 설정은 유지된다.
`config.PORT`는 1~65535의 정수이며, 별도 Actuator 포트 8081과 겹치면 렌더링을 거부한다.

api PDB가 켜져 있으면 `minAvailable`은 0 이상의 정수이며 api 최소 파드 수보다 작아야 한다.
최소 파드 수는 HPA를 켜면 `api.autoscaling.minReplicas`, 끄면 `api.replicas`다.
조건을 만족하지 않으면 렌더링을 실패시켜 자발적 중단이 모두 차단되는 설정을 예방한다.
단일 API 파드를 운영하려면 `api.pdb.enabled: false` 또는 의도에 맞는 `minAvailable: 0`을 설정한다.

차트가 만들지 않는 리소스:

- Namespace, 클러스터 범위 리소스, ResourceQuota, LimitRange
- Secret: `sealedSecret.enabled`가 `false`인 환경에서는 `studyroom-secret`을 미리 준비한다. 이름은 `existingSecret`으로 변경 가능하다 (아래 Secret 준비).
  관리자 대시보드를 켠 환경에는 `studyroom-admin-secret`도 준비한다 (아래 "관리자 대시보드").
- BuildConfig / ImageStream: `team1`에서 기존 `k8s/buildconfig.yaml`로 관리한다.
- 이미지 pull 권한, ArgoCD Application, CI 파이프라인: 별도 구성이다.

공통 `values.yaml`의 `latest`는 초기 기본값이다. dev/prod values에는 dev에서 검증한 SHA 태그 `"2a08326"`을 명시했다.
prod 승격 시에는 검증한 이미지 태그를 고정해 커밋한다.
태그만 만드는 것으로 이미지가 빌드되지는 않는다. 차트 버전과 애플리케이션 이미지 버전도 서로 다를 수 있다.

**YAML의 이미지 태그에는 항상 따옴표를 쓴다.** `tag: 1234567`, `tag: 1234e56`, `tag: 0123456`처럼
따옴표 없는 값은 Helm의 YAML 파싱에서 숫자·지수·8진수로 변형될 수 있어 렌더링 단계에서 거부한다.
`tag: "1234567"`처럼 작성하고 CLI에서도 `--set-string api.image.tag=1234567`을 사용한다.
명시적으로 설정하는 `api.gitSha`도 문자열이어야 한다 (`gitSha: "1234567"`).
숫자나 boolean 값은 거부하고, CLI에서는 `--set-string api.gitSha=1234567`을 사용한다.
빈 문자열이나 null이면 기존처럼 이미지의 SHA 태그를 사용한다.

## 1. 로컬 테스트 (클러스터 불필요)

Helm이 없다면 먼저 설치한다 (`brew install helm`).

```bash
helm lint charts/studypals --strict -f charts/studypals/values-dev.yaml
helm lint charts/studypals --strict -f charts/studypals/values-prod.yaml

helm template studypals-dev charts/studypals \
  -n team1-dev -f charts/studypals/values-dev.yaml \
  > /tmp/studypals-dev.yaml
helm template studypals-prod charts/studypals \
  -n team1-prod -f charts/studypals/values-prod.yaml \
  > /tmp/studypals-prod.yaml

python3 -m venv /tmp/studypals-helm-tests
/tmp/studypals-helm-tests/bin/python -m pip install -r tests/helm/requirements.txt
/tmp/studypals-helm-tests/bin/python -m unittest discover -s tests/helm -v
```

기대 결과: lint 모두 성공, 테스트 전체 통과(실패 · 오류 0). Helm 경로가 PATH에 없으면 테스트 실행 시 `HELM_BIN=/경로/helm`을 지정한다.
PR 파이프라인의 `chart-test`도 같은 lint와 테스트를 돌린다 ([.tekton/README.md](../../.tekton/README.md)).
테스트는 다음을 확인한다.

- dev/prod 리소스 구성, 외부에서 관리할 리소스가 포함되지 않는지
- 이미지 태그 → `APP_VERSION`, SHA 태그/명시적 SHA → `GIT_SHA` 주입
- 실제 values 파일의 따옴표 없는 숫자·지수·8진수 태그 거부 및 따옴표 있는 태그·버전 환경변수 보존
- ConfigMap 변경 시 API 체크섬이 바뀌고 관련 없는 변경에는 유지되는지
- prod SHA 태그 고정, PDB와 레플리카 수 검증, Redis probe의 환경변수 기반 인증
- Service selector/포트, ConfigMap/Secret/PVC/Route 참조, api가 Secret 키 5개를 `secretKeyRef`로 하나씩 받는지
- SealedSecret: 켰을 때만 렌더링, sync-wave `-1` · `Prune=false`, 키 누락 · 빈 값 · 오타 거부, `JWT_SECRET`만 api · vision 롤링, values 파일의 `encryptedData`가 kubeseal 암호문 형식인지(평문 차단)
- 백업: 켰을 때만 렌더링, postgres · redis 서버와 같은 이미지, 계정을 `secretKeyRef`로 받는지, 실행 스크립트가 `files/backup/`과 같은지(`bash -n` 문법 검사 포함), PVC `Prune=false`, `backup.keep` 검증
- 롤링 설정, PDB, 리소스 한도, OpenShift 보안 설정 유지
- HPA 활성·비활성 및 환경별 override 반영, api HPA 최소·최대 파드 수 검증
- api HPA 최대치와 롤링 추가 파드의 DB 커넥션이 PostgreSQL 한도 이내인지
- 롤링 측정의 502/503·네트워크 오류·본문 읽기 실패·잘못된 health 응답 구분 및 실패 집계
- API 포트 설정과 Service 연결 일치, 명시적 Git SHA의 문자열 보존, 롤링 측정 인수 검증

최적화 모드에서도 잘못된 HTTP/health 응답이 실패로 집계되는지 확인할 수 있다.

```bash
/tmp/studypals-helm-tests/bin/python -O -m unittest discover -s tests/helm -v
```

로컬 렌더링 성공은 ROSA API 지원, 권한, 이미지 pull, SCC admission, 볼륨 생성, 애플리케이션 기동 성공을 보장하지 않는다.
이는 아래 서버 검증과 실제 배포에서 확인한다.

## 2. ROSA 배포 사전 준비

웹 콘솔에서 받은 로그인 명령으로 `oc login`을 한 뒤 확인한다.

```bash
oc whoami
oc get namespace team1 team1-dev team1-prod
oc get deploy,svc,pvc,route -n team1-dev
helm list -n team1-dev
```

대상은 `team1-dev`다. 기존 `team1` 배포와 데이터를 그대로 옮기는 작업은 포함하지 않는다.
`team1-dev`에 같은 이름의 기존 리소스가 있다면 Helm 소유권 충돌이 생길 수 있다.
기존 리소스나 PVC를 삭제해서 해결하지 말고 기존 소유자와 데이터 이전 방법을 먼저 확인한다.

### 이미지 준비

`team1`에 `studypals-web`, `studypals-api`, `studypals-vision` ImageStream과 빌드된 이미지가 있어야 한다.
처음 빌드하는 경우:

```bash
oc apply -n team1 -f k8s/buildconfig.yaml
oc start-build -n team1 studypals-api --from-dir=api --follow
oc start-build -n team1 studypals-vision --from-dir=vision --follow
oc start-build -n team1 studypals-web --from-dir=web --follow
oc get istag -n team1
```

위 BuildConfig의 출력 태그는 `latest`다. SHA 태그를 사용하려면 해당 SHA의 소스에서 빌드한 결과를
ImageStream에서 그 SHA로 태깅하고 values에도 같은 태그를 기록한다. 배포 명령에 임의의 SHA를 넣지 않는다.
dev가 빌드 네임스페이스의 이미지를 가져오도록 권한을 준비한다 (권한 있는 계정으로 최초 1회).

```bash
oc policy add-role-to-group system:image-puller \
  system:serviceaccounts:team1-dev -n team1
```

prod 배포 시에는 `system:serviceaccounts:team1-prod`에도 같은 권한이 필요하다.

### Secret 준비

`studyroom-secret`에는 `POSTGRESQL_USER`, `POSTGRESQL_PASSWORD`, `POSTGRESQL_DATABASE`, `REDIS_PASSWORD`, `JWT_SECRET`이 필요하다.
api는 이 키를 하나씩 받으므로 하나라도 빠지면 `CreateContainerConfigError`로 멈춘다.
`JWT_SECRET`은 32바이트 이상 키를 **표준 Base64로 인코딩한 값**이다(생성 예: `openssl rand -base64 32`). API가 `Base64.getDecoder()`를 쓰므로 URL-safe Base64나 일반 문자열은 안 된다.

Secret을 만드는 방법은 `sealedSecret.enabled`로 고른다.

| 값 | Secret을 만드는 곳 | 현재 |
|---|---|---|
| `true` | 차트의 SealedSecret. 환경별 values 파일의 `sealedSecret.encryptedData`(kubeseal 암호문)를 Sealed Secrets 컨트롤러가 풀어 만든다 | dev · prod |
| `false` (기본값) | 차트 밖. 네임스페이스에 Secret이 미리 있어야 한다 | 없음 |

암호문 만들기 · 값 바꾸기 · 기존 Secret 전환 절차는 [docs/SECRETS.md](../../docs/SECRETS.md) 4장을 따른다.
평문 Secret 파일은 만들지 않고, 평문 값은 values나 렌더링 결과에 넣지 않는다.
이미 사용하는 Secret의 DB 비밀번호만 바꾸면 DB와 앱의 설정이 어긋날 수 있다.

### 관리자 대시보드 (`admin`, #55)

`admin.enabled`인 환경(지금은 dev만)에 Deployment · ServiceAccount · Role · RoleBinding이 생긴다.
`studyroom-admin` Service는 꺼진 환경에도 항상 만든다. web(nginx)이 시작할 때 `/admin/` 프록시 대상 이름을 찾고, 없으면 nginx가 뜨지 않기 때문이다 (꺼진 환경의 `/admin/`은 502).

- **Secret:** 앱 Secret과 분리한 `studyroom-admin-secret`(`admin.existingSecret`)에 `ADMIN_USERNAME` · `ADMIN_PASSWORD` · `ADMIN_SESSION_SECRET`(32바이트 이상)을 둔다. admin 파드에는 `JWT_SECRET` · DB · Redis 비밀번호를 주지 않는다. 켜기 전에 한 번 만든다. 비밀번호는 팀 DM 같은 비공개 경로로만 공유한다.

  ```bash
  oc -n team1-dev create secret generic studyroom-admin-secret \
    --from-literal=ADMIN_USERNAME=admin \
    --from-literal=ADMIN_PASSWORD="$(openssl rand -base64 18)" \
    --from-literal=ADMIN_SESSION_SECRET="$(openssl rand -base64 48)"
  oc -n team1-dev extract secret/studyroom-admin-secret --keys=ADMIN_PASSWORD --to=-
  ```

  Windows PowerShell은 줄 끝 `\`로 명령을 이어 쓸 수 없고 `openssl`이 없을 수 있어 .NET으로 만든다.

  ```powershell
  function New-RandomBase64([int]$n) { $b = New-Object byte[] $n; [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b) }
  $pw = New-RandomBase64 18
  $key = New-RandomBase64 48
  oc -n team1-dev create secret generic studyroom-admin-secret "--from-literal=ADMIN_USERNAME=admin" "--from-literal=ADMIN_PASSWORD=$pw" "--from-literal=ADMIN_SESSION_SECRET=$key"
  Write-Output "관리자 비밀번호: $pw"
  Remove-Variable pw, key
  ```

- **이미지:** `team1`의 `studypals-admin` ImageStream (`k8s/buildconfig.yaml`). main 머지 파이프라인이 다른 이미지와 같은 SHA 태그로 빌드하고 `values-dev.yaml`의 `admin.image.tag`도 함께 바꾼다.
- **권한(Role):** 자기 네임스페이스의 Pod 조회 · 삭제, Pod 로그 조회(k6 결과 요약), Job 생성 · 조회 · 삭제, Deployment 조회 · patch([배포] 롤링 재시작), HPA 조회만. 파드 수 · HPA는 Kubernetes API로 직접 읽고, 앱 지표는 `team1` Prometheus(인증 없음)에서 읽어 thanos-querier 권한은 필요 없다. Secret · ConfigMap 읽기는 없다. Tekton `PipelineRun`은 `team1`에 있어 이 차트(dev 네임스페이스) 밖이므로, 파이프라인 표시용 조회 권한만 `k8s/admin-pipeline-viewer.yaml`로 따로 준다 (`oc apply -n team1 -f k8s/admin-pipeline-viewer.yaml`, 한 번).
- **채팅 전송 방식 스위치(#59):** admin은 앱 Secret에서 `INTERNAL_API_TOKEN` 한 키만 받는다(`optional`, DB · Redis 비밀번호 · `JWT_SECRET`은 받지 않음). api도 같은 키를 `optional` `secretKeyRef`로 받는다. 환경변수라 키를 넣은 뒤 새로 뜬 파드부터 읽는다.
  dev · prod 모두 `sealedSecret`을 켰으므로 [docs/SECRETS.md](../../docs/SECRETS.md) 4.1로 `encryptedData`에 넣는다. 그러면 api · admin이 같이 다시 뜬다(`checksum/secret`).
  prod에는 아직 이 키가 없다. prod에서 admin을 켤 때 같은 절차로 `values-prod.yaml`에 넣는다.
  `oc set data`처럼 클러스터에서 Secret을 직접 고치지 않는다. 컨트롤러가 1분 안에 Git 값으로 되돌린다.
- **시연 버튼:** `admin.actionsEnabled`(기본 `false`). dev는 B2 측정 후 켜 두었다(`values-dev.yaml`, 부하는 dev 네임스페이스에만 걸린다). prod는 끈다.
- **부하 버튼 k6 스크립트:** `files/k6/`(students.js · vision.js · chat.js · frame.jpg)를 ConfigMap `studyroom-k6-scripts`로 만든다. `chat.js`(채팅 부하)는 스크립트만 실려 있고 관리자 버튼은 아직 없다(#118). 스크립트는 이름으로 하나씩 넣으므로 새 스크립트는 `templates/admin-k6-configmap.yaml`에도 추가한다. 이미지는 `admin.k6Image`(`team1/k6:2.4.0`, `k8s/k6-imagestream.yaml`로 미러링).
- **prod:** dev에서 검증한 admin 이미지 태그가 생기면 `values-prod.yaml`에 태그를 넣고 `admin.enabled: true`로 승격한다. 이때 `studyroom-secret`에 `INTERNAL_API_TOKEN`도 넣는다(위 채팅 전송 방식 스위치).

### 네트워크 격리 (`networkPolicy`, #98)

`networkPolicy.enabled`인 환경(dev · prod)에 NetworkPolicy가 생긴다. `studyroom-default-deny`가 네임스페이스의 모든 파드로 들어오는 트래픽을 막고,
컴포넌트별 정책이 아래 경로만 연다. NetworkPolicy는 합집합이라 경로를 더할 때는 받는 쪽 정책의 `from`에 보내는 쪽을 넣는다.

| 받는 쪽 | 포트 | 보내는 쪽 | 쓰는 곳 |
|---|---|---|---|
| web | 8080 | OpenShift Router (`policy-group.network.openshift.io/ingress` 라벨 네임스페이스) | Route |
| web | 8080 | k6 Job (`app=studyroom-loadtest`, admin을 켠 환경만) | 관리자 [접속 폭증] · [비전 폭증] |
| api | 8080 | web, admin(켠 환경만) | nginx `/api/`, 관리자 버전 표시 · 채팅 전송 방식 스위치 |
| api | 8080 | `team1`의 Tekton `PipelineRun` 파드 (`tekton.dev/pipelineRun` 라벨) | dev 스모크 테스트, prod 반영 확인(M1). `/api/version`은 Route에서 404 |
| api | 8081 | `team1` Prometheus | `/actuator/prometheus` |
| vision | 8000 | web, `team1` Prometheus | nginx `/vision/`, `/metrics` |
| admin | 8000 | web | nginx `/admin/` |
| postgres | 5432 | api, 백업 CronJob(`component=backup`, 켠 환경만) | 백업은 아래 "백업" |
| redis | 6379 | api, 백업 CronJob(`component=backup`, 켠 환경만) | |

- **포트:** 정책은 컨테이너 포트 이름(`http` · `actuator` · `postgres` · `redis`)을 쓴다. `config.PORT`로 api 포트를 바꿔도 정책을 고치지 않는다.
- **나가는 트래픽은 막지 않는다:** 모든 파드가 DNS를 쓰고, admin은 Kubernetes API(호스트 네트워크)와 `team1` Prometheus를 부른다. API 서버 주소는 NetworkPolicy로 정확히 고르기 어렵다.
- **probe:** kubelet probe는 OVN-Kubernetes가 노드에서 오는 트래픽으로 허용하므로 따로 열지 않는다.
- **`team1` 쪽 값:** Prometheus는 `networkPolicy.prometheus`(네임스페이스와 파드 라벨, `k8s/monitoring/monitoringstack.yaml`의 이름 `studypals`), 스모크 테스트는 `networkPolicy.pipelineNamespace`로 고른다. `pipelineNamespace`를 비우면 그 경로를 닫는다.
  ServiceMonitor를 더하면 그 포트도 Prometheus에 열어야 한다. 테스트가 ServiceMonitor 포트와 열린 포트를 비교한다.
- **`oc port-forward` · `oc exec`:** NetworkPolicy를 거치지 않아 그대로 쓸 수 있다. 같은 네임스페이스에 `oc run`으로 띄운 임시 파드는 라벨이 맞지 않아 앱 파드 어디에도 붙지 못한다.
  M1처럼 사람이 `/api/version`을 직접 볼 때는 `oc -n team1-dev port-forward svc/studyroom-api 18080:8080`을 띄우고 `curl localhost:18080/api/version`으로 부른다.
- **dev 확인:** 동기화 뒤 아래를 확인하고, 문제가 없으면 `values-prod.yaml`의 `networkPolicy.enabled`를 켠다.
  1. 외부 Route로 로그인 · 방 입장 · 채팅 · 비전 판정
  2. 관리자 대시보드의 현재 버전 표시(admin → api), 채팅 전송 방식 스위치, 짧은 [접속 폭증](k6 → web)
  3. Prometheus 수집: `up{namespace="team1-dev"}`가 api · vision 모두 1
  4. 막히는지: 임시 파드에서 postgres · redis · api 접속이 시간 초과로 실패 (켜기 전 2026-12-11에는 셋 다 `열림`)

  ```bash
  oc -n team1-dev get networkpolicy
  for target in studyroom-postgres:5432 studyroom-redis:6379 studyroom-api:8080; do
    oc -n team1-dev run "np-check-$RANDOM" --rm -i --restart=Never --quiet \
      --image=registry.access.redhat.com/ubi9/ubi-minimal -- \
      timeout 3 bash -c "</dev/tcp/${target%:*}/${target#*:}" && echo "$target 열림" || echo "$target 막힘"
  done
  ```

- **dev 확인 결과 (2026-12-17):**
  1. 외부 Route `/` · `/api/healthz` · `/vision/healthz` · `/admin/` 200. 브라우저로 로그인 · 웹소켓 채팅(전송 · 전달 각 1건) · 비전 판정(`/vision/detect` 200)
  2. admin 파드에서 `/api/version` 200 · 채팅 전송 방식 조회 200. 정책 적용 뒤 [접속 폭증] 100명 5분: 요청 9,144건 실패 0, 15초 끊김 0
  3. dev api 3개 · vision 1개 `up` = 1. 정책 적용 전후로 수집이 끊기지 않음 (새 파드는 기동 직후 1회만 0)
  4. 임시 파드 → postgres · redis · api · vision · web 모두 막힘. 같은 파드에서 외부 Route 443은 열려 정책이 막은 것을 확인. admin → postgres도 막힘
- **prod 확인 결과 (2026-12-17, #107):** 외부 Route 200, 수집 대상 3개 계속 `up` = 1, 임시 파드 → 모든 컴포넌트 막힘. `team1` 파드는 `tekton.dev/pipelineRun` 라벨이 있을 때만 prod api:8080에 붙는다
- **되돌리기:** 서비스가 끊기면 `networkPolicy.enabled: false`로 되돌리는 커밋(`git revert`)을 머지한다. Argo CD가 정책을 지우면 바로 원래대로 통한다.

### 백업 (`backup`, #100)

`backup.enabled`인 환경(dev · prod)에 CronJob `studyroom-backup`과 PVC `studyroom-backup`(1Gi)이 생긴다.
매일 04:00 KST에 Job 파드 하나가 뜨고 컨테이너 두 개가 동시에 백업한다. 실행 스크립트는 `files/backup/`에 있다.

| 컨테이너 | 방법 | 파일 | 확인 |
|---|---|---|---|
| `postgres` | `pg_dump --format=custom` (압축) | `postgres-<UTC 시각>.dump` | `pg_restore --list`로 읽히는지 |
| `redis` | `redis-cli --rdb` (복제 프로토콜로 받는 RDB 스냅샷) | `redis-<UTC 시각>.rdb` | `redis-check-rdb` |

- **이미지:** 서버와 같은 이미지(`postgres.image` · `redis.image`)를 써서 `pg_dump` · `redis-cli` 버전이 서버와 맞는다.
- **보존:** 백업이 성공하면 종류별로 최근 `backup.keep`개(7)만 남기고 지운다. 실패하면 아무것도 지우지 않는다. 중간에 끊긴 파일은 `.tmp`로 남았다가 다음 실행 때 지워진다.
  날짜가 아니라 파일 개수로 센다. 한 컨테이너만 실패해 Job이 재시도하면(`backoffLimit: 2`) 새 파드에서 두 컨테이너가 모두 다시 돌아 성공했던 쪽도 하나 더 생기고, 수동 실행도 하나로 센다. 그만큼 가장 오래된 백업이 일찍 지워진다.
  재시도해도 PVC에 동시에 있는 파일은 종류별로 최대 `keep`+1개(받는 중인 `.tmp` 포함)라, PVC 용량은 (`keep`+1) × (덤프 + RDB 크기)로 잡는다.
- **Redis도 백업하는 이유:** 방 채팅 기록(`chat:<방 id>`)은 Redis에만 있고, 공부 시간(`study:*`)은 1분마다 DB에 반영되기 전까지 Redis에만 있다.
  Redis는 AOF로 저장하지만 AOF 파일을 복사하려면 Redis PVC를 같은 노드에서 마운트하고 AOF 재작성도 멈춰야 해서 RDB로 받는다.
- **PVC:** EBS라 한 노드에만 붙는다. 그래서 두 백업을 파드 하나로 묶었고, `concurrencyPolicy: Forbid`로 실행이 겹치지 않게 했다.
  Argo CD는 `helm.sh/resource-policy: keep`을 따르지 않아서 `Prune=false`를 붙였다. `backup.enabled`를 꺼도 백업은 남는다(Argo CD에는 지울 리소스로 표시됨).
  `WaitForFirstConsumer`라 첫 Job이 뜨기 전까지 PVC는 `Pending`(Argo CD에서는 `Progressing`)이다. 켠 직후 아래처럼 한 번 수동 실행한다.
- **한계:** 같은 클러스터 안의 볼륨이다. 잘못 바뀐 데이터와 DB 볼륨 손상은 되돌릴 수 있지만, 네임스페이스나 클러스터가 통째로 사라지면 백업도 함께 사라진다. 클러스터 밖에 남기려면 아래 "파일 꺼내기"로 내려받는다.
- **NetworkPolicy:** 백업 파드(`component=backup`) → postgres:5432 · redis:6379를 연다. 복원은 `oc exec`로 하므로 NetworkPolicy를 거치지 않는다.

**수동 실행** (켠 직후, 위험한 작업 직전, 복원 직전):

```bash
job=studyroom-backup-manual-$(date +%s)
oc -n team1-dev create job "$job" --from=cronjob/studyroom-backup
oc -n team1-dev wait --for=condition=complete "job/$job" --timeout=10m
oc -n team1-dev logs "job/$job" -c postgres
oc -n team1-dev logs "job/$job" -c redis
```

기대 결과: postgres 로그 끝에 `postgres-*.dump` 목록이, redis 로그에 `RDB looks OK!`와 `redis-*.rdb` 목록이 나온다.
`wait`가 시간 초과로 끝나면 `oc -n team1-dev get pods -l component=backup`으로 실패한 컨테이너를 보고 그 로그를 확인한다.

**파일 꺼내기:** 백업 PVC를 마운트한 임시 파드를 띄운다. Job이 도는 동안에는 PVC가 다른 노드에 붙어 있을 수 있어서 Job이 끝난 뒤에 띄운다.
내려받은 파일에는 회원 정보와 채팅 기록이 들어 있다. 저장소나 공유 드라이브에 올리지 말고 쓴 뒤 지운다.

```bash
image=quay.io/sclorg/postgresql-16-c9s:20250108
oc -n team1-dev run studyroom-backup-shell --restart=Never --image="$image" --overrides='{"spec":{
  "containers":[{"name":"shell","image":"'"$image"'","command":["sleep","3600"],
    "volumeMounts":[{"name":"backup","mountPath":"/backup"}]}],
  "volumes":[{"name":"backup","persistentVolumeClaim":{"claimName":"studyroom-backup"}}]}}'
oc -n team1-dev wait --for=condition=Ready pod/studyroom-backup-shell --timeout=3m
oc -n team1-dev exec studyroom-backup-shell -- ls -l /backup
# 같은 Job이 만든 두 파일(시각이 몇 초 차이)을 고른다
oc -n team1-dev exec studyroom-backup-shell -- cat /backup/postgres-<시각>.dump > postgres.dump
oc -n team1-dev exec studyroom-backup-shell -- cat /backup/redis-<시각>.rdb > redis.rdb
oc -n team1-dev delete pod studyroom-backup-shell
```

**복원:** PostgreSQL과 Redis는 같은 Job에서 받은 두 파일로 함께 되돌린다. Redis의 공부 시간(`study:*`)이 1분마다 DB에 다시 써지기 때문이다.
하나만 예전으로 돌리면 다른 쪽의 값으로 덮인다. 복원하는 몇 초 동안 api의 DB 요청은 기다리고 Redis 쓰기는 실패하므로 시연 중에는 하지 않는다.
복원 전에 지금 상태를 위 수동 실행으로 한 번 더 백업해 둔다.

```bash
# PostgreSQL: postgres 컨테이너 안에서 루프백으로 접속한다. 한 트랜잭션이라 실패하면 원래대로 남는다.
oc -n team1-dev exec -i deploy/studyroom-postgres -- bash -c \
  'PGPASSWORD="$POSTGRESQL_PASSWORD" pg_restore -h 127.0.0.1 -U "$POSTGRESQL_USER" -d "$POSTGRESQL_DATABASE" --clean --if-exists --no-owner --single-transaction' \
  < postgres.dump

# Redis: 백업 파일을 컨테이너에 올린 뒤 복원 스크립트를 실행한다 (저장소 루트에서).
oc -n team1-dev exec -i deploy/studyroom-redis -- bash -c 'cat > /tmp/restore.rdb' < redis.rdb
oc -n team1-dev exec -i deploy/studyroom-redis -- bash -s < charts/studypals/files/backup/redis-restore.sh
```

- `pg_restore --clean`은 덤프에 있는 테이블만 지우고 다시 만든다. 백업 뒤에 새로 생긴 테이블은 그대로 남는다.
- Redis 복원 스크립트는 백업 파일로 임시 서버(127.0.0.1:6380)를 띄우고, 본 서버가 잠깐 그 서버의 복제본이 되어 데이터를 통째로 받게 한다.
  복제가 끝나면 본 서버가 받은 데이터로 AOF를 새로 쓴다. 다 쓰기 전에 재시작하면 예전 AOF를 읽으므로, 스크립트는 재작성이 끝난 뒤에 성공을 알린다.
  백업 파일에 키가 하나도 없으면 본 서버를 빈 데이터로 덮지 않도록 복원하지 않는다.
  중간에 실패하면 본 서버를 독립 서버로 되돌리고, 복제가 끝나기 전이었다면 원래 데이터가 그대로 남는다. 실패했을 때는 임시 서버 로그 `/tmp/restore.log`를 남긴다.

**로컬 확인 (2026-12-11):** 같은 이미지(`postgresql-16-c9s` · `redis-7-c9s:20250108`)를 Docker로 띄워, OpenShift처럼 무작위 UID와 그룹 쓰기 볼륨으로 위 절차를 확인했다.
렌더링된 스크립트로 세 번 백업했을 때 `keep`개만 남았고 끊긴 `.tmp`는 지워졌다. 비밀번호가 틀리면 종료 코드 1로 끝나고 기존 백업은 그대로였다.
행을 지우고 바꾼 PostgreSQL과 `FLUSHALL`한 Redis를 위 명령으로 되돌렸고, Redis는 재시작한 뒤에도 복원한 데이터가 남았다.
깨진 RDB로 복원하면 스크립트가 60초 뒤 실패하고, 본 서버는 원래 데이터를 가진 master로 남았다.
리뷰 반영(AOF 재작성 대기, 빈 백업 거부)은 로컬 Redis 8.4에서 포트를 바꾼 사본으로 확인했다. 키 50만 개를 복원하면 재작성이 끝난 뒤 성공을 알렸고 재시작 뒤에도 남았다. 빈 백업이면 종료 코드 1로 끝나고 본 서버 데이터는 그대로였다.
**dev 확인 (2026-12-17):** 켠 직후 수동 실행이 18초 만에 끝났다 (덤프 234KB `pg_restore --list` 통과, RDB 41KB 키 340개 `RDB looks OK!`). PVC는 이때 `Bound`가 됐다.
복원 연습: 확인용 테이블을 만들고 백업한 뒤, 그 테이블의 행과 Redis 키를 하나씩 더하고 위 명령으로 되돌렸다. 둘 다 사라졌고 14개 테이블 행 수 · Redis 키 수가 백업 시점과 같았다.
복원은 PostgreSQL 1초 · Redis 5초. api · postgres · redis 재시작 0회, api 경고 · 오류 로그와 커넥션 획득 타임아웃 0건. 파일은 백업 셸 파드에서 `cat`으로 각 파드의 `/tmp`에 바로 보냈다(sha256 비교, 로컬에 남기지 않음).
**prod (2026-12-17, #107):** 켠 직후 수동 실행 15초, 덤프 27KB · RDB 검사 통과(키 0개), PVC `Bound`. 복원 연습은 dev에서만 했다.

## 3. 서버 검증 → dev 설치

배포할 태그를 `values-dev.yaml`에 기록한 뒤 같은 설정으로 순서대로 실행한다.
dev 최초 기동 확인에 `latest`를 사용하더라도, 버전 추적·롤백 검증과 prod 승격에는 검증한 SHA 태그를 사용한다.

```bash
helm template studypals-dev charts/studypals \
  -n team1-dev -f charts/studypals/values-dev.yaml \
  > /tmp/studypals-dev.yaml

oc apply -n team1-dev --dry-run=server -f /tmp/studypals-dev.yaml

helm upgrade --install studypals-dev charts/studypals \
  -n team1-dev -f charts/studypals/values-dev.yaml \
  --wait --timeout 10m

helm status studypals-dev -n team1-dev
oc get pods,svc,pvc,route,hpa,pdb -n team1-dev
```

서버 dry-run은 리소스 API·권한·기본 스키마 검증용이다. Deployment가 실제 Pod를 만들지는 않으므로
SCC와 스토리지·이미지 pull 성공 여부는 설치 후 확인해야 한다.

기대 결과: PVC 2개 `Bound`, Deployment 5개 가용, web/api 각각 파드 2개, api · vision HPA 생성,
Route 생성, api PDB `minAvailable: 1`. HPA 지표는 metrics 수집 이후 나타날 수 있다.

실패하면 다음 순서로 원인을 확인한다.

```bash
oc get events -n team1-dev --sort-by=.lastTimestamp
oc describe deployment/studyroom-api -n team1-dev
oc logs deployment/studyroom-api -n team1-dev --tail=100
```

`ImagePullBackOff`는 전체 이미지 경로·실제 태그·pull 권한, `Pending`은 PVC/스토리지와 리소스,
`CrashLoopBackOff`는 앱 로그·Secret·DB 연결을 우선 확인한다.

## 4. 서비스 동작 및 #5 검증

```bash
STUDYPALS_HOST=$(oc get route studyroom -n team1-dev -o jsonpath='{.spec.host}')
curl --fail --show-error "https://${STUDYPALS_HOST}/api/healthz"
curl --fail --show-error "https://${STUDYPALS_HOST}/vision/healthz"

oc exec -n team1-dev deployment/studyroom-api -- printenv APP_VERSION GIT_SHA
```

브라우저에서도 Route 주소에 접속해 가입/로그인, 공부방 입장, 채팅, 자리 감지를 확인한다.
Deployment 가용 상태만으로는 프록시·실제 사용자 흐름까지 확인할 수 없다.

`APP_VERSION`은 `api.image.tag`다. `GIT_SHA`는 `api.gitSha`를 우선 사용하고,
그 값이 없으면 7~40자리 소문자 16진수 이미지 태그를 사용한다. `latest` 등은 `unknown`이다.
태그가 SHA가 아니면 실제 API 이미지의 소스 SHA를 `api.gitSha`에 명시한다.

**PR #6의 `/api/version` 구현이 포함된 API 이미지로 배포한 뒤** 다음도 확인해야 #5를 완료할 수 있다.
첫 번째 터미널:

```bash
oc port-forward -n team1-dev service/studyroom-api 18080:8080
```

다른 터미널:

```bash
curl --fail --show-error http://127.0.0.1:18080/api/version
```

응답의 `appVersion`, `gitSha`가 실제 이미지 태그·소스 SHA와 같아야 한다.
이 엔드포인트는 PR #6에서 외부 nginx 접근을 404로 차단하므로 Route가 아닌 내부 Service로 확인한다.
현재 main에 엔드포인트가 없다면 env 주입까지만 확인하고 #5의 API 검증은 미완료로 남긴다.

## 5. 업데이트 검증 및 PR 기록

다른 태그의 실제 이미지를 준비하고 `values-dev.yaml`을 변경한 뒤 같은 `helm upgrade --install` 명령을 재실행한다.

```bash
oc rollout status deployment/studyroom-api -n team1-dev --timeout=180s
oc rollout status deployment/studyroom-web -n team1-dev --timeout=180s
oc rollout status deployment/studyroom-vision -n team1-dev --timeout=180s
helm history studypals-dev -n team1-dev
```

업데이트 중 별도 터미널에서 health API를 반복 요청해 실패를 기록하고,
기존 공부방의 로그인 상태·타이머·채팅도 유지되는지 확인한다. 새 태그의 `/api/version` 응답도 다시 확인한다.
`maxUnavailable: 0` 설정만으로 무중단을 검증했다고 기록하지 않는다.

HTTP 반복 측정은 다음 스크립트로 재현할 수 있다. 첫 터미널에서 시작한 뒤 다른 터미널에서 위 Helm 업데이트를 실행한다.

```bash
python3 tests/helm/check_rollout.py --duration 90 \
  --output /tmp/studypals-rollout-check.json
```

이 스크립트는 읽기 전용이며 `/`와 `/api/healthz`를 0.5초 간격으로 확인한다.
TLS 검증을 유지하고 요청 시간 제한은 5초다. `failures`와 `errors`가 모두 0이어야 성공(종료 코드 0)이다.
실패에는 예외 이름과 `message`를 기록하고, HTTP 응답을 받았다면 `status_code`도 기록한다.
`stage`는 요청 및 헤더 수신(`request`), HTTP 상태 확인(`response`), 본문 수신(`read`),
health 내용 검증(`validate`)을 구분한다. 예를 들어 502/503은 `response` 단계와 해당 상태 코드로 기록된다.
측정 시간·간격·타임아웃은 유한한 양수만 허용한다. NaN·무한대는 클러스터 조회 전에 거부하며,
아주 짧은 측정 시간을 지정해도 각 엔드포인트를 최소 한 번 확인한다.
고부하 상황이나 실제 사용자 세션 유지까지 보장하는 부하 테스트는 아니다.

PR에는 lint/자동 테스트 결과, 서버 dry-run 결과, 배포 namespace·실제 태그,
파드/PVC 상태와 health/version 확인 결과를 남긴다. 실제 배포 전에는 #11의 클러스터 검증을,
실제 API 응답 확인 전에는 #5를 완료 처리하지 않는다.

PVC에는 `helm.sh/resource-policy: keep`을 설정해 Helm 제거 시 데이터를 보존한다.
이것은 백업이 아니며 PVC를 직접 삭제하면 데이터가 손실될 수 있다. 백업은 2장 "백업"(#100)을 본다.
남겨진 PVC는 차트를 제거한 뒤 자동 관리되지 않으므로 재설치 시 소유권 확인이 필요하다.

ArgoCD 연결 이후에는 Git의 values 변경으로 배포한다. 승격·Git revert 롤백은 후속 ArgoCD 이슈에서 검증한다.

## 검증 기록 (2026-11-30)

- Helm 3.17.3 / 4.3.2: dev/prod strict lint 및 렌더링 자동 테스트 8개 통과
- ROSA `team13`: `team1-dev` 대상 리소스 16개 서버 dry-run 통과
- `team1`에서 소스 커밋 `2a08326`의 api/web/vision BuildConfig 빌드 성공, 각 빌드 digest를 동일 SHA 태그로 고정
- `team1-dev` 외부 Secret 및 이미지 pull 권한 준비, `studypals-dev` Helm 설치 성공
- Deployment 5개 가용 (API/web 각각 2개), PVC 2개 `Bound` (`gp3-csi`), 전체 Pod `restricted-v2`
- HTTPS Route의 `/`, `/api/healthz`, `/vision/healthz` 모두 200. API health는 PostgreSQL과 Redis 연결도 확인
- 테스트 계정 2개로 가입·로그인·프로필 조회·방 생성·동시 입장·채팅 전달·퇴장·로그아웃 성공
- API가 발급한 세션으로 vision JPEG 추론 성공 (검은 테스트 이미지 → `detected: false`, `score: 0`). 미인증 요청은 401
- web 롤링 검증: 동일 이미지 digest의 `2a08326-smoke` 태그로 업데이트 후 `2a08326`으로 복원
- 최초 종료 대기 없는 web 설정에서는 80초 동안 `/` 98건 중 4건 시간 초과, API health 98건 실패 0
- web 종료 전 10초 대기·`nginx -s quit`·종료 유예 60초 보완 후 90초 재측정: `/` 및 `/api/healthz` 각각 145건, 총 290건 실패 0. 엔드포인트 전파와 종료 타이밍이 원인으로 추정되며 고부하 무중단 보장은 별도 검증 필요
- 최종 Helm 릴리스: `studypals-dev`, revision 6, `deployed`. web/api/vision 모두 `2a08326` 태그
- API `APP_VERSION` / `GIT_SHA`: 둘 다 `2a08326`. `/api/version` 실제 응답 확인은 PR #6 포함 이미지 배포 후 진행 (#5 미완료)
- 브라우저 화면·실제 웹캠 및 부하 테스트는 수행하지 않음

최초 조회 시 `team1`에 BuildConfig/ImageStreamTag가 없고, `team1-dev`에 애플리케이션 리소스와
`studyroom-secret`이 없었다. 신규 dev 배포로 검증했으며, dev에는 스모크 테스트 계정 2개와
비활성 테스트 방 1개가 남아 있다. 비밀값·세션 쿠키는 문서나 저장소에 기록하지 않았다.

## 리뷰 반영 검증 (2026-12-01)

- values 파일의 숫자 태그 오류를 차단하고, ConfigMap 변경 시 API 롤아웃 체크섬 추가
- prod 이미지 태그 `"2a08326"` 고정, vision 종료 전 대기 및 Redis probe 환경변수 인증 적용
- PDB의 레플리카 수 검증과 롤링 측정의 상태 코드·오류 메시지·명시적 실패 처리 추가
- dev/prod strict lint 및 렌더링, 회귀 테스트 21개와 Python `-O` 모드 검증
- 이 항목은 로컬 검증 기록이며, 위 11월 30일 클러스터 검증 기록과 구분한다

자체 리뷰 후 API 포트 연동, 명시적 Git SHA 숫자 파싱 거부, 측정 인수·최소 요청 보장을 추가했다.
추가 수정은 회귀 테스트 28개 및 Python `-O`, dev/prod strict lint와 렌더링으로 로컬 검증했다.
