#!/bin/bash
# usage: vision-run.sh <tag> <count> <ramp> <hold> [after]
# 관리자 대시보드 API로 [비전 폭증]을 시작하고, 15초마다 vision 파드 수 · HPA · CPU를 기록한다 (S3-7).
# 부하가 끝난 뒤에도 HPA가 최소 파드 수로 돌아올 때까지(최대 after초, 기본 480) 계속 기록해 줄어드는 시간까지 남긴다.
# 부하 중 vision 파드가 가장 많을 때 파드별 생성 · Ready 시각을 <tag>-pods.tsv에 남긴다 (줄어들면 파드가 사라지므로).
# 중간에 멈추면(Ctrl-C · 시간 초과) 돌고 있는 부하도 멈춘다.
export MSYS_NO_PATHCONV=1
usage() { echo "usage: vision-run.sh <tag> <count> <ramp초> <hold초> [after초]   (숫자는 정수)"; exit 1; }
[ $# -ge 4 ] && [ $# -le 5 ] || usage
TAG=$1; N=$2; R=$3; HOLD=$4; AFTER=${5:-480}
for v in "$N" "$R" "$HOLD" "$AFTER"; do [[ "$v" =~ ^[0-9]+$ ]] || usage; done
H=${ADMIN_URL:?관리자 화면이 있는 Route 주소 (예: https://<dev Route 호스트>)}
D="${OUT_DIR:-.}"; mkdir -p "$D"
NS="${K8S_NAMESPACE:-team1-dev}"
POLL="${POLL_SECONDS:-15}"
PY=$(command -v python || command -v python3)
[ -n "$PY" ] || { echo "python이 필요함 (python 또는 python3)"; exit 1; }
J=$(mktemp); OUT="$D/$TAG-timeline.tsv"; PODS="$D/$TAG-pods.tsv"; ENVTXT="$D/$TAG-start.json"   # 세션 쿠키는 임시 파일에 둔다
NAME=""; FINISHED=0

U=$(oc -n "$NS" get secret studyroom-admin-secret -o jsonpath='{.data.ADMIN_USERNAME}' | base64 -d)
P=$(oc -n "$NS" get secret studyroom-admin-secret -o jsonpath='{.data.ADMIN_PASSWORD}' | base64 -d)
# 계정은 인자가 아니라 환경변수로 넘긴다 (인자는 ps에 보인다)
LOGIN=$(U="$U" P="$P" "$PY" -c "import json,os;print(json.dumps({'username':os.environ['U'],'password':os.environ['P']}))" \
  | curl -s --connect-timeout 10 --max-time 30 -c "$J" -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' --data-binary @- "$H/admin/api/login")
unset U P
[ "$LOGIN" = 200 ] || { echo "관리자 로그인 실패 (HTTP $LOGIN). ADMIN_URL과 계정을 확인"; rm -f "$J"; exit 1; }

api() { curl -s --connect-timeout 10 --max-time 30 -b "$J" -H 'Content-Type: application/json' "$@"; }
json() { "$PY" -c "import sys,json;d=json.load(sys.stdin);print($1)"; }

cleanup() {
  if [ -n "$NAME" ] && [ "$FINISHED" = 0 ]; then
    echo "부하가 끝나기 전에 중단됨: 부하를 멈춤 ($(api -X DELETE "$H/admin/api/loadtests/$NAME" | tr -d '\n'))"
  fi
  rm -f "$J"
}
trap cleanup EXIT

# 시작 조건(vision 파드 수 · HPA · 버전)을 남긴다. 최소 파드 수에서 시작해야 늘어나는 시간을 잴 수 있다.
api "$H/admin/api/status" > "$ENVTXT"
VMIN=$(json "(d['components'].get('vision',{}).get('hpa') or {}).get('min')" < "$ENVTXT")
VCUR=$(json "(d['components'].get('vision',{}).get('hpa') or {}).get('current')" < "$ENVTXT")
[ "$VCUR" = "$VMIN" ] || { echo "vision이 최소 파드 수($VMIN)가 아님(현재 $VCUR). 줄어든 뒤 다시 실행"; exit 1; }
echo "$TAG n=$N ramp=${R}s hold=${HOLD}s, 시작 vision HPA $VCUR(최소 $VMIN)"

RES=$(api -X POST -d "{\"count\":$N,\"rampSeconds\":$R,\"holdSeconds\":$HOLD}" "$H/admin/api/loadtests/vision")
NAME=$(echo "$RES" | json "d.get('name') or ''" 2>/dev/null)
[ -z "$NAME" ] && { echo "부하를 시작하지 못함: $RES"; exit 1; }
START=$(date +%s)
echo "$TAG job $NAME start $(date -u +%H:%M:%S)"
printf "t\tutc\tphase\tvision_ready/desired\thpa\tcpu\n" > "$OUT"
printf "pod\tcreated\tready\n" > "$PODS"

PHASE=load; DONE_AT=""; MAXPODS=0
while true; do
  NOW=$(date +%s); T=$(( NOW - START ))
  LINE=$(api "$H/admin/api/status" | "$PY" -c "
import sys,json
d=json.load(sys.stdin); v=d['components'].get('vision',{}); h=v.get('hpa') or {}
print('\t'.join(map(str,[$T, d['generatedAt'][11:19], '$PHASE', f\"{v.get('ready')}/{v.get('desired')}\", f\"{h.get('current')}({h.get('min')}-{h.get('max')})\", h.get('cpuCurrent')])))
print(h.get('current') or 0, file=sys.stderr)" 2>"$J.cur")
  echo "$LINE" >> "$OUT"
  CUR=$(tail -n 1 "$J.cur" 2>/dev/null); [[ "$CUR" =~ ^[0-9]+$ ]] || CUR=0
  # 파드가 가장 많을 때의 생성 · Ready 시각을 덮어쓴다 (새 파드가 언제 트래픽을 받기 시작했는지 Prometheus와 맞춰 본다)
  if [ "$PHASE" = load ] && [ "$CUR" -ge "$MAXPODS" ]; then
    MAXPODS=$CUR
    { printf "pod\tcreated\tready\n"
      oc -n "$NS" get pods -l app=studyroom,component=vision \
        -o jsonpath='{range .items[*]}{.metadata.name}{"\t"}{.metadata.creationTimestamp}{"\t"}{.status.conditions[?(@.type=="Ready")].lastTransitionTime}{"\n"}{end}'
    } > "$PODS"
  fi
  if [ "$PHASE" = load ]; then
    st=$(oc -n "$NS" get job "$NAME" -o jsonpath='{.status.conditions[*].type}' 2>/dev/null)
    case "$st" in *Complete*|*Failed*)
      FINISHED=1; PHASE=after; DONE_AT=$NOW
      oc -n "$NS" logs "job/$NAME" > "$D/$TAG-k6.log" 2>&1
      echo "  +${T}s 부하 끝 (job=$st), vision HPA가 $VMIN개로 돌아올 때까지 기록";;
    esac
    [ $T -gt $((R + HOLD + 400)) ] && { echo "timeout"; break; }
  else
    [ "$CUR" = "$VMIN" ] && { echo "  +${T}s vision HPA $VMIN개로 돌아옴"; break; }
    [ $(( NOW - DONE_AT )) -gt "$AFTER" ] && { echo "  +${T}s ${AFTER}초 안에 $VMIN개로 돌아오지 않음"; break; }
  fi
  sleep "$POLL"
done
rm -f "$J.cur"
echo "$TAG end $(date -u +%H:%M:%S)"
[ -f "$D/$TAG-k6.log" ] && grep -E "checks_|판정|vision_rate_limited|http_req_failed|http_req_duration|http_reqs|vus_max|abort|ERRO" "$D/$TAG-k6.log" | grep -v level=warn | head -16
