#!/bin/bash
# M2: 230명 부하 중 [무작위](배포만)로 연속 롤링 배포. 15초마다 상태 기록, 끝나면 이벤트 · k6 결과 저장.
export MSYS_NO_PATHCONV=1
D="${OUT_DIR:-.}"
TAG=m2; N=230; R=120; HOLD=780; RDUR=720
H=${ADMIN_URL:?관리자 화면이 있는 Route 주소}
J="$D/cj-$TAG.txt"; OUT="$D/$TAG-timeline.tsv"
U=$(oc -n team1-dev get secret studyroom-admin-secret -o jsonpath='{.data.ADMIN_USERNAME}' | base64 -d)
P=$(oc -n team1-dev get secret studyroom-admin-secret -o jsonpath='{.data.ADMIN_PASSWORD}' | base64 -d)
python -c "import json,sys;print(json.dumps({'username':sys.argv[1],'password':sys.argv[2]}))" "$U" "$P" | curl -s -c "$J" -o /dev/null -H 'Content-Type: application/json' --data-binary @- $H/admin/api/login; unset P
api() { curl -s -b "$J" -H 'Content-Type: application/json' "$@"; }
START=$(date +%s)
NAME=$(api -X POST -d "{\"count\":$N,\"rampSeconds\":$R,\"holdSeconds\":$HOLD}" $H/admin/api/loadtests/surge | python -c "import sys,json;d=json.load(sys.stdin);print(d.get('name') or d)")
echo "$TAG job $NAME start $(date -u +%H:%M:%S)"
printf "t\tutc\tapi_ready/desired\thpa\tcpu\tp95ms\terr%%\trolling\n" > "$OUT"
RAND=0
while true; do
  T=$(( $(date +%s) - START ))
  if [ $RAND = 0 ] && [ $T -ge $((R + 15)) ]; then
    echo "  +${T}s random: $(api -X POST -d "{\"durationSeconds\":$RDUR,\"minIntervalSeconds\":120,\"maxIntervalSeconds\":150,\"actions\":[\"restart\"]}" $H/admin/api/random)"; RAND=1
  fi
  api $H/admin/api/status | python -c "
import sys,json
d=json.load(sys.stdin); a=d['components'].get('api',{}); h=a.get('hpa') or {}; m=d.get('metrics') or {}
p=m.get('heartbeatP95Seconds'); e=m.get('errorRate')
print('\t'.join(map(str,[$T, d['generatedAt'][11:19], f\"{a.get('ready')}/{a.get('desired')}\", f\"{h.get('current')}({h.get('min')}-{h.get('max')})\", h.get('cpuCurrent'), round(p*1000) if p is not None else '-', round(e*100,2) if e is not None else '-', d.get('rollingOut')])))" >> "$OUT"
  st=$(oc -n team1-dev get job $NAME -o jsonpath='{.status.conditions[*].type}' 2>/dev/null)
  case "$st" in *Complete*|*Failed*) break;; esac
  [ $T -gt $((R + HOLD + 400)) ] && { echo "timeout"; break; }
  sleep 15
done
oc -n team1-dev logs job/$NAME > "$D/$TAG-k6.log" 2>&1
api $H/admin/api/events > "$D/$TAG-events.json"
echo "$TAG end $(date -u +%H:%M:%S) job=$st"
rm -f "$J"
