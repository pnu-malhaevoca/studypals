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

## 현재 상태 (2026-12-01)

| Application | 동기화 | 이미지 태그 |
|---|---|---|
| `studypals-dev` | 자동 (`prune` · `selfHeal`) | `85f3b7e` (#22) |
| `studypals-prod` | 자동 (`prune` · `selfHeal`) | `85f3b7e` (#23) |

- `team1-dev`는 기존 Helm 리소스를 그대로 인수했고 Helm 릴리스 기록 Secret은 삭제했다.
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

그다음 `studypals-prod.yaml`을 그대로(자동 동기화 포함) 등록한다. 빈 네임스페이스라 인수할 리소스가 없다.
첫 기동 때 api가 postgres 준비 전에 떠서 DB 연결 거부로 몇 번 재시작할 수 있다. postgres가 뜨면 스스로 정상화된다.

## 배포 · 승격 · 롤백

- **dev 배포:** `values-dev.yaml`의 이미지 태그를 바꾸는 `deploy : dev 이미지 태그 <SHA>` 커밋을 PR로 머지한다.
- **prod 승격:** dev에서 확인한 같은 태그를 `values-prod.yaml`에 쓰는 PR을 머지한다.
- **롤백:** 해당 deploy 커밋을 `git revert`해 PR로 머지한다. Argo CD UI의 ROLLBACK은 자동 동기화를 끄므로 쓰지 않는다.

webhook으로 머지 즉시 변경을 감지한다. webhook이 실패하면(GitHub Settings → Webhooks → Recent Deliveries)
Argo CD는 약 3분 주기(+ jitter) 폴링으로 감지하므로, 급하면 UI에서 앱 **REFRESH**를 누른다.

## 측정 기록

머지 시각은 PR `mergedAt`, 감지는 새 파드 생성 시각, 완료는 web · api · vision 롤아웃 완료 시각이다.
아래는 모두 webhook 연결 전(폴링) 값이다.

| PR | 내용 | 머지 → 감지 | 머지 → 완료 |
|---|---|---|---|
| #20 | dev 배포 `2a08326` → `85f3b7e` | 2분 9초 | 3분 6초 |
| #21 | dev 롤백 (`git revert`) → `2a08326` | 1분 33초 | 약 2분 25초 |
| #22 | dev 재배포 → `85f3b7e` | 2분 3초 | 약 2분 55초 |
| #23 | prod 승격 `2a08326` → `85f3b7e` | 4분 22초 | 약 5분 15초 |

webhook 연결 후 첫 배포에서 다시 측정해 이 표에 추가한다.
