#!/bin/bash
# usage: flyway-run.sh <tag> <PR번호> <인원> <늘리기초> <유지초> <머지할초> [총기록초=1800]
# Flyway 실패 롤백 측정 (#135): 관리자 API로 [접속 폭증]을 걸고, 정해진 시각에 일부러 실패하는 마이그레이션 PR을 머지한 뒤
# 15초마다 api 파드 · 응답 버전 · 하트비트 p95 · 5xx · 알림 · main 파이프라인 · dev DB(Flyway 이력, probe 표)를 기록한다.
# 되돌리기(태그 revert PR)는 사람이 알림을 보고 한다. 스크립트는 기록만 이어 간다 (총기록초가 지나거나 Ctrl-C까지).
#
# 필요: oc 로그인(team1-dev · team1 조회), gh 로그인(PR 머지), ADMIN_URL, PROM_URL(기본 http://localhost:19090,
#       oc -n team1 port-forward svc/studypals-prometheus 19090:9090)
# 결과: <tag>-timeline.tsv, <tag>-k6.log, <tag>-start.json, <tag>-api-crash.log(뜨지 못한 파드의 이전 로그 중 Flyway 부분),
#       <tag>-pipeline.txt(머지 커밋 파이프라인의 단계별 결과)
# 중간에 멈추면(Ctrl-C) 돌고 있는 부하도 멈춘다. 머지는 되돌리지 않는다.
export MSYS_NO_PATHCONV=1
usage() { echo "usage: flyway-run.sh <tag> <PR번호> <인원> <늘리기초> <유지초> <머지할초> [총기록초]   (숫자는 정수)"; exit 1; }
[ $# -ge 6 ] && [ $# -le 7 ] || usage
TAG=$1; PR=$2; N=$3; R=$4; HOLD=$5; AT=$6; TOTAL=${7:-1800}
for v in "$PR" "$N" "$R" "$HOLD" "$AT" "$TOTAL"; do [[ "$v" =~ ^[0-9]+$ ]] || usage; done
H=${ADMIN_URL:?관리자 화면이 있는 Route 주소 (예: https://<dev Route 호스트>)}
PROM="${PROM_URL:-http://localhost:19090}"
D="${OUT_DIR:-.}"; mkdir -p "$D"
NS=team1-dev
POLL="${POLL_SECONDS:-15}"
PY=$(command -v python || command -v python3)
[ -n "$PY" ] || { echo "python이 필요함 (python 또는 python3)"; exit 1; }
J=$(mktemp); OUT="$D/$TAG-timeline.tsv"; ENVTXT="$D/$TAG-start.json"   # 세션 쿠키는 임시 파일에 둔다
NAME=""; FINISHED=0

U=$(oc -n "$NS" get secret studyroom-admin-secret -o jsonpath='{.data.ADMIN_USERNAME}' | base64 -d)
P=$(oc -n "$NS" get secret studyroom-admin-secret -o jsonpath='{.data.ADMIN_PASSWORD}' | base64 -d)
LOGIN=$(U="$U" P="$P" "$PY" -c "import json,os;print(json.dumps({'username':os.environ['U'],'password':os.environ['P']}))" \
  | curl -s --connect-timeout 10 --max-time 30 -c "$J" -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' --data-binary @- "$H/admin/api/login")
unset U P
[ "$LOGIN" = 200 ] || { echo "관리자 로그인 실패 (HTTP $LOGIN). ADMIN_URL과 계정을 확인"; rm -f "$J"; exit 1; }

api() { curl -s --connect-timeout 10 --max-time 30 -b "$J" -H 'Content-Type: application/json' "$@"; }
json() { "$PY" -c "import sys,json;d=json.load(sys.stdin);print($1)"; }
# dev DB 상태(읽기 전용): Flyway 이력 최대 버전 · 실패 기록 수 · probe 표가 있는지
db() {
  oc -n "$NS" exec deploy/studyroom-postgres -- psql -U postgres -d studypals -AtF' ' -c \
    "SELECT 'v'||max(version::int), 'failed='||count(*) FILTER (WHERE NOT success), 'probe='||(to_regclass('flyway_failure_probe') IS NOT NULL) FROM flyway_schema_history" 2>/dev/null \
    | tr ' ' ','
}

cleanup() {
  if [ -n "$NAME" ] && [ "$FINISHED" = 0 ]; then
    echo "부하가 끝나기 전에 중단됨: 부하를 멈춤 ($(api -X DELETE "$H/admin/api/loadtests/$NAME" | tr -d '\n'))"
  fi
  rm -f "$J" "$J.pods"
}
trap cleanup EXIT

# 시작 조건: PR이 아직 머지 전이고, api가 최소 파드 수 · 롤아웃 없음, DB에 probe 표가 없어야 한다
[ "$(gh pr view "$PR" --json state -q .state)" = OPEN ] || { echo "PR #$PR이 열려 있지 않음"; exit 1; }
api "$H/admin/api/status" > "$ENVTXT"
BASE=$(json "d['components']['api'].get('image')" < "$ENVTXT")
ACUR=$(json "(d['components']['api'].get('hpa') or {}).get('current')" < "$ENVTXT")
AMIN=$(json "(d['components']['api'].get('hpa') or {}).get('min')" < "$ENVTXT")
[ "$ACUR" = "$AMIN" ] || { echo "api가 최소 파드 수($AMIN)가 아님(현재 $ACUR). 줄어든 뒤 다시 실행"; exit 1; }
DB0=$(db); case "$DB0" in *probe=f*) ;; *) echo "dev DB 상태 확인 실패 또는 probe 표가 이미 있음: $DB0"; exit 1;; esac
echo "$TAG PR #$PR, n=$N ramp=${R}s hold=${HOLD}s merge=+${AT}s, 시작 api $BASE ($ACUR파드), DB $DB0"

RES=$(api -X POST -d "{\"count\":$N,\"rampSeconds\":$R,\"holdSeconds\":$HOLD}" "$H/admin/api/loadtests/surge")
NAME=$(echo "$RES" | json "d.get('name') or ''" 2>/dev/null)
[ -z "$NAME" ] && { echo "부하를 시작하지 못함: $RES"; exit 1; }
START=$(date +%s)
echo "$TAG job $NAME start $(date -u +%H:%M:%S)"
printf "t\tutc\tphase\tapi_ready/desired\thpa\tversion\tpods(tag:ready/all:restarts)\tp95ms\terr%%\tusers\talerts\tpipeline\tdb\n" > "$OUT"

PHASE=load; MERGED=0; SHA=""; PIPE=""; CRASH=0
while true; do
  NOW=$(date +%s); T=$(( NOW - START ))
  if [ "$MERGED" = 0 ] && [ "$T" -ge "$AT" ]; then
    # 승인 전이라 머지가 거절되면 다음 차례에 다시 시도한다
    if MSG=$(gh pr merge "$PR" --merge 2>&1) && [ "$(gh pr view "$PR" --json state -q .state)" = MERGED ]; then
      SHA=$(gh pr view "$PR" --json mergeCommit -q .mergeCommit.oid)
      MERGED=1
      echo "  +${T}s PR #$PR 머지 $(date -u +%H:%M:%S) ${SHA:0:7}"
    else
      echo "  +${T}s PR #$PR 머지 실패, 다음 차례에 다시 시도: $(echo "$MSG" | head -n 1)"
    fi
  fi
  # api 파드: 이미지 태그별 Ready 수 / 전체 / 재시작 합
  oc -n "$NS" get pods -l app=studyroom,component=api -o json > "$J.pods" 2>/dev/null
  PODS=$("$PY" - "$J.pods" <<'EOF'
import json, sys
from collections import defaultdict
items = json.load(open(sys.argv[1])).get("items", [])
g = defaultdict(lambda: [0, 0, 0])
for p in items:
    if p["metadata"].get("deletionTimestamp"):
        continue
    tag = p["spec"]["containers"][0]["image"].rsplit(":", 1)[-1]
    cs = (p["status"].get("containerStatuses") or [{}])[0]
    g[tag][0] += 1 if cs.get("ready") else 0
    g[tag][1] += 1
    g[tag][2] += cs.get("restartCount", 0)
print(" ".join(f"{t}:{r}/{a}:r{n}" for t, (r, a, n) in sorted(g.items())) or "-")
EOF
)
  ALERTS=$(curl -s --max-time 10 "$PROM/api/v1/alerts" | "$PY" -c "
import sys,json
try: a=json.load(sys.stdin)['data']['alerts']
except Exception: print('?'); sys.exit()
s=sorted({x['labels']['alertname'].replace('StudypalsApi','')+':'+x['state'] for x in a if x['labels'].get('namespace')=='$NS'})
print(','.join(s) or '-')")
  if [ -n "$SHA" ] && [ -z "$PIPE" ]; then
    PIPE=$(oc -n team1 get pipelinerun -l "pipelinesascode.tekton.dev/sha=$SHA" -o jsonpath='{.items[0].metadata.name}' 2>/dev/null)
  fi
  PSTAT="-"
  if [ -n "$PIPE" ]; then
    PR_REASON=$(oc -n team1 get pipelinerun "$PIPE" -o jsonpath='{.status.conditions[0].reason}' 2>/dev/null)
    RUNNING=$(oc -n team1 get taskrun -l "tekton.dev/pipelineRun=$PIPE" -o jsonpath='{range .items[?(@.status.conditions[0].reason=="Running")]}{.metadata.labels.tekton\.dev/pipelineTask}{" "}{end}' 2>/dev/null)
    PSTAT="${PR_REASON:-?}${RUNNING:+(${RUNNING% })}"
  fi
  DBS=$(db); [ -n "$DBS" ] || DBS="?"
  api "$H/admin/api/status" | "$PY" -c "
import sys,json
d=json.load(sys.stdin); a=d['components'].get('api',{}); h=a.get('hpa') or {}; m=d.get('metrics') or {}
p=m.get('heartbeatP95Seconds'); e=m.get('errorRate'); v=(d.get('version') or {}).get('appVersion')
print('\t'.join(map(str,[$T, d['generatedAt'][11:19], '$PHASE', f\"{a.get('ready')}/{a.get('desired')}\", f\"{h.get('current')}({h.get('min')}-{h.get('max')})\", v,
  '''$PODS''', round(p*1000) if p is not None else '-', round(e*100,2) if e is not None else '-', round(m.get('activeUsers') or 0), '$ALERTS', '''$PSTAT''', '$DBS'])))" >> "$OUT"
  tail -n 1 "$OUT" | cut -f1,2,4,6,7,11,12,13

  # 뜨지 못하고 재시작한 새 파드가 처음 보이면 이전 컨테이너 로그에서 Flyway 부분을 남긴다 (태그를 되돌리면 파드가 사라지므로)
  if [ "$CRASH" = 0 ]; then
    BAD=$("$PY" - "$J.pods" "$BASE" <<'EOF'
import json, sys
for p in json.load(open(sys.argv[1])).get("items", []):
    tag = p["spec"]["containers"][0]["image"].rsplit(":", 1)[-1]
    cs = (p["status"].get("containerStatuses") or [{}])[0]
    if tag != sys.argv[2] and cs.get("restartCount", 0) >= 1:
        print(p["metadata"]["name"]); break
EOF
)
    if [ -n "$BAD" ]; then
      { echo "# $BAD 이전 컨테이너 로그 중 Flyway · 오류 줄 ($(date -u +%H:%M:%S) UTC 수집)"
        oc -n "$NS" logs "$BAD" --previous 2>&1 | grep -E "Flyway|flyway|[Mm]igrat|duplicate key|ERROR|APPLICATION FAILED" | cut -c1-400 | head -40
      } > "$D/$TAG-api-crash.log"
      CRASH=1; echo "  +${T}s 재시작한 새 파드 $BAD 로그 저장"
    fi
  fi

  if [ "$PHASE" = load ]; then
    st=$(oc -n "$NS" get job "$NAME" -o jsonpath='{.status.conditions[*].type}' 2>/dev/null)
    case "$st" in *Complete*|*Failed*)
      FINISHED=1; PHASE=after
      oc -n "$NS" logs "job/$NAME" > "$D/$TAG-k6.log" 2>&1
      echo "  +${T}s 부하 끝 (job=$st), 기록은 이어 감";;
    esac
  fi
  [ "$T" -ge "$TOTAL" ] && { echo "  +${T}s 총기록 ${TOTAL}초 끝"; break; }
  sleep "$POLL"
done

# 머지 커밋 파이프라인의 단계별 결과 (스모크 테스트가 실패했는지, prod 승격 PR을 열었는지)
if [ -n "$PIPE" ]; then
  { echo "# PipelineRun $PIPE (머지 커밋 ${SHA:0:7})"
    oc -n team1 get pipelinerun "$PIPE" -o jsonpath='{.status.startTime}{" ~ "}{.status.completionTime}{"\t"}{.status.conditions[0].reason}{"\t"}{.status.conditions[0].message}{"\n"}'
    oc -n team1 get taskrun -l "tekton.dev/pipelineRun=$PIPE" --sort-by=.status.startTime \
      -o jsonpath='{range .items[*]}{.metadata.labels.tekton\.dev/pipelineTask}{"\t"}{.status.startTime}{"\t"}{.status.completionTime}{"\t"}{.status.conditions[0].reason}{"\n"}{end}'
  } > "$D/$TAG-pipeline.txt"
fi
echo "$TAG end $(date -u +%H:%M:%S)"
[ -f "$D/$TAG-k6.log" ] && grep -E "✓|✗|↳|heartbeat_gap|http_req_duration|http_req_failed|http_reqs|vus_max|abort|ERRO" "$D/$TAG-k6.log" | grep -v level=warn | head -20
