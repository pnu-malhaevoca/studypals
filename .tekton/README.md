# Tekton PR 파이프라인 (`S2-5`, #8)

`main` 대상 PR을 열거나 커밋을 올리면 Pipelines as Code(PaC)가 PR 브랜치의 [pull-request.yaml](pull-request.yaml)을 `team1`에서 실행하고, 결과를 PR의 commit status로 올린다. 이미지는 빌드만 확인하고 push하지 않는다. SHA 태그 push와 `values-dev.yaml` 갱신은 `main` 머지 파이프라인(TODO 3.3)이 맡는다.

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
```

| 작업 | 내용 | 이미지 / Task |
| --- | --- | --- |
| `fetch-repository` | PR 머리 커밋을 전체 기록과 함께 받는다 | 공용 Task `git-clone` (`openshift-pipelines`) |
| `changes` | `main`과 갈라진 지점부터 바뀐 파일을 보고 아래 작업을 돌릴지 정한다 | `ubi9/python-312` (git 포함) |
| `api-test` | `./gradlew test`. 통합 테스트는 Testcontainers 대신 sidecar DB에 붙는다 (`TEST_DB_URL`) | `ubi9/openjdk-21`, sidecar `sclorg/postgresql-16-c9s` · `sclorg/redis-7-c9s` (Helm 차트와 같은 이미지) |
| `vision-test` | `requirements-dev.txt` 설치 후 `pytest` | `ubi9/python-312` |
| `api-build` · `vision-build` · `web-build` | 각 `Containerfile` 빌드 (`SKIP_PUSH`) | 공용 Task `buildah` (`openshift-pipelines`) |

### 건너뛰기 규칙

| 바뀐 경로 | 도는 작업 |
| --- | --- |
| `api/` | `api-test`, `api-build` |
| `vision/` | `vision-test`, `vision-build` |
| `web/` | `web-build` |
| `.tekton/` | 전부 (파이프라인 정의 자체를 검증) |
| 그 밖 (`docs/`, `charts/`, `argocd/` 등) | 없음. 바로 통과 |

- 건너뛴 작업이 있어도 PipelineRun은 성공으로 끝나고 status도 성공으로 올라간다. 그래서 브랜치 보호 필수 체크로 걸어도 문서 PR이나 `Release/` PR(이미지 태그만 바꾸는 배포 · 롤백)은 clone과 변경 확인만 하고 통과해 M6 복구 시간을 크게 늘리지 않는다.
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
6. **필수 체크 등록:** 첫 실행 뒤 PR 화면에 뜨는 status 이름(PipelineRun 이름 `studypals-pr`이 들어간다)을 그대로 `main` Ruleset → Require status checks에 추가한다 ([CONTRIBUTING.md](../docs/CONTRIBUTING.md) 5장).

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

직접 만든 실행은 `max-keep-runs` 정리 대상이 아니므로 확인 후 `oc -n team1 delete pipelinerun <이름>`으로 지운다.

## 4. 로컬에서 같은 검사

```bash
# api: Docker가 있으면 Testcontainers로 DB를 띄운다
(cd api && ./gradlew test)

# vision
(cd vision && pip install -r requirements-dev.txt \
  && JWT_SECRET=c3R1ZHlwYWxzLWRldi1vbmx5LWp3dC1zZWNyZXQta2V5LTI1Ni1iaXRzLWxvbmc= python -m pytest)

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
- `charts/`만 바뀐 PR은 아무 검사도 돌지 않는다. Helm 렌더링 테스트(`tests/helm/`)를 붙이려면 `changes`에 `charts/` 규칙과 작업을 추가한다.

