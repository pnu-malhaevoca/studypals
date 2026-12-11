# Secret 관리

확인일 2026-12-11 · 관련 이슈 #32

클러스터에 필요한 비밀값의 목록과 관리 방법이다. 값은 적지 않는다.
Secret을 새로 만들거나 관리 방식을 바꾸면 1장 표를 같이 고친다.

## 1. 목록

| Secret | 네임스페이스 | 키 | 쓰는 곳 | 관리 방식 | 원본 |
|---|---|---|---|---|---|
| `studyroom-secret` | `team1-dev` | `POSTGRESQL_USER` · `POSTGRESQL_PASSWORD` · `POSTGRESQL_DATABASE` · `REDIS_PASSWORD` · `JWT_SECRET`, 선택 `INTERNAL_API_TOKEN`(#59) | api · vision · postgres · redis, admin(`INTERNAL_API_TOKEN`만) | Sealed Secrets (Argo CD) | [values-dev.yaml](../charts/studypals/values-dev.yaml) `sealedSecret` |
| `studyroom-secret` | `team1-prod` | 위와 같음 (값은 다름, `INTERNAL_API_TOKEN` 없음) | api · vision · postgres · redis (prod는 admin이 꺼져 있다) | Sealed Secrets (Argo CD) | [values-prod.yaml](../charts/studypals/values-prod.yaml) `sealedSecret` |
| `studyroom-admin-secret` | `team1-dev` | `ADMIN_USERNAME` · `ADMIN_PASSWORD` · `ADMIN_SESSION_SECRET` | 관리자 대시보드(admin) 로그인 · 세션 | 손으로 만듦 (차트 `admin.existingSecret`) | [charts/studypals/README.md](../charts/studypals/README.md) 관리자 대시보드 |
| `studypals-pac` | `team1` | `provider.token` · `webhook.secret` | Pipelines as Code (PR 검사, commit status) | 손으로 만듦 | [.tekton/README.md](../.tekton/README.md) 2장 |
| `studypals-deploy-key` | `team1` | `id_ed25519` · `known_hosts` | main 머지 파이프라인의 `values-dev.yaml` 태그 커밋 | 손으로 만듦 | [.tekton/README.md](../.tekton/README.md) 6장 |
| `studypals-grafana-admin` | `team1` | `GF_SECURITY_ADMIN_USER` · `GF_SECURITY_ADMIN_PASSWORD` | Grafana 로그인 | 손으로 만듦 | [k8s/monitoring/README.md](../k8s/monitoring/README.md) |
| `studypals-alertmanager-smtp` | `team1` | `password` (Gmail 앱 비밀번호) | 알림 메일 | 손으로 만듦 | [alertmanager-email.yaml.example](../k8s/monitoring/alertmanager-email.yaml.example) |

`studyroom-secret` 말고는 Sealed Secrets로 바꾸지 않고 손으로 관리한다 (2026-12-11 결정).

- `team1`의 4개는 Argo CD가 배포하지 않는다. SealedSecret으로 바꿔도 `oc apply`는 손으로 해야 하고, 값을 바꿀 때 단계만 늘어난다.
- `studyroom-admin-secret`은 차트가 앱 Secret만 봉인할 수 있어서, 바꾸려면 차트 설정과 테스트를 새로 만들어야 한다.
- 컨트롤러 개인키를 백업하지 않으므로 클러스터를 새로 만들면 저장소의 암호문은 쓸 수 없다(4.3). Git에 넣어도 백업이 되지 않는다.

만료 · 교체가 필요한 것

- `studypals-pac`의 `provider.token`: GitHub fine-grained 토큰, 팀원A 발급, **만료 2027-01-01**. 만료되면 PR 검사 결과가 올라오지 않는다.
- `studypals-deploy-key`: 만료는 없지만 `main` 보호를 우회해 push할 수 있다. 유출이 의심되면 바로 교체한다.

관리하지 않는 것 (클러스터나 오퍼레이터가 만든다)

- `*-dockercfg-*`: ServiceAccount마다 OpenShift가 만든다.
- `pac-gitauth-*`: PipelineRun마다 Pipelines as Code가 만들고 같이 지운다.
- `alertmanager-studypals-*` · `prometheus-studypals-*` · `studypals-self-scrape`: 모니터링 오퍼레이터가 만든다.
- `studypals-grafana-platform-token`: 정의는 [grafana-platform-rbac.yaml](../k8s/monitoring/grafana-platform-rbac.yaml)에 있고 토큰 값은 쿠버네티스가 채운다.

CI · 로컬의 테스트 값(`.tekton/pull-request.yaml`, `api/src/test/resources/application.yml`, README의 `JWT_SECRET`)은 공개해도 되는 테스트 전용 값이라 그대로 커밋한다. 실제 Secret 값과 같게 쓰지 않는다.

## 2. 저장소에서 확인하는 법

SealedSecret은 값만 암호문이고 이름 · 네임스페이스 · 키 이름은 평문이다.

```bash
# 차트로 관리하는 Secret (환경별 values 파일)
git grep -n -A2 "^sealedSecret:" -- charts/studypals/values-*.yaml
# 차트 밖에서 관리하는 SealedSecret 파일
git grep -l "kind: SealedSecret"
```

저장소로 알 수 없는 것과 확인 방법

| 알고 싶은 것 | 방법 |
|---|---|
| 실제 값 | 저장소로는 알 수 없다. 권한 있는 사람이 `oc -n <ns> extract secret/<이름> --to=-` |
| 클러스터가 Git과 같은지 | `oc -n <ns> get sealedsecret <이름> -o jsonpath='{.status.conditions}'`에서 `Synced=True`. Secret을 손으로 고쳐도 컨트롤러가 1분 안에 Git 값으로 되돌린다 (2026-12-07 확인) |
| 암호문이 이 클러스터 키로 풀리는지 | 적용 후 `Synced=True`로 본다. `kubeseal --validate`는 팀 권한이 없어 쓸 수 없다 |
| 언제 바뀌었는지 | `git log -p -- charts/studypals/values-dev.yaml` (prod는 `values-prod.yaml`) |

## 3. Sealed Secrets 컨트롤러

- 강사님이 2026-12-02에 설치했다. 네임스페이스 `sealed-secrets`, 서비스 `sealed-secrets-controller`.
- 기본값(`kube-system`)과 달라서 `kubeseal`에는 항상 `--controller-namespace sealed-secrets`를 붙인다.
- 팀 계정 권한: 공개 인증서 조회, `team1` · `team1-dev` · `team1-prod`에서 SealedSecret 생성. 컨트롤러 개인키는 볼 수 없다.
- `kubeseal`은 암호화할 때마다 컨트롤러에서 최신 인증서를 받는다. 그래서 인증서 파일은 저장소에 두지 않는다.
- 암호문은 strict 범위다. 만든 네임스페이스 · 이름에서만 풀리므로 dev 암호문을 prod에 쓸 수 없다.
- 컨트롤러 개인키는 따로 백업하지 않는다. 키가 바뀌면 4.3 절차로 다시 암호화한다.

## 4. 절차

설치: `brew install kubeseal` (macOS). 클러스터에 `oc login`이 돼 있어야 한다.

### 4.1 값 하나 바꾸기 (`studyroom-secret`)

```bash
# zsh · bash 공통. zsh에서 read -p는 다른 뜻이라 쓰지 않는다 (빈 값이 그대로 암호화된다).
printf '새 값: '; read -rs V; echo
if [ -n "$V" ]; then
  printf %s "$V" | kubeseal --controller-namespace sealed-secrets --raw \
    --namespace team1-dev --name studyroom-secret --from-file=/dev/stdin; echo
else
  echo "빈 값입니다. 다시 입력하세요"
fi
unset V
```

kubeseal은 빈 값도 정상 형식의 암호문으로 만들기 때문에, 빈 값을 막는 검사를 빼지 않는다.
위 명령은 dev 예다. prod는 `--namespace team1-prod`로 암호화한다. 네임스페이스를 틀리면 컨트롤러가 풀지 못한다(`Synced=False`).

출력된 암호문으로 `values-dev.yaml`(prod는 `values-prod.yaml`)의 `sealedSecret.encryptedData.<키>`를 바꿔 PR을 올린다.
머지되면 Argo CD가 SealedSecret을 먼저 적용하고(sync-wave `-1`) 컨트롤러가 Secret을 고친다.
그다음 바뀐 키를 읽는 파드가 다시 뜬다(`checksum/secret`). 같은 키를 쓰는 파드끼리 같이 뜬다.

| 바뀐 키 | 다시 뜨는 파드 |
|---|---|
| `JWT_SECRET` | api · vision (같은 키로 토큰을 검증한다) |
| `INTERNAL_API_TOKEN` | api · admin (admin이 이 토큰으로 api 내부 API를 부른다) |
| DB · Redis 계정 값 | 없음 (아래 참고) |
Argo CD(v3.5.9)는 컨트롤러가 새 버전을 처리할 때까지(`status.observedGeneration` = `metadata.generation`) SealedSecret을 Healthy로 보지 않으므로, 새 파드가 이전 값을 읽지 않는다 (2026-12-08 확인).

- `JWT_SECRET`: 32바이트 이상 키를 표준 Base64로 만든다 (`openssl rand -base64 32`). 바꾸면 기존 로그인 토큰이 모두 무효가 된다.
- `INTERNAL_API_TOKEN`: `openssl rand -hex 32`. 없어도 되는 키다(없으면 api 내부 API가 꺼진다). 처음 넣을 때도 이 절차로 `encryptedData`에 추가한다. prod에는 아직 없으니 prod에서 admin을 켤 때 같이 넣는다.
- `POSTGRESQL_PASSWORD` · `REDIS_PASSWORD`: 이 절차만으로는 안 된다. 암호문을 바꾸면 Secret만 바뀌고 아무것도 다시 뜨지 않는다. 그 뒤 재시작되거나 새로 뜨는 파드부터 새 값을 쓰므로 api와 postgres · redis가 어긋날 수 있다. postgres · redis는 다시 뜰 때 새 비밀번호를 적용하므로, 교체 순서(postgres · redis → api)를 정해 같이 재시작한다.
- `POSTGRESQL_USER` · `POSTGRESQL_DATABASE`: 기존 PVC에서는 바꿀 수 없다. postgres 이미지(sclorg)는 데이터 디렉터리를 처음 만들 때만 사용자와 DB를 만들어서, 이름을 바꾸면 api가 없는 사용자 · DB에 접속한다.

### 4.2 손으로 만든 Secret을 SealedSecret으로 전환

dev · prod의 `studyroom-secret`은 2026-12-11에 이 절차로 전환했다(값은 그대로). 아래 명령은 prod 때의 것이다.

1. **머지 전에** 기존 Secret에 annotation을 붙인다. 이 annotation이 없으면 컨트롤러가 기존 Secret 덮어쓰기를 거부하고, 나중에 붙여도 다시 시도하지 않는다 (2026-12-07 확인).
   ```bash
   oc -n team1-prod annotate secret studyroom-secret sealedsecrets.bitnami.com/managed=true
   ```
2. 클러스터의 현재 값을 그대로 암호화한다. 값은 화면에 나오지 않는다.
   ```bash
   oc -n team1-prod get secret studyroom-secret -o yaml \
     | kubeseal --controller-namespace sealed-secrets -o yaml
   ```
3. 출력의 `spec.encryptedData`를 `values-prod.yaml`의 `sealedSecret.encryptedData`에 넣고 `sealedSecret.enabled: true`로 PR을 올린다.
4. 머지 후 확인: `Synced=True`, Secret의 `ownerReferences`가 SealedSecret인지, api · vision 롤링이 끝났는지, 로그인이 되는지.

### 4.3 컨트롤러 키가 바뀌었을 때

컨트롤러 개인키가 바뀌면 저장소의 암호문이 풀리지 않아 SealedSecret이 `Synced=False`(`no key could decrypt secret`)가 된다.
Argo CD는 이 SealedSecret(sync-wave `-1`)이 Healthy가 될 때까지 Deployment를 적용하지 않는다. 그동안 main 머지 파이프라인의 dev 이미지 태그 배포와 prod 승격도 반영되지 않으므로 바로 복구한다.

| 경우 | 클러스터 Secret | 복구 |
|---|---|---|
| 컨트롤러만 다시 설치됨 | 남아 있다. 실행 중인 앱은 계속 동작한다 | 4.2의 2 · 3번처럼 클러스터 Secret을 새 키로 다시 암호화해 PR을 올린다 |
| 클러스터를 새로 만들거나 옮김 | 없다 | 값을 새로 만든다. `JWT_SECRET`은 새 랜덤 값(전원 재로그인), DB · Redis 비밀번호도 새 값이다(DB도 새로 만들어진다). 데이터를 옮길 때만 옮기기 전 클러스터에서 값을 꺼내 둔다. `oc create secret generic studyroom-secret -n <ns> --from-literal=... --dry-run=client -o yaml \| kubeseal --controller-namespace sealed-secrets -o yaml`로 암호화한다 |

### 주의

- SealedSecret을 지우면 컨트롤러가 만든 Secret도 같이 지워진다. 차트의 SealedSecret에는 `Prune=false`를 붙여서 Argo CD 동기화로는 지워지지 않게 했다.
- 평문 Secret 파일(`k8s/secret.yaml` 등)은 만들지 않는다. 위 명령처럼 파이프로 바로 암호화한다.
- `encryptedData`에 평문을 붙여 넣으면 공개 저장소에 그대로 올라간다. PR 검사(`chart-test`)의 `test_environment_sealed_values_are_kubeseal_ciphertext`가 잡지만, 그때는 이미 push돼 공개된 뒤다. push 전에 로컬에서 차트 테스트를 돌린다 ([.tekton/README.md](../.tekton/README.md) 4장).
- 암호문은 strict 범위라 `existingSecret` 이름을 바꾸면 그 이름으로 다시 암호화해야 한다. 차트는 이름만 바꿔도 렌더링은 되지만 클러스터에서 복호화에 실패한다.
