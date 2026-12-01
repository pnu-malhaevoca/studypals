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

## 동기화 정책

- `automated.selfHeal`: 클러스터에서 직접 바꾼 내용은 Git 상태로 되돌린다.
- `automated.prune`: 차트에서 빠진 리소스는 삭제한다. 삭제는 다른 리소스 적용 후에 한다 (`PruneLast`).
- `resources-finalizer`를 넣지 않았다. Application을 지워도 배포된 리소스와 PVC 데이터는 남는다.
- Helm의 `helm.sh/resource-policy: keep`은 Argo CD에 적용되지 않는다.
  차트에서 PVC 템플릿을 빼거나 이름을 바꾸면 prune으로 PVC가 삭제되니 주의한다.

## 최초 등록 (dev)

`team1-dev`에는 Helm으로 설치한 리소스가 이미 있다. Argo CD가 이를 그대로 이어받는다.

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

## 최초 등록 (prod)

차트가 만들지 않는 것을 먼저 준비한다.

```bash
# DB · Redis 비밀번호 등. 값은 저장소에 커밋하지 않는다.
oc create secret generic studyroom-secret -n team1-prod --from-literal=...

# team1 레지스트리의 이미지를 team1-prod에서 받을 수 있게 한다.
oc policy add-role-to-group system:image-puller system:serviceaccounts:team1-prod -n team1
```

그다음 `studypals-prod.yaml`을 dev와 같은 방법으로 등록하고 첫 SYNC 후 자동 동기화를 켠다.

## 배포 · 승격 · 롤백

- **dev 배포:** `values-dev.yaml`의 이미지 태그를 바꾸는 `deploy : dev 이미지 태그 <SHA>` 커밋을 PR로 머지한다.
- **prod 승격:** dev에서 확인한 같은 태그를 `values-prod.yaml`에 쓰는 PR을 머지한다.
- **롤백:** 해당 deploy 커밋을 `git revert`해 PR로 머지한다. Argo CD UI의 ROLLBACK은 자동 동기화를 끄므로 쓰지 않는다.

Argo CD는 약 3분마다 저장소를 확인한다. 머지 직후 바로 반영하려면 UI에서 **REFRESH**를 누른다.
