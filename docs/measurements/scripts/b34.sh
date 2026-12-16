#!/bin/bash
# usage: b34.sh b3|b4   — 230명 부하 (늘리기 80초, 유지 300초) 중 150초에 재시작(b3) 또는 api 파드 삭제(b4)
D="${OUT_DIR:-.}"
MODE=$1
oc -n team1 delete job -l b2-baseline=true >/dev/null 2>&1
J=$(bash "$D/b2-job.sh" 230 80 300); echo "job $J"
sleep 150
# web 파드 안에서 0.5초마다 /api/healthz 확인 (b3는 web도 재시작되므로 api Service로 직접)
oc -n team1 run b34-probe-$MODE --image=image-registry.openshift-image-registry.svc:5000/team1/k6:2.4.0 --restart=Never --labels=b2-baseline=true \
  --overrides='{"spec":{"automountServiceAccountToken":false}}' --command -- sh -c '
  end=$(( $(date +%s) + 150 )); while [ $(date +%s) -lt $end ]; do
    a=$(wget -q -T 2 -O /dev/null http://studyroom-api:8080/api/healthz && echo 200 || echo ERR)
    w=$(wget -q -T 2 -O /dev/null http://studyroom-web:8080/api/healthz && echo 200 || echo ERR)
    echo "$(date +%s) api=$a web=$w"; sleep 0.5; done' >/dev/null
sleep 8
T0=$(date +%s); echo "action at $T0 ($(date -u +%H:%M:%S))"
if [ "$MODE" = b3 ]; then
  oc -n team1 rollout restart deploy/studyroom-web deploy/studyroom-api
  oc -n team1 rollout status deploy/studyroom-api --timeout=300s | tail -1
  oc -n team1 rollout status deploy/studyroom-web --timeout=300s | tail -1
else
  oc -n team1 delete pod -l app=studyroom,component=api --wait=false 2>&1 || oc -n team1 delete pod $(oc -n team1 get pod -o name | grep studyroom-api) --wait=false
fi
echo "action done +$(( $(date +%s) - T0 ))s"
oc -n team1 wait --for=jsonpath='{.status.phase}'=Succeeded pod/b34-probe-$MODE --timeout=200s >/dev/null 2>&1
oc -n team1 logs b34-probe-$MODE > "$D/$MODE-probe.log"
python - "$D/$MODE-probe.log" $T0 <<'PY'
import sys
t0=int(sys.argv[2]); rows=[l.split() for l in open(sys.argv[1]) if l.strip()]
for key in ("api","web"):
    bad=[int(r[0]) for r in rows if f"{key}=ERR" in r]
    if bad: print(f"  probe {key}: first fail +{bad[0]-t0}s, last fail +{bad[-1]-t0}s, fail samples {len(bad)}/{len(rows)}")
    else: print(f"  probe {key}: no failures ({len(rows)} samples)")
PY
oc -n team1 wait --for=condition=complete job/$J --timeout=500s >/dev/null 2>&1 || echo "  (job: $(oc -n team1 get job $J -o jsonpath='{.status.conditions[*].type}'))"
oc -n team1 logs job/$J > "$D/$MODE-k6.log" 2>&1
grep -E "가상 학생|✓|✗|↳|heartbeat|signup|http_req_failed|http_reqs|vus_max|ERRO" "$D/$MODE-k6.log" | grep -v "level=warn" | head -40
oc -n team1 get pods -l app=studyroom --no-headers | sed 's/^/  pod /'
