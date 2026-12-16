# Tekton 파이프라인 (`S2-5`)

Pipelines as Code(PaC)가 이 폴더의 PipelineRun을 `team1`에서 실행한다.

| 파일 | 언제 | 하는 일 |
| --- | --- | --- |
| [pull-request.yaml](pull-request.yaml) (#8) | `main` 대상 PR을 열거나 커밋을 올릴 때 | 테스트와 이미지 빌드만 확인하고 push하지 않는다. 결과는 PR의 commit status로 올라간다 (1 ~ 5장) |
| [push-main.yaml](push-main.yaml) | `main`에 앱 코드(`api/` · `vision/` · `web/` · `admin/`)가 머지될 때 | 이미지를 커밋 SHA 태그로 빌드 · push하고 `values-dev.yaml` 태그를 바꾸는 `deploy` 커밋을 `main`에 올린다. dev 스모크 테스트를 통과하면 prod 승격 PR을 연다 (6장) |

PaC는 이 폴더의 `.yaml` · `.yml`만 읽으므로 이 문서는 실행에 영향을 주지 않는다.

## 1. 하는 일

```mermaid
flowchart LR
    F["fetch-repository<br/>git-clone"] --> C["changes<br/>바뀐 경로 확인"]
    C -->|"api/"| AT["api-test<br/>gradlew test<br/>+ postgres · redis sidecar"]
    C -->|"api/"| AB["api-build<br/>buildah"]
    C -->|"vision/"| VT["vision-test<br/>pytest"]
    C -->|"vision/"| VB["vision-build<br/>buildah"]
    C -->|"web/"| WB["web-build<br/>buildah"]
    C -->|"admin/"| MT["admin-test<br/>pytest"]
    C -->|"admin/"| MB["admin-build<br/>buildah"]
    C -->|"charts/ · tests/helm/"| CT["chart-test<br/>helm lint + tests/helm"]
```

| 작업 | 내용 | 이미지 / Task |
| --- | --- | --- |
| `fetch-repository` | PR 머리 커밋을 전체 기록과 함께 받는다 | 공용 Task `git-clone` (`openshift-pipelines`) |
| `changes` | `main`과 갈라진 지점부터 바뀐 파일을 보고 아래 작업을 돌릴지 정한다 | `ubi9/python-312` (git 포함) |
| `api-test` | `./gradlew test`. 통합 테스트는 Testcontainers 대신 sidecar DB에 붙는다 (`TEST_DB_URL`) | `ubi9/openjdk-21`, sidecar `sclorg/postgresql-16-c9s` · `sclorg/redis-7-c9s` (Helm 차트와 같은 이미지) |
| `vision-test` · `admin-test` | `requirements-dev.txt` 설치 후 `pytest` | `ubi9/python-312` |
| `chart-test` | dev · prod `helm lint --strict`와 렌더링 계약 테스트(`tests/helm`). SealedSecret 키 누락 · 오타와 `encryptedData`의 평문도 여기서 걸린다 | `ubi9/python-312` + Helm v4.2.1 (클러스터 Argo CD와 같은 버전, get.helm.sh에서 받아 sha256 확인) |
| `api-build` · `vision-build` · `web-build` · `admin-build` | 각 `Containerfile` 빌드 (`SKIP_PUSH`) | 공용 Task `buildah` (`openshift-pipelines`) |

### 건너뛰기 규칙

| 바뀐 경로 | 도는 작업 |
| --- | --- |
| `api/` | `api-test`, `api-build` |
| `vision/` | `vision-test`, `vision-build` |
| `web/` | `web-build` |
| `admin/` | `admin-test`, `admin-build` |
| `charts/`, `tests/helm/`, `api/src/main/resources/application.yml` | `chart-test` (테스트가 api 커넥션 풀 크기를 읽는다) |
| `.tekton/` | 전부 (파이프라인 정의 자체를 검증) |
| 그 밖 (`docs/`, `argocd/` 등) | 없음. 바로 통과 |

- 건너뛴 작업이 있어도 PipelineRun은 성공으로 끝나고 status도 성공으로 올라간다. 그래서 브랜치 보호 필수 체크로 걸어도 문서 PR이나 `Release/` PR(이미지 태그만 바꾸는 배포 · 롤백)은 clone과 변경 확인만 하고 통과해 M6 복구 시간을 크게 늘리지 않는다 (2026-12-02 실측: 전부 건너뛰면 31초, 전부 돌면 약 3분 30초).
- 바뀐 파일 목록을 못 구하면 건너뛰지 않고 전부 검사한다.
- 같은 PR에 새 커밋이 오면 이전 실행은 취소된다(`cancel-in-progress`). 실행 기록은 최근 5개만 남긴다(`max-keep-runs`).

## 2. 클러스터 연결 (처음 한 번)

클러스터에 GitHub App이 없어서 webhook 방식으로 붙인다 ([ROSA_ENV_CHECK.md](../docs/ROSA_ENV_CHECK.md) 4장). 저장소 admin과 `team1` admin 권한이 필요하다.

1. **GitHub 토큰:** Settings → Developer settings → Fine-grained tokens에서 이 저장소만 고르고 권한을 준다.
   - Resource owner `pnu-malhaevoca`, Repository access는 Only select repositories → `studypals`
   - Repository permissions (PaC v0.50.3 문서 기준): Administration · Contents · Metadata는 Read-only, Commit statuses · Pull requests · Webhooks는 Read and write
   - 토큰은 만든 사람 계정에 묶이고 만료된다. **만든 사람 · 만료일을 [TODO.md](../docs/TODO.md) 3.3에 적는다.** 만료되면 PR status가 안 올라오니 그 전에 Secret 값을 바꾼다.
2. **Secret 만들기 (`team1`):** webhook secret은 임의 문자열로 만든다. 토큰과 webhook secret은 채팅 · 문서 · 커밋에 남기지 않는다. 아래처럼 `read -s`로 받으면 셸 기록에도 남지 않는다 (zsh).

   ```zsh
   read -s "TOKEN?GitHub 토큰: " && echo && \
   oc -n team1 create secret generic studypals-pac \
     --from-literal=provider.token="$TOKEN" \
     --from-literal=webhook.secret="$(openssl rand -hex 20)" && unset TOKEN
   ```

3. **Repository 만들기 (`team1`):**

   ```bash
   oc -n team1 apply -f - <<'EOF'
   apiVersion: pipelinesascode.tekton.dev/v1alpha1
   kind: Repository
   metadata:
     name: studypals
   spec:
     url: https://github.com/pnu-malhaevoca/studypals
     git_provider:
       secret:
         name: studypals-pac
         key: provider.token
       webhook_secret:
         name: studypals-pac
         key: webhook.secret
   EOF
   ```

   `concurrency_limit`은 넣지 않는다. 두 파이프라인이 쓰는 `cancel-in-progress`와 같이 쓸 수 없다 (PaC 문서).

4. **GitHub webhook:** 저장소 Settings → Webhooks → Add webhook
   - Payload URL: `oc -n openshift-pipelines get cm pipelines-as-code-info -o jsonpath='{.data.controller-url}'` 결과 (공개 저장소라 문서에는 적지 않는다)
   - Content type `application/json`, Secret은 2번의 `webhook.secret` 값 (`oc -n team1 get secret studypals-pac -o jsonpath='{.data.webhook\.secret}' | base64 -d`)
   - 이벤트: Commit comments, Issue comments, Pull requests, Pushes (PaC 문서의 목록 그대로)
   - webhook 방식에서는 `/retest` · `/ok-to-test` 댓글이 지원되지 않는다. 다시 돌리려면 새 커밋을 push한다
   - 웹 콘솔 Developer → Pipelines → Repositories → Create 화면이나 `tkn pac create repository`로 3 · 4번을 한 번에 해도 된다.
5. **확인:** 아무 `api/` 변경 PR을 열어 PR 화면에 status가 뜨는지 본다. 웹 콘솔 `team1` → Pipelines → PipelineRuns에서 단계별 로그를 볼 수 있다.
   - 2026-12-02 연결 완료. #34에 커밋을 올려 자동 실행 확인 (다섯 작업 성공, 3분)
   - 결과는 status와 함께 PR 댓글로도 남는다. 댓글은 토큰 주인 계정 이름으로 달린다 (지금은 팀원A). status 링크와 댓글에는 클러스터 콘솔 주소가 들어간다 (PaC가 자동으로 넣음)
6. **필수 체크 등록:** status 이름은 `Pipelines as Code CI / studypals-pr`이다. `main` Ruleset → Require status checks에 추가한다 ([CONTRIBUTING.md](../docs/CONTRIBUTING.md) 5장). 2026-12-02 등록함
   - 등록 전에 열린 PR에 `main`을 merge하라고 알린다. PR 파이프라인 도입 전에 딴 브랜치는 `.tekton/`이 없어 status가 안 올라와 막힌다
   - webhook 연결 전에 열린 PR은 status가 없어 막힌다. PR을 닫았다 다시 열면 PaC가 돈다
   - 클러스터 · PaC가 멈추거나 토큰이 만료되면 모든 머지가 막힌다. 관리자도 우회할 수 없으니 그때는 필수 체크를 잠시 뺀다

### 보안

- PR 코드(Gradle 빌드 스크립트, 테스트)가 `team1`의 `pipeline` SA로 실행된다. 이 SA는 `team1`에 `edit` 권한이 있다.
- PaC는 저장소 owner · collaborator · org 멤버(그리고 `OWNERS` 파일에 있는 사람)의 PR만 실행한다. 그 밖의 사람이 연 PR은 `Pending` status만 올라가고 돌지 않는다. webhook 방식이라 `/ok-to-test`로 허락할 수도 없으니, 필요하면 팀원이 코드를 읽어 본 뒤 자기 브랜치로 옮겨 PR을 다시 연다.
- `team1`에는 PaC 토큰(`studypals-pac`)과 `main`에 바로 push할 수 있는 Deploy key(`studypals-deploy-key`, 6장)가 있다. `pipeline` SA는 이 Secret들을 읽을 수 있으므로, 위 실행 제한이 곧 Secret 보호선이다.
- 테스트용 DB 비밀번호와 `JWT_SECRET`은 테스트 전용 값이다. 실제 Secret(`studyroom-secret`)은 쓰지 않는다.

## 3. webhook 없이 직접 돌려 보기

`oc login` 후 PaC 대신 `{{ }}` 자리를 직접 채워 만든다. 검사할 커밋은 GitHub에 push돼 있어야 한다 (`git-clone`이 GitHub에서 받는다).

```bash
sed -e 's|^  name: studypals-pr$|  generateName: studypals-pr-|' \
    -e 's|{{ repo_url }}|https://github.com/pnu-malhaevoca/studypals|' \
    -e "s|{{ revision }}|$(git rev-parse HEAD)|" \
    -e 's|{{ target_branch }}|main|' \
    .tekton/pull-request.yaml | oc -n team1 create -f -

oc -n team1 get pipelineruns -w
```

- 이미 `main`에 들어간 커밋은 `main`과 차이가 없어서 다섯 작업을 모두 건너뛴다. 전부 돌려 보려면 `target_branch`에 없는 브랜치 이름(예: `manual-full-check`)을 넣는다. 바뀐 파일 목록을 못 구하면 전부 검사하는 경로를 탄다.
- 아직 머지하지 않은 브랜치의 커밋은 `main` 그대로 두면 PR과 똑같이 바뀐 폴더만 돈다.

직접 만든 실행은 `max-keep-runs` 정리 대상이 아니므로 확인 후 `oc -n team1 delete pipelinerun <이름>`으로 지운다.

## 4. 로컬에서 같은 검사

```bash
# api: Docker가 있으면 Testcontainers로 DB를 띄운다
(cd api && ./gradlew test)

# vision
(cd vision && pip install -r requirements-dev.txt \
  && JWT_SECRET=c3R1ZHlwYWxzLWRldi1vbmx5LWp3dC1zZWNyZXQta2V5LTI1Ni1iaXRzLWxvbmc= python -m pytest)

# 차트: helm lint + 렌더링 계약 테스트 (helm이 PATH에 없으면 HELM_BIN=/경로/helm)
for e in dev prod; do helm lint charts/studypals --strict -f charts/studypals/values-$e.yaml; done
python -m venv /tmp/chart-venv && /tmp/chart-venv/bin/pip install -r tests/helm/requirements.txt \
  && /tmp/chart-venv/bin/python -m unittest discover -s tests/helm

# Containerfile 빌드 (podman build도 같다)
for c in api vision web; do docker build -f $c/Containerfile -t studypals-$c:check $c; done
```

파이프라인과 같은 sidecar 방식으로 `api` 통합 테스트를 돌리려면 DB를 따로 띄우고 `TEST_DB_URL`을 준다. 이 값이 있으면 Testcontainers를 쓰지 않는다.

```bash
docker run -d --name ci-pg -p 55432:5432 -e POSTGRESQL_USER=studypals \
  -e POSTGRESQL_PASSWORD=studypals -e POSTGRESQL_DATABASE=studypals quay.io/sclorg/postgresql-16-c9s:20250108
docker run -d --name ci-redis -p 56379:6379 quay.io/sclorg/redis-7-c9s:20250108

(cd api && TEST_DB_URL=jdbc:postgresql://127.0.0.1:55432/studypals TEST_DB_USERNAME=studypals \
  TEST_DB_PASSWORD=studypals TEST_REDIS_HOST=127.0.0.1 TEST_REDIS_PORT=56379 ./gradlew test)

docker rm -f ci-pg ci-redis
```

## 5. 한계

- Gradle · pip 캐시가 없어서 매번 의존성을 새로 받는다. `api`가 바뀐 PR은 테스트와 이미지 빌드에서 Gradle이 두 번 돈다.
- 작업 공간은 실행마다 1Gi PVC(`gp3-csi`)를 새로 만든다. PVC 생성 · 연결 시간이 실행마다 붙는다.
- `chart-test`는 실행마다 Helm 바이너리를 get.helm.sh에서 받는다. 받을 수 없으면 차트가 바뀐 PR의 검사가 실패한다.
- `chart-test`는 렌더링까지만 본다. 클러스터 서버 검증(`--dry-run=server`)과 실제 복호화는 머지 후 Argo CD 동기화에서 확인한다.

## 6. main 머지 파이프라인 ([push-main.yaml](push-main.yaml))

```mermaid
flowchart LR
    M["main push<br/>api/ · vision/ · web/ · admin/ 변경"] --> F["fetch-repository"]
    M --> V["version<br/>SHA 앞 7자리"]
    F --> B["api · vision · web · admin build<br/>buildah → team1 ImageStream"]
    V --> B
    B --> U["update-dev-values<br/>deploy 커밋 → main"]
    U -->|"Argo CD webhook"| D["team1-dev 반영"]
    U --> T["smoke-test-dev<br/>/api/version · /api/healthz"]
    D -.-> T
    T --> P["open-prod-pr<br/>Release/prod-&lt;태그&gt; PR"]
    P -->|"approve · 머지"| R["team1-prod 반영"]
```

- **언제 도나:** `main` push 중 `api/` · `vision/` · `web/` · `admin/`이 바뀐 것만 (`on-path-change`). 이 파이프라인이 올리는 `deploy` 커밋과 `Release/` 머지는 `charts/`만 바꾸므로 다시 돌지 않는다. 문서 머지도 돌지 않는다.
- **이미지:** 바뀐 서비스와 상관없이 네 이미지를 모두 같은 태그(`<SHA 7자리>`)로 빌드해 `team1`의 `studypals-{api,vision,web,admin}`에 push한다. web만 고쳐도 `/api/version`이 새 태그를 돌려줘야 관리자 대시보드 버전 표시와 M1 측정이 맞기 때문이다.
- **deploy 커밋:** 네 이미지가 다 올라간 뒤 `values-dev.yaml`의 태그 네 개와 맨 위 주석을 바꿔 `main`에 push한다. 메시지는 CONTRIBUTING 2장 형식이고, 본문에 M1용 정보를 남긴다.

  ```
  deploy : dev 이미지 태그 a1b2c3d

  Source-Commit: <머지 커밋 전체 SHA>
  Source-Committed-At: <머지 시각, UTC>
  ```

  - `main`이 그 사이 바뀌어 push가 거절되면 최신 `main`을 다시 받아 3번까지 다시 시도한다. `--force`는 쓰지 않는다.
  - 머지가 연달아 오면 앞선 실행은 취소된다(`cancel-in-progress`). 옛 실행이 늦게 끝나 새 태그를 덮어쓰는 일을 막는다.
- **dev 스모크 테스트 (`smoke-test-dev`, S3-8):** deploy 커밋 뒤 클러스터 안에서 `studyroom-api.team1-dev.svc:8080`을 1초마다 부른다.
  `/api/version`의 `appVersion` · `gitSha`가 새 태그로 **30번 연속** 나오면 `/api/healthz` 200을 확인하고 통과한다. 15분 안에 안 되면 실패하고 승격 PR을 열지 않는다.
  - `pipeline` SA는 `team1-dev`의 Deployment를 읽을 권한이 없어서 롤아웃 상태 대신 응답을 본다. 롤링 중에는 옛 파드도 요청을 받아 연속이 끊기므로, 30번 연속이면 옛 파드가 빠진 것으로 본다.
  - `/api/version`은 Route에서 막혀 있다. NetworkPolicy(#98)가 `team1`의 Tekton 파드(`tekton.dev/pipelineRun` 라벨) → api:8080을 연다.
  - healthz · version만 보므로 "뜨는지"만 확인한다. 기능 버그(예: M6의 방 목록 500)는 통과하므로 prod 승격은 사람이 PR에서 판단한다.
- **prod 승격 PR (`open-prod-pr`, S3-8):** 스모크 테스트를 통과한 태그로 `values-prod.yaml`의 web · api · vision 태그를 바꾼 `deploy : prod 이미지 태그 <태그>` 커밋을 `Release/prod-<태그>` 브랜치에 Deploy key로 push하고 PR을 연다.
  - 머지는 approve를 받아 사람이 한다. 머지하면 Argo CD가 prod에 반영한다 (약 1분, [argocd/README.md](../argocd/README.md)).
  - **최신 PR 하나만 남긴다:** 이 파이프라인이 연 이전 승격 PR(본문 첫 줄의 `<!-- studypals-auto-promote -->` 표시로 구분)은 "#N으로 대체" 문구를 붙여 닫고 브랜치를 지운다. 옛 PR이 나중에 머지되면 prod가 이전 버전으로 내려가기 때문이다. 사람이 직접 연 `Release/prod-*` PR은 건드리지 않는다.
  - prod가 이미 그 태그면 새 PR을 열지 않고 이전 자동 승격 PR만 닫는다. 같은 태그로 다시 돌리면 이미 있는 브랜치 · PR을 그대로 쓴다.
  - PR은 Pipelines as Code 토큰(`studypals-pac`의 `provider.token`, 2장)으로 연다. 그래서 **PR 작성자가 토큰 주인(팀원A)으로 나오고, 팀원A는 approve할 수 없다.** 다른 팀원이 approve한다.
  - 브랜치 · 제목 규칙은 손으로 열던 승격 PR(#23)과 같아 `rules` 검사를 통과한다. PR 파이프라인은 `chart-test`만 돈다.

### Deploy key 준비 (처음 한 번)

`main` 보호 규칙을 우회할 수 있는 건 Deploy key뿐이다 (Ruleset 우회 목록에 `DeployKey` 등록돼 있음, CONTRIBUTING 5장). 저장소 admin이 **자기 터미널에서** 실행한다. 개인키는 `team1` Secret에만 남기고 로컬 사본은 지운다.

```zsh
d=$(mktemp -d) && \
ssh-keygen -q -t ed25519 -N "" -C "studypals-ci" -f "$d/id_ed25519" && \
gh api meta --jq '.ssh_keys[] | "github.com " + .' > "$d/known_hosts" && \
gh api repos/pnu-malhaevoca/studypals/keys -F read_only=false \
  -f title="studypals-ci (Tekton main 파이프라인, team1 Secret studypals-deploy-key)" \
  -f key="$(cat "$d/id_ed25519.pub")" --jq '.id' && \
oc -n team1 create secret generic studypals-deploy-key \
  --from-file=id_ed25519="$d/id_ed25519" --from-file=known_hosts="$d/known_hosts" && \
rm -rf "$d"
```

- `known_hosts`는 GitHub이 공개한 호스트 키(`/meta` API)로 만들고, 파이프라인은 `StrictHostKeyChecking=yes`로 확인한다.
- 키를 바꾸거나 회수할 때는 저장소 Settings → Deploy keys에서 지우고 `oc -n team1 delete secret studypals-deploy-key` 후 다시 만든다.
- 파드는 임의 UID로 떠서 ssh가 사용자 정보를 못 찾는다(`No user exists for uid`). 스크립트가 `nss_wrapper`로 임시 passwd 항목을 만들어 해결한다.

### 직접 돌려 보기

webhook 없이 3장과 같은 방식으로 만든다. **실제로 이미지를 push하고 `main`에 deploy 커밋을 올려 dev가 바뀐다.**

```bash
sed -e 's|^  name: studypals-main$|  generateName: studypals-main-|' \
    -e 's|{{ repo_url }}|https://github.com/pnu-malhaevoca/studypals|' \
    -e "s|{{ revision }}|$(git rev-parse origin/main)|" \
    .tekton/push-main.yaml | oc -n team1 create -f -
```
