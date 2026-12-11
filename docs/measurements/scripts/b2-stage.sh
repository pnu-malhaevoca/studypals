#!/bin/bash
# usage: b2-stage.sh <students> <ramp> <hold>  → 실행, 유지 구간 중 CPU 샘플, 요약 저장
D="${OUT_DIR:-.}"
N=$1; R=$2; H=$3
J=$(bash "$D/b2-job.sh" $N $R $H)
echo "job $J"
sleep $((R + 60))
oc -n team1 adm top pod -l app=studyroom 2>&1 | sed 's/^/  top /'
oc -n team1 wait --for=condition=complete job/$J --timeout=$((R + H + 300))s >/dev/null 2>&1 || echo "  (job not complete: $(oc -n team1 get job $J -o jsonpath='{.status.conditions[*].type}'))"
oc -n team1 logs job/$J > "$D/b2-n$N.log" 2>&1
grep -E "가상 학생|✓|✗|heartbeat|signup|http_req_failed|http_reqs|vus_max|abort|ERRO" "$D/b2-n$N.log" | grep -v "^time.*level=warn" | head -40
oc -n team1 get pods -l app=studyroom -o custom-columns=NAME:.metadata.name,RESTARTS:.status.containerStatuses[0].restartCount --no-headers | sed 's/^/  pod /'
