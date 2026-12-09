#!/bin/bash
# usage: m-run.sh <tag> <count> <ramp> <hold> <none|restart|kill> <action_after_seconds>
# 관리자 대시보드 API로 접속 폭증을 시작하고, 15초마다 상태를 기록하고, 정해진 시각에 버튼을 누른다.
export MSYS_NO_PATHCONV=1
D="${OUT_DIR:-.}"
TAG=$1; N=$2; R=$3; HOLD=$4; ACT=$5; AT=$6
H=${ADMIN_URL:?관리자 화면이 있는 Route 주소 (예: https://<dev Route 호스트>)}
J="$D/cj-$TAG.txt"; OUT="$D/$TAG-timeline.tsv"
U=$(oc -n team1-dev get secret studyroom-admin-secret -o jsonpath='{.data.ADMIN_USERNAME}' | base64 -d)
P=$(oc -n team1-dev get secret studyroom-admin-secret -o jsonpath='{.data.ADMIN_PASSWORD}' | base64 -d)
python -c "import json,sys;print(json.dumps({'username':sys.argv[1],'password':sys.argv[2]}))" "$U" "$P" | curl -s -c "$J" -o /dev/null -H 'Content-Type: application/json' --data-binary @- $H/admin/api/login; unset P
api() { curl -s -b "$J" -H 'Content-Type: application/json' "$@"; }
START=$(date +%s)
NAME=$(api -X POST -d "{\"count\":$N,\"rampSeconds\":$R,\"holdSeconds\":$HOLD}" $H/admin/api/loadtests/surge | python -c "import sys,json;d=json.load(sys.stdin);print(d.get('name') or d)")
echo "$TAG job $NAME start $(date -u +%H:%M:%S)"
printf "t\tutc\tapi_ready/desired\thpa\tcpu\tp95ms\terr%%\tusers\n" > "$OUT"
DONE_ACT=0
while true; do
  T=$(( $(date +%s) - START ))
  if [ "$ACT" != none ] && [ $DONE_ACT = 0 ] && [ $T -ge $AT ]; then
    if [ "$ACT" = restart ]; then RES=$(api -X POST -d '{"targets":["api","web"]}' $H/admin/api/actions/restart); else RES=$(api -X POST -d '{}' $H/admin/api/actions/kill-pod); fi
    echo "  +${T}s action $ACT: $RES"; DONE_ACT=1
  fi
  api $H/admin/api/status | python -c "
import sys,json
d=json.load(sys.stdin); a=d['components'].get('api',{}); h=a.get('hpa') or {}; m=d.get('metrics') or {}
p=m.get('heartbeatP95Seconds'); e=m.get('errorRate')
print('\t'.join(map(str,[$T, d['generatedAt'][11:19], f\"{a.get('ready')}/{a.get('desired')}\", f\"{h.get('current')}({h.get('min')}-{h.get('max')})\", h.get('cpuCurrent'), round(p*1000) if p is not None else '-', round(e*100,2) if e is not None else '-', round(m.get('activeUsers') or 0)])))" >> "$OUT"
  st=$(oc -n team1-dev get job $NAME -o jsonpath='{.status.conditions[*].type}' 2>/dev/null)
  case "$st" in *Complete*|*Failed*) break;; esac
  [ $T -gt $((R + HOLD + 400)) ] && { echo "timeout"; break; }
  sleep 15
done
oc -n team1-dev logs job/$NAME > "$D/$TAG-k6.log" 2>&1
echo "$TAG end $(date -u +%H:%M:%S) job=$st"
grep -E "✓|✗|↳|heartbeat_gap|http_req_duration|http_req_failed|http_reqs|vus_max|abort|ERRO" "$D/$TAG-k6.log" | grep -v level=warn | head -20
rm -f "$J"
