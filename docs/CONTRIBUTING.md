# Git 전략

StudyPals 팀 브랜치 · 커밋 · PR · 배포 규칙. GitOps 배포 환경에 맞춰 다음과 같이 운영한다.

- `develop` 없이 `main` 원브랜치로 간다 (1장)
- 이미지 태그 변경용 `deploy` 커밋 타입 추가 (2장, 4장)

## 0. 요약

```bash
# 클론 후 최초 1회: 커밋 훅 활성화
git config core.hooksPath .githooks

# 이슈 "[FEATURE] 버전 API 추가"(#12) 생성 후 — 이슈 · 브랜치 · PR은 같은 설명을 쓴다
git switch main && git pull
git switch -c "Feature/#12_버전-API-추가"
git commit -m "feat : /api/version 엔드포인트 추가"
git push -u origin "Feature/#12_버전-API-추가"

# PR 제목: Feature/#12 버전 API 추가  (브랜치 이름의 _ · -를 띄어쓰기로)
# 리뷰어 1명 approve → 작성자가 직접 머지 (merge commit 또는 rebase)
```

브랜치 이름에 `#`이 들어가서 zsh 등에선 따옴표로 감싸야 안 씹힌다.

## 1. 브랜치

| 브랜치 | 용도 |
|---|---|
| `main` | 기본 브랜치. ArgoCD가 여기 있는 `values-dev.yaml` · `values-prod.yaml` 보고 배포함 |
| `타입/#이슈번호_설명` | 작업 브랜치. `main`에서 따서 PR 머지 후 삭제 |
| `Release/{dev\|prod}-<SHA 7자리>` | 이미지 태그만 바꾸는 수동 배포 · 승격 · 롤백용 PR (4장) |

- 타입은 이슈 템플릿과 맞춰 `Feature` · `Bug` · `Refactor` (첫 글자 대문자)
- `#이슈번호_` 뒤에 설명 붙이고 띄어쓰기는 `-`로 쓴다
- 예: `Feature/#12_버전-API-추가`, `Bug/#20_하트비트-15초-공백-수정`, `Refactor/#31_방-목록-캐시-분리`

### 이슈 · 브랜치 · PR 이름 맞추기

이슈 제목의 설명을 브랜치와 PR에 그대로 쓴다. PR 검사가 셋이 맞는지 확인한다.

| | 형식 | 예 |
|---|---|---|
| 이슈 | `[TYPE] 설명` (이슈 템플릿 머리말 그대로) | `[FEATURE] 버전 API 추가` |
| 브랜치 | `Type/#이슈번호_설명` (띄어쓰기 → `-`) | `Feature/#12_버전-API-추가` |
| PR | `Type/#이슈번호 설명` | `Feature/#12 버전 API 추가` |

