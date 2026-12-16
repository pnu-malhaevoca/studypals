#!/bin/bash
# usage: chat-run.sh <tag> <polling|websocket|switch> <count> <ramp> <hold> <chat_interval>
# 관리자 대시보드 API로 채팅 전송 방식을 정하고 [채팅 폭증]을 시작해, 15초마다 서버 지표를 기록한다.
#   polling / websocket  실행 내내 그 방식으로 측정한다.
#   switch               폴링으로 시작해 부하가 늘기 시작한 뒤 유지 시간의 1/3 지점에 웹소켓으로, 2/3 지점에 폴링으로 바꾼다 (부하 중 전환 확인).
# 끝나면 전송 방식을 시작할 때 값으로 되돌린다. 인원 · 채팅 간격 · 유지 시간은 비교하는 실행끼리 같게 준다.
# 전송 방식이 바뀌지 않았거나(권한 · 토큰 문제 등) 로그인에 실패하면 부하를 시작하기 전에 멈춘다 (다른 방식 결과를 잘못 기록하지 않게).
# 중간에 멈추면(Ctrl-C · 시간 초과) 돌고 있는 부하도 멈춘다 (다음 실행이 남은 부하 위에서 시작하지 않게).
export MSYS_NO_PATHCONV=1
usage() { echo "usage: chat-run.sh <tag> <polling|websocket|switch> <count> <ramp초> <hold초> <chat_interval초>   (숫자는 정수)"; exit 1; }
[ $# -eq 6 ] || usage
TAG=$1; MODE=$2; N=$3; R=$4; HOLD=$5; INTERVAL=$6
case "$MODE" in polling|websocket|switch) ;; *) usage;; esac
for v in "$N" "$R" "$HOLD" "$INTERVAL"; do [[ "$v" =~ ^[0-9]+$ ]] || usage; done
H=${ADMIN_URL:?관리자 화면이 있는 Route 주소 (예: https://<dev Route 호스트>)}
D="${OUT_DIR:-.}"; mkdir -p "$D"
NS="${K8S_NAMESPACE:-team1-dev}"
POLL="${POLL_SECONDS:-15}"
PY=$(command -v python || command -v python3)
[ -n "$PY" ] || { echo "python이 필요함 (python 또는 python3)"; exit 1; }
J=$(mktemp); OUT="$D/$TAG-timeline.tsv"; ENVTXT="$D/$TAG-start.json"   # 세션 쿠키는 추적되는 OUT_DIR이 아니라 임시 파일에 둔다 (비정상 종료로 남아도 커밋되지 않게)
NAME=""; FINISHED=0; INITIAL=""

U=$(oc -n "$NS" get secret studyroom-admin-secret -o jsonpath='{.data.ADMIN_USERNAME}' | base64 -d)
P=$(oc -n "$NS" get secret studyroom-admin-secret -o jsonpath='{.data.ADMIN_PASSWORD}' | base64 -d)
# 계정은 인자가 아니라 환경변수로 넘긴다 (인자는 ps에 보인다)
LOGIN=$(U="$U" P="$P" "$PY" -c "import json,os;print(json.dumps({'username':os.environ['U'],'password':os.environ['P']}))" \
  | curl -s --connect-timeout 10 --max-time 30 -c "$J" -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' --data-binary @- "$H/admin/api/login")
unset U P
[ "$LOGIN" = 200 ] || { echo "관리자 로그인 실패 (HTTP $LOGIN). ADMIN_URL과 계정을 확인"; rm -f "$J"; exit 1; }

# 시간 제한이 없으면 관리자 응답이 멈출 때 스크립트도 멈춰 부하 · 전송 방식을 되돌리지 못한다
api() { curl -s --connect-timeout 10 --max-time 30 -b "$J" -H 'Content-Type: application/json' "$@"; }
json() { "$PY" -c "import sys,json;d=json.load(sys.stdin);print($1)"; }
set_transport() { api -X PUT -d "{\"transport\":\"$1\"}" "$H/admin/api/chat-transport" | json "d.get('transport') or d"; }
# 바꾼 뒤 응답이 요청한 값이어야 한다. 아니면(403 · 502 등) 그 방식으로 측정한 것처럼 기록되지 않게 멈춘다.
ensure_transport() {
  local got; got=$(set_transport "$1")
  [ "$got" = "$1" ] || { echo "  전송 방식을 $1(으)로 바꾸지 못함: $got"; return 1; }
  echo "  전송 방식: $got"
}

INITIAL=$(api "$H/admin/api/chat-transport" | json "d.get('transport') or ''")
case "$INITIAL" in polling|websocket) ;; *) echo "현재 전송 방식을 읽지 못함 (세션 · 권한 확인)"; rm -f "$J"; exit 1;; esac

restore() {
  if [ -n "$NAME" ] && [ "$FINISHED" = 0 ]; then
    echo "부하가 끝나기 전에 중단됨: 부하를 멈춤 ($(api -X DELETE "$H/admin/api/loadtests/$NAME" | tr -d '\n'))"
  fi
  echo "전송 방식을 시작할 때 값($INITIAL)으로 되돌림: $(set_transport "$INITIAL")"
  rm -f "$J"
}
trap restore EXIT

# 시작 조건을 남긴다 (api 파드 수 · HPA · 버전). HPA가 측정 도중 달라졌는지 타임라인과 같이 본다.
api "$H/admin/api/status" > "$ENVTXT"
echo "$TAG mode=$MODE n=$N ramp=${R}s hold=${HOLD}s interval=${INTERVAL}s, 시작 전 전송 방식: $INITIAL"
START_MODE=$MODE; [ "$MODE" = switch ] && START_MODE=polling
ensure_transport "$START_MODE" || exit 1
sleep 5   # 아직 학생이 없어 바로 반영된다. 하트비트(3초)가 한 번 지나도록 잠시 둔다

RES=$(api -X POST -d "{\"count\":$N,\"rampSeconds\":$R,\"holdSeconds\":$HOLD,\"chatIntervalSeconds\":$INTERVAL}" "$H/admin/api/loadtests/chat")
NAME=$(echo "$RES" | json "d.get('name') or ''" 2>/dev/null)
[ -z "$NAME" ] && { echo "부하를 시작하지 못함: $RES"; exit 1; }
START=$(date +%s)
echo "$TAG job $NAME start $(date -u +%H:%M:%S)"
printf "t\tutc\ttransport\tapi_ready/desired\thpa\tcpu\tp95ms\terr%%\tusers\tws_conn\tws_abnormal/min\n" > "$OUT"

FLIP1=$(( R + HOLD / 3 )); FLIP2=$(( R + 2 * HOLD / 3 )); FLIPPED=0; ANCHOR=""
while true; do
  NOW=$(date +%s); T=$(( NOW - START ))
  # 전환 시각은 k6가 학생을 늘리기 시작한 때(setup이 끝나 "가상 학생 N명" 줄이 찍힌 때)부터 잰다. Job 파드가 뜨고 방을 만드는 시간은 뺀다.
  if [ "$MODE" = switch ] && [ -z "$ANCHOR" ]; then
    if oc -n "$NS" logs "job/$NAME" 2>/dev/null | grep -q "가상 학생"; then ANCHOR=$NOW; echo "  +${T}s k6 부하 시작 감지"
    elif [ $T -gt 180 ]; then echo "  +${T}s k6 로그에서 부하 시작 줄('가상 학생')을 못 찾음: 전환 시각을 맞출 수 없어 중단 (oc logs 확인)"; exit 1; fi
  fi
  if [ "$MODE" = switch ] && [ -n "$ANCHOR" ]; then
    TA=$(( NOW - ANCHOR ))
    if [ $FLIPPED = 0 ] && [ $TA -ge $FLIP1 ]; then echo "  +${T}s(부하 ${TA}s) 웹소켓으로 전환"; ensure_transport websocket || exit 1; FLIPPED=1; fi
    if [ $FLIPPED = 1 ] && [ $TA -ge $FLIP2 ]; then echo "  +${T}s(부하 ${TA}s) 폴링으로 전환"; ensure_transport polling || exit 1; FLIPPED=2; fi
  fi
  CUR=$(api "$H/admin/api/chat-transport" | json "d.get('transport')")
  api "$H/admin/api/status" | "$PY" -c "
import sys,json
d=json.load(sys.stdin); a=d['components'].get('api',{}); h=a.get('hpa') or {}; m=d.get('metrics') or {}
p=m.get('heartbeatP95Seconds'); e=m.get('errorRate'); n=None
def r(v,k=1): return round(v,k) if v is not None else n
print('\t'.join(map(str,[$T, d['generatedAt'][11:19], '$CUR', f\"{a.get('ready')}/{a.get('desired')}\", f\"{h.get('current')}({h.get('min')}-{h.get('max')})\", h.get('cpuCurrent'), round(p*1000) if p is not None else n, round(e*100,3) if e is not None else n, r(m.get('activeUsers')), r(m.get('wsConnections'),0), r(m.get('wsAbnormalPerMin'),2)])))" >> "$OUT"
  st=$(oc -n "$NS" get job "$NAME" -o jsonpath='{.status.conditions[*].type}' 2>/dev/null)
  case "$st" in *Complete*|*Failed*) FINISHED=1; break;; esac
  [ $T -gt $((R + HOLD + 400)) ] && { echo "timeout"; break; }
  # 전환 시각이 가까우면 더 자주 확인해 늦게 바꾸지 않는다
  SLEEP=$POLL
  if [ "$MODE" = switch ]; then
    if [ -z "$ANCHOR" ]; then SLEEP=3
    elif [ $FLIPPED -lt 2 ]; then
      NEXT=$(( (FLIPPED == 0 ? FLIP1 : FLIP2) - (NOW - ANCHOR) )); [ $NEXT -lt 1 ] && NEXT=1; [ $NEXT -lt $SLEEP ] && SLEEP=$NEXT
    fi
  fi
  sleep "$SLEEP"
done
oc -n "$NS" logs "job/$NAME" > "$D/$TAG-k6.log" 2>&1
echo "$TAG end $(date -u +%H:%M:%S) job=$st"
grep -E "chat_|ws_sessions|ws_unexpected|ws_connecting|heartbeat_gap|http_req_failed|http_req_duration|checks_|vus_max|abort|ERRO" "$D/$TAG-k6.log" | grep -v level=warn | head -24
