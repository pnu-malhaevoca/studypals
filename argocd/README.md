# Argo CD Application

`charts/studypals` 차트를 클러스터 Argo CD(OpenShift GitOps)로 배포하는 Application 정의다.
Git의 `main`이 배포 상태의 기준이다. 클러스터에서 `helm upgrade`나 `oc apply`로 앱 리소스를 직접 바꾸지 않는다.

| 파일 | AppProject | 대상 네임스페이스 | values |
|---|---|---|---|
| `studypals-dev.yaml` | `team1-dev` | `team1-dev` | `values-dev.yaml` |
| `studypals-prod.yaml` | `team1-prod` | `team1-prod` | `values-prod.yaml` |

AppProject 규칙 (Argo CD UI → Settings → Projects, 2026-12-01 확인):
소스 저장소 `*`, 대상은 `https://kubernetes.default.svc`의 같은 이름 네임스페이스 하나,
클러스터 범위 리소스 불가, `ResourceQuota` · `LimitRange` 불가. 공개 저장소라 Repositories 등록은 필요 없다.

팀 계정은 `openshift-gitops`에 `oc apply`할 권한이 없다. Application은 UI나 `argocd` CLI로 만든다.

## 현재 상태 (2026-12-02)

| Application | 동기화 | 이미지 태그 |
|---|---|---|
| `studypals-dev` | 자동 (`prune` · `selfHeal`) | main 머지 파이프라인 `deploy` 커밋이 갱신 (2026-12-17 `1a74861`) |
| `studypals-prod` | 자동 (`prune` · `selfHeal`) | 승격 PR 머지로 갱신 (2026-12-17 `1a74861`, #129. 그 전은 `54af3e0` #112, `85f3b7e` #23) |

- `team1-dev`는 기존 Helm 리소스를 그대로 인수했고 Helm 릴리스 기록 Secret은 삭제했다.
- dev 태그는 이제 Tekton main 머지 파이프라인이 `deploy` 커밋으로 바꾼다 ([.tekton/README.md](../.tekton/README.md) 6장). prod는 `Release/prod-<SHA>` PR로 올린다. dev 스모크 테스트를 통과하면 main 머지 파이프라인이 이 PR을 열어 주고, 사람이 approve해 머지한다 (S3-8).
- GitHub 저장소에 push webhook을 연결했다: `<Argo CD 주소>/api/webhook`, JSON, push 이벤트, secret 없음.
  Argo CD 쪽에 webhook secret이 설정돼 있지 않아 서명 없이 받는다.
  주소는 웹 콘솔 점 9개 메뉴 → **Cluster Argo CD**와 같은 호스트다. 공개 저장소라 여기에 적지 않는다.

## 동기화 정책

- `automated.selfHeal`: 클러스터에서 직접 바꾼 내용은 Git 상태로 되돌린다.
- `automated.prune`: 차트에서 빠진 리소스는 삭제한다. 삭제는 다른 리소스 적용 후에 한다 (`PruneLast`).
- `resources-finalizer`를 넣지 않았다. Application을 지워도 배포된 리소스와 PVC 데이터는 남는다.
- Helm의 `helm.sh/resource-policy: keep`은 Argo CD에 적용되지 않는다.
  차트에서 PVC 템플릿을 빼거나 이름을 바꾸면 prune으로 PVC가 삭제되니 주의한다.

## 최초 등록 (dev, 2026-12-01 완료)

`team1-dev`에는 Helm으로 설치한 리소스가 이미 있었다. Argo CD가 이를 그대로 이어받는다.
환경을 다시 구성할 때도 같은 순서를 따른다.

1. Argo CD UI → **+ NEW APP** → **EDIT AS YAML**에 `studypals-dev.yaml`을 붙여넣는다.
   첫 등록에서는 `syncPolicy.automated` 블록을 지우고 만든다.
2. Application이 `OutOfSync`로 보이면 **APP DIFF**로 바뀌는 내용을 확인한다.
   리소스 삭제 · 재생성이 없고 라벨 · annotation · 차트 수정분만 있어야 한다.
3. **SYNC**를 누른다. 리소스는 제자리에서 갱신되고 PVC 데이터는 유지된다.
4. `Synced` · `Healthy`를 확인한 뒤 **DETAILS → SYNC POLICY**에서
   **ENABLE AUTO-SYNC**, **PRUNE RESOURCES**, **SELF HEAL**을 켠다. 이제 저장소 파일과 같은 상태다.
5. 남은 Helm 릴리스 기록을 지운다. `helm uninstall`은 리소스까지 지우므로 쓰지 않는다.

   ```bash
   oc delete secret -n team1-dev -l owner=helm,name=studypals-dev
   ```

## 최초 등록 (prod, 2026-12-01 완료)

차트가 만들지 않는 것을 먼저 준비한다. Secret 값은 dev와 다른 prod 전용 값을 쓴다.

```bash
# POSTGRESQL_USER · POSTGRESQL_PASSWORD · POSTGRESQL_DATABASE · REDIS_PASSWORD · JWT_SECRET(표준 Base64)
# 값은 저장소에 커밋하지 않는다.
oc create secret generic studyroom-secret -n team1-prod --from-env-file=<로컬 임시 파일>

# team1 레지스트리의 이미지를 team1-prod에서 받을 수 있게 한다.
oc policy add-role-to-group system:image-puller system:serviceaccounts:team1-prod -n team1
```

이 Secret은 2026-12-11에 Git에서 관리하는 SealedSecret(`values-prod.yaml`)으로 전환했다([docs/SECRETS.md](../docs/SECRETS.md) 4.2). 클러스터를 새로 만들어 다시 등록할 때는 위 명령 대신 같은 문서 4.3을 따른다.

그다음 `studypals-prod.yaml`을 그대로(자동 동기화 포함) 등록한다. 빈 네임스페이스라 인수할 리소스가 없다.
첫 기동 때 api가 postgres 준비 전에 떠서 DB 연결 거부로 몇 번 재시작할 수 있다. postgres가 뜨면 스스로 정상화된다.

## 배포 · 승격 · 롤백

- **dev 배포:** `values-dev.yaml`의 이미지 태그를 바꾸는 `deploy : dev 이미지 태그 <SHA>` 커밋을 PR로 머지한다.
- **prod 승격:** dev에서 확인한 같은 태그를 `values-prod.yaml`에 쓰는 PR을 머지한다. 앱 코드가 머지되면 파이프라인이 이 PR을 자동으로 연다([.tekton/README.md](../.tekton/README.md) 6장). 직접 열 때도 형식은 같다.
- **롤백:** 해당 deploy 커밋(이미지 태그 변경)을 `git revert`해 PR로 머지한다. 원인 코드의 머지를 revert하면 이미지를 다시 빌드해 복구가 몇 분 늦어진다(아래 7단계). 원인을 고친 코드는 롤백 뒤 따로 머지한다. Argo CD UI의 ROLLBACK은 자동 동기화를 끄므로 쓰지 않는다.

webhook으로 머지 즉시 변경을 감지한다. webhook이 실패하면(GitHub Settings → Webhooks → Recent Deliveries)
Argo CD는 약 3분 주기(+ jitter) 폴링으로 감지하므로, 급하면 UI에서 앱 **REFRESH**를 누른다.

## 반영 시간 측정과 webhook 도입 과정

M6(복구 시간)는 "revert PR 머지 → 이전 버전으로 복구"까지의 시간이라, Argo CD가 머지를 얼마나 빨리 반영하는지가 핵심이다.
아래는 그 시간을 재고 목표와 구성을 조정한 순서다.

### 측정 방법

- **머지:** PR의 `mergedAt` (GitHub)
- **감지:** Argo CD가 동기화해 새 파드가 생성된 시각 (`oc get pods`의 `creationTimestamp`)
- **완료:** web · api · vision `oc rollout status`가 모두 끝난 시각 (5초 간격 확인이라 "약"으로 표기)

### 1단계: 폴링만으로 측정 (dev)

Argo CD 기본 설정은 약 3분마다 저장소를 확인하는 폴링이다. 처음에는 이 상태로 dev 배포 · 롤백을 재봤다.

| PR | 내용 | 머지 → 감지 | 머지 → 완료 |
|---|---|---|---|
| #20 | dev 배포 `2a08326` → `85f3b7e` | 2분 9초 | 3분 6초 |
| #21 | dev 롤백 (`git revert`) → `2a08326` | 1분 33초 | 약 2분 25초 |
| #22 | dev 재배포 → `85f3b7e` | 2분 3초 | 약 2분 55초 |

- 감지 시간이 머지 시점에 따라 0 ~ 3분 사이에서 들쭉날쭉했고, 반영 단계만으로 당시 M6 목표(3분)를 거의 다 썼다.
- M6에는 알림(목표 1분), revert PR 작성 · `rules` 검사 · 리뷰 승인도 포함되므로 3분은 맞출 수 없다고 판단했다.

### 2단계: 목표 조정과 대안 검토

- **M6 목표를 3분 → 5분으로 완화하기로 했다 (팀 합의, 2026-12-01).** 3분은 과목 요구가 아니라 팀이 PRD에서 정한 값이라고 봤다.
  이 결정은 6단계에서 철회했다.
- **폴링 주기 단축은 제외했다.** 주기(`timeout.reconciliation`)는 앱별이 아니라 공용 Argo CD 인스턴스 전체 설정이다.
  팀 계정은 `openshift-gitops` 조회 권한도 없고, 줄이면 모든 팀의 Git 조회 부하가 늘어난다.
  줄여도 "주기만큼 기다림"이라는 구조는 그대로다.
- 이 시점에는 5분이면 폴링으로 충분하다고 보고 webhook은 미뤘다.

### 3단계: prod 승격에서 5분도 초과

| PR | 내용 | 머지 → 감지 | 머지 → 완료 |
|---|---|---|---|
| #23 | prod 승격 `2a08326` → `85f3b7e` | 4분 22초 | 약 5분 15초 |

- 감지에만 4분 22초가 걸려 반영 단계 하나로 완화한 5분 목표마저 넘었다.
- 폴링 주기 3분에 jitter(기본 최대 약 1분의 무작위 지연)가 더해져 최악의 경우 감지까지 4분 가까이 걸릴 수 있다.
  (공용 Argo CD 설정은 직접 볼 수 없어 문서 기준 추정)
- 폴링으로는 5분도 보장할 수 없다고 판단해 webhook을 시도했다.

### 4단계: webhook 연결 (2026-12-01)

1. 웹 콘솔의 Cluster Argo CD 링크에서 Argo CD 호스트를 확인했다.
2. 서명 없는 GitHub `ping` 형식 요청을 `<Argo CD 주소>/api/webhook`에 직접 보내 200을 받았다.
   Argo CD 쪽에 webhook secret이 설정돼 있지 않다는 뜻이라 조교 문의 없이 진행했다.
3. 저장소 Settings → Webhooks에 등록했다: push 이벤트, JSON, secret 없음, SSL 검증 켬.
   저장소 admin 권한으로 직접 등록했고, 주소는 공개 저장소라 문서에 적지 않는다.
4. 등록 직후 GitHub `ping` 전달 200 OK (11:15:12Z), 이어서 기능 브랜치 push 전달도 200 OK (11:17:38Z).
   `main`이 아닌 브랜치 push는 Argo CD가 받기만 하고 무시한다.

**부하와 보안 검토**

- **부하:** push 한 번에 몇 KB짜리 JSON 요청 1건이다. 머지 한 번이면 `main` push와 브랜치 삭제 push로 보통 2건이고, 처리 시간은 0.5 ~ 0.8초였다.
  Argo CD는 이 저장소를 보는 앱(dev · prod 2개)만 Git을 다시 확인한다. webhook을 붙여도 3분 폴링은 그대로 돌아 부하가 약간 늘지만,
  모든 팀의 앱이 주기적으로 Git을 확인하는 폴링에 비하면 무시할 수 있는 수준이다. 공용 폴링 주기를 줄이는 것과 반대 방향이다.
- **보안:** Argo CD에 webhook secret이 없어 GitHub가 아닌 곳에서도 이 주소로 요청을 보낼 수 있다.
  하지만 webhook이 할 수 있는 일은 "Git을 다시 확인"뿐이고, 배포 내용은 여전히 저장소 `main`이 정하므로 배포를 바꾸거나 망가뜨릴 수 없다.
  secret 없음은 공용 Argo CD 설정이라 우리 webhook 때문에 새로 생긴 위험이 아니다.
  막으려면 조교에게 webhook secret 설정을 요청하고, 같은 값을 저장소 webhook의 Secret에 넣는다.

### 5단계: webhook 연결 후 측정

폴링 값과 비교하려고 #21 · #22와 같은 롤백 → 재배포를 다시 했다. 이번에는 머지 시각을 3초, 이미지 변경을 1초 간격으로 확인했다.

| PR | 내용 | 머지 | webhook 전달 | 머지 → 감지 | 머지 → 완료 |
|---|---|---|---|---|---|
| #25 | dev 롤백 (`git revert`) → `2a08326` | 11:22:41Z | 11:22:43Z (200) | 7초 | 1분 0초 |
| #26 | dev 재배포 → `85f3b7e` | 11:25:17Z | 11:25:19Z (200) | 7초 | 59초 |

- 두 번 모두 머지 2초 뒤 webhook이 전달됐고, 7초 뒤 새 파드가 생성됐다. #26 후 내부 `/api/version` = `85f3b7e`.
- postgres · redis · PVC 변화 없음, 외부 `/` · `/api/healthz` · `/vision/healthz` 200 유지.

### 6단계: M6 목표 3분 유지 (2026-12-01)

- 목표 아웃컴은 최대한 바꾸지 말라는 지도에 따라 2단계의 5분 완화를 철회하고 **M6 복구 3분 이내**를 그대로 유지했다.
  `docs/PRD.md` · `docs/TODO.md` · `docs/CONTRIBUTING.md`도 3분으로 되돌렸다.
- 목표를 바꾸는 대신 구성을 바꿔 맞추는 쪽으로 정리했다. webhook으로 반영 단계를 약 1분으로 줄인 것(5단계)이 그 근거다.

### 결론

| | 머지 → 감지 | 머지 → 완료 |
|---|---|---|
| 폴링 (#20 ~ #23) | 1분 33초 ~ 4분 22초 (머지 시점에 따라 달라짐) | 약 2분 25초 ~ 5분 15초 |
| webhook (#25, #26) | 7초 | 약 1분 |

- webhook으로 감지 대기가 사라져 반영 시간이 약 1분으로 일정해졌다. 남은 1분은 web · api · vision 롤링 교체 시간이다.
- M6(3분) = 알림(목표 1분) + revert PR 작성 · `rules` 검사(실측 4 ~ 11초) · 리뷰 승인 + 반영(약 1분)이다.
  알림과 반영을 빼면 revert PR부터 머지까지 남는 시간은 약 1분이다. 폴링(반영 최대 약 5분 15초)으로는 불가능했고, webhook으로 가능해졌지만 빠듯하다.
- 그래서 시연 · 실제 롤백 때는 다음을 지킨다.
  - 리뷰어 1명이 대기한다 (`docs/CONTRIBUTING.md` 4장 한계).
  - 되돌릴 deploy 커밋을 바로 찾을 수 있게 `deploy : <환경> 이미지 태그 <SHA>` 커밋 규칙을 지킨다.
  - `git revert <커밋>` → `Release/<환경>-<돌아갈 SHA>` push → PR 생성까지 미리 연습해 둔다.
- webhook이 실패하면 폴링으로 되돌아가 최대 4분 가까이 걸릴 수 있다. 롤백 때는 Recent Deliveries를 확인하고 필요하면 앱 **REFRESH**를 누른다.

### 7단계: 에러 버전으로 M6 측정 (2026-12-10)

방 목록 조회가 500을 내는 버전을 dev에 배포하고, 5xx 알림을 받은 뒤 되돌렸다. 자세한 시각은 [docs/PRD.md](../docs/PRD.md) 3장과 `docs/measurements/after/m6*-timeline.tsv`.

| 롤백 방식 | revert PR 생성 → 머지 | revert 머지 → 복구 | 알림 → 복구 |
|---|---|---|---|
| 원인 코드 머지를 revert (#86) | 3분 1초 (api 테스트 대기) | 3분 58초 (main 파이프라인이 이미지 재빌드) | 7분 33초 |
| 이미지 태그 변경을 revert (#91) | 51초 (코드 변경이 없어 테스트 건너뜀) | 58초 (Argo CD 동기화만) | **2분 4초** |

- CI(Tekton)가 붙은 뒤로 코드 revert는 빌드 · 테스트를 다시 거쳐 3분을 넘는다. 태그 revert는 5단계(#25, 1분 0초)와 같은 경로라 목표 안에 들어온다.
- 알림은 5xx 비율 1% 초과 30초 뒤 울렸고 메일은 같은 분에 왔다. 해제(RESOLVED) 메일도 온다.