- 설명에는 `-` · `_`를 쓰지 않는다. 띄어쓰기와 구분이 안 돼서 PR 제목에서 공백으로 바뀐다.
- git 브랜치 이름에 못 쓰는 문자(`~ ^ : ? * [ \`)도 설명에 넣지 않는다.
- 이슈 제목을 나중에 고쳤다면 PR 제목을 다시 저장하거나 새로 push해서 검사를 다시 돌린다 (이슈 수정만으로는 검사가 다시 돌지 않는다).

**`develop` 안 쓰는 이유:** dev/prod 분리는 브랜치가 아니라 `values-dev.yaml` · `values-prod.yaml` 파일로 한다([PRD.md 7.2](PRD.md#72-배포-흐름)). `main` 머지 = dev 자동 배포라 `develop`을 두면 배포 단계만 늘어나고 하루 10회 배포 목표(M2)에도 안 맞는다.

## 2. 커밋 메시지

```
타입 : 설명
```

콜론(`:`) 앞뒤로 공백 한 칸씩 둔다.

| 타입 | 언제 쓰나 |
|---|---|
| `feat` | 새 기능 (매니페스트 · Helm 템플릿 · 파이프라인 추가 포함) |
| `fix` | 버그 수정 |
| `refactor` | 동작 변화 없는 코드/구조 정리 |
| `test` | 테스트 추가 · 수정 |
| `docs` | 문서 (README, `docs/`) |
| `style` | 포맷팅, 정렬 등 의미 변화 없는 수정 |
| `perf` | 성능 개선 |
| `chore` | 빌드 설정, 의존성, 템플릿 등 기타 잡무 |
| `deploy` | `values-*.yaml` 이미지 태그 변경 (4장) |

- 설명은 한국어 명사형("~ 추가", "~ 수정")으로 끝내고 마침표는 안 찍는다.
- 커밋 하나에 작업 하나만 담는다. 기능 · 테스트 · 문서는 각각 쪼개서 커밋.
- `git merge` · `git revert` 자동 메시지(`Merge ...`, `Revert "..."`)는 손대지 않고 그대로 둔다.

```
feat : /api/version 엔드포인트 추가
test : /api/version 응답 테스트 추가
fix : 방 정원 초과 시 좌석 중복 배정 수정
deploy : dev 이미지 태그 a1b2c3d
```

### Co-authored-by 금지

커밋 메시지에 `Co-authored-by:` 줄을 넣지 않는다. Claude Code, Copilot 등 AI 도구가 자동으로 붙이는 것도 설정에서 끄거나 커밋 전에 지워야 한다. 로컬 훅이랑 PR 검사에서 다 걸린다.

## 3. PR · 리뷰

- **PR 제목:** 브랜치 이름에서 `_` · `-`를 띄어쓰기로 바꾼 것 (예: `Feature/#12_버전-API-추가` → `Feature/#12 버전 API 추가`, 1장 표). PR 검사가 정확히 일치하는지 확인하고, 제목을 고치면 검사가 다시 돈다. GitHub Revert 버튼으로 만든 PR만 자동 제목(`Revert ...`)을 그대로 쓴다.
- 본문은 PR 템플릿 양식대로 채우고 `close: #이슈번호`로 이슈 연결한다.
- **리뷰어 1명 이상 approve 후 작성자가 직접 머지한다.**
- **필수 체크 두 개가 모두 성공해야 머지된다:** `rules`(PR 규칙 검사)와 `Pipelines as Code CI / studypals-pr`(Tekton PR 파이프라인, 2026-12-02 추가). main 머지 파이프라인은 테스트 없이 빌드해 dev에 올리므로 테스트는 PR에서 걸러야 한다. 문서만 바뀐 PR은 검사를 건너뛰고 1분 안에 성공으로 뜬다.
  - Tekton 검사를 다시 돌리려면 새 커밋을 올리거나 PR을 닫았다 다시 연다. webhook 방식이라 `/retest` 댓글은 안 된다.
  - Tekton status가 안 뜨면 브랜치에 `.tekton/pull-request.yaml`이 있는지 본다. 없으면(PR 파이프라인 도입 전에 딴 브랜치) `main`을 merge한다.
- approve 받은 뒤 추가 커밋을 올려도 재승인 없이 머지할 수 있다. 다만 리뷰 반영 수준을 넘어가는 큰 수정이면 다시 봐달라고 요청한다.
- **머지 방식은 Merge commit 또는 Rebase and merge만 쓴다.** Squash merge는 GitHub가 다른 사람 계정을 `Co-authored-by`로 박아버리고 커밋 기록도 뭉개져서 꺼뒀다. 커밋 여러 개를 통째로 되돌릴 일 있으면 Merge commit이 편하다 (`git revert -m 1 <머지 커밋>`).
- `main`이랑 충돌 나면 작업 브랜치로 `main`을 merge해서 푼다. 머지 커밋이 생기면 GitHub에서 Rebase merge가 막히니 그때는 Merge commit으로 합친다.
- PR 화면의 "Commit suggestion" 버튼은 쓰지 않는다. 누르면 `Update 파일명` 제목에 제안자 `Co-authored-by`가 붙어서 PR 검사에 바로 걸린다. 로컬에서 고쳐서 커밋한다.
- 커밋 메시지 고치느라 히스토리 바꿨으면 자기 작업 브랜치에서만 `git push --force-with-lease` 쓴다. `main`은 force push 막혀 있다.
- 머지 끝난 브랜치는 자동 삭제된다.

## 4. CI/CD 흐름

```mermaid
flowchart LR
    I["이슈"] --> B["작업 브랜치"]
    B --> PR["PR<br/>규칙 검사 · 테스트<br/>approve 1명"]
    PR -->|"머지"| M["main"]
    M -->|"이미지 빌드<br/>SHA 태그"| D["deploy 커밋<br/>values-dev.yaml"]
    D -->|"ArgoCD 자동 동기화"| DEV["ROSA dev"]
    DEV -->|"스모크 테스트 통과"| P["deploy 커밋<br/>values-prod.yaml"]
    P -->|"ArgoCD"| PROD["ROSA prod"]
```

1. **PR 오픈 시** GitHub Actions `PR 규칙 검사`가 브랜치명, PR 제목, 이슈 제목, 커밋 메시지, Co-authored-by를 확인한다. Tekton PR 파이프라인([.tekton/](../.tekton/README.md))은 바뀐 경로에 따라 `./gradlew test`, `pytest`, Containerfile 빌드를 확인하고, 결과를 status `Pipelines as Code CI / studypals-pr`와 PR 댓글로 남긴다 (2026-12-02 webhook 연결).
2. **`main` 머지 시** Tekton([.tekton/push-main.yaml](../.tekton/push-main.yaml))이 `main` 최신 SHA 태그로 이미지를 빌드·푸시하고, `values-dev.yaml` 태그를 바꾸는 `deploy : dev 이미지 태그 <SHA>` 커밋을 `main`에 바로 올린다. ArgoCD가 이걸 보고 dev를 맞춘다.
   - `deploy` 커밋은 코드 변경이 아니므로 CI 트리거에서 제외해 무한 빌드를 막는다. `api/` · `vision/` · `web/` · `admin/`이 바뀐 push에만 돌게 해서, `charts/`만 바꾸는 `deploy` 커밋과 `Release/` 머지는 걸리지 않는다.
   - CI는 `main` 보호 규칙을 우회해 push해야 하므로 Ruleset Bypass에 등록된 **Deploy key**(쓰기 권한 SSH 키)를 쓴다 (5장 참고). 개인 토큰(PAT)은 Bypass 대상이 아니라서 push가 막힌다. 머지가 겹쳐 push 거절당하면 `git pull --rebase` 후 다시 올리고 `--force`는 안 쓴다.
   - 파이프라인이 실패하거나 멈췄을 때는 예전처럼 `oc start-build`로 빌드한 뒤 같은 `deploy` 커밋을 `Release/dev-<SHA>` 브랜치 PR로 올린다.
3. **prod 승격:** Sprint 2에는 `Release/prod-<SHA>` 브랜치에서 `deploy : prod 이미지 태그 <SHA>` 커밋을 PR로 올려 approve 받아 머지한다. Sprint 3부터는 dev 스모크 테스트(`/api/healthz`, `/api/version`)를 통과하면 main 머지 파이프라인이 이 PR을 자동으로 연다. 머지는 그대로 approve를 받아 사람이 한다. 파이프라인이 연 이전 승격 PR은 새 PR이 열릴 때 닫힌다 ([.tekton/README.md](../.tekton/README.md) 6장).
4. **롤백:** 문제 된 `deploy` 커밋을 `git revert`해서 `Release/{dev|prod}-<돌아갈 SHA>` 브랜치로 PR 올린다. ArgoCD가 이전 태그로 되돌린다.
   - ArgoCD 기본 Git 폴링 주기는 약 3분(+ jitter)이라 변경 감지에만 최대 4분 가까이 걸린다 (2026-12-01 폴링 실측: dev 머지 → 반영 완료 2분 25초 ~ 3분 6초, prod 승격 #23은 감지에만 4분 22초). M6(3분 내 복구)를 맞추려고 GitHub push webhook을 Argo CD에 연결했다 (2026-12-01). webhook이 실패하면 Argo CD UI에서 앱 **REFRESH**를 눌러 바로 감지시킨다.
   - **한계:** `main` 보호 규칙상 롤백용 `Release/` PR도 `PR 규칙 검사` 액션 실행, Tekton PR 파이프라인(`charts/`만 바뀌어 검사를 건너뛰는 경로, 2026-12-02 실측 31초), 리뷰어 1명 approve를 거쳐야 머지된다. 시연 때는 리뷰어가 바로 대기해서 3분 안에 맞출 수 있지만, GitHub Actions 큐 지연이나 리뷰어 부재가 겹치면 3분을 넘길 수 있는 어쩔 수 없는 한계가 있다.

## 5. 규칙 강제 장치

| 장치 | 막는 것 | 설정 |
|---|---|---|
| 로컬 훅 `.githooks/commit-msg` | 커밋 형식 위반, Co-authored-by | 클론 후 `git config core.hooksPath .githooks` |
| `PR 규칙 검사` (`.github/workflows/pr-rules.yml`) | 브랜치명, PR 제목, 이슈 제목, 커밋 메시지, Co-authored-by | 자동 (`main` 대상 PR) |
| Tekton PR 파이프라인 (`.tekton/pull-request.yaml`) | 테스트 실패, Containerfile 빌드 깨짐 | 자동 (`main` 대상 PR, status `Pipelines as Code CI / studypals-pr`). 필수 체크 (2026-12-02 등록) |
| `main` 브랜치 보호 | 직접 push, approve 없는 머지, 체크 실패 PR 머지 | 아래 표 |

`main` 브랜치 보호 (Settings → Rules → Rulesets)

| 항목 | 값 |
|---|---|
| Require a pull request before merging | 켜기, Required approvals **1**, Allowed merge methods: Merge · Rebase. Dismiss stale approvals는 끄기 (approve 후 추가 커밋 시 재승인 불필요) |
| Require status checks to pass | `rules` (PR 규칙 검사), `Pipelines as Code CI / studypals-pr` (Tekton PR 파이프라인, 2026-12-02 추가). 클러스터나 PaC가 멈추거나 PaC 토큰이 만료되면(2027-01-01) 모든 머지가 막히므로 그때는 이 체크를 잠시 뺀다 ([.tekton/README.md](../.tekton/README.md) 2장) |
| Block force pushes, Restrict deletions | 켜기 |
| Bypass list | **Deploy key**. CI가 `deploy` 커밋을 `main`에 바로 올릴 때만 쓴다. 2026-12-02 쓰기 권한으로 등록했고(조직 설정에서 Deploy key 허용을 켬), 개인키는 `team1` Secret `studypals-deploy-key`에만 있다 ([.tekton/README.md](../.tekton/README.md) 6장) |

저장소 설정 (Settings → General → Pull Requests)

- Allow merge commits · Allow rebase merging 켜고, Allow squash merging 끄기
- Automatically delete head branches 켜기

2026-11-30 기준 Ruleset(`main 보호`) 적용 상태. 관리자도 우회 불가로 잠가둬서 본인 PR도 팀원 1명 approve 받아야 머지된다. 우회는 CI용 Deploy key만 허용한다.
