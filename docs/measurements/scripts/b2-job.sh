#!/bin/bash
# usage: b2-job.sh <students> <ramp> <hold>
N=$1; R=$2; H=$3; ID=$(python -c "import secrets;print(secrets.token_hex(3))"); PW=$(python -c "import secrets;print(secrets.token_urlsafe(12))")
NAME="b2-n$N-$ID"
oc -n team1 apply -f - <<YAML >/dev/null
apiVersion: batch/v1
kind: Job
metadata:
  name: $NAME
  labels: {b2-baseline: "true"}
spec:
  backoffLimit: 0
  activeDeadlineSeconds: $((R + H + 300))
  template:
    metadata:
      labels: {b2-baseline: "true"}
    spec:
      restartPolicy: Never
      automountServiceAccountToken: false
      containers:
        - name: k6
          image: image-registry.openshift-image-registry.svc:5000/team1/k6:2.4.0
          args: ["run", "--quiet", "/scripts/students.js"]
          env:
            - {name: TARGET, value: "http://studyroom-web:8080"}
            - {name: STUDENTS, value: "$N"}
            - {name: RAMP_SECONDS, value: "$R"}
            - {name: HOLD_SECONDS, value: "$H"}
            - {name: RUN_ID, value: "b$ID"}
            - {name: STUDENT_PASSWORD, value: "$PW"}
          resources:
            requests: {cpu: 100m, memory: 128Mi}
            limits: {cpu: "1", memory: 1Gi}
          securityContext:
            allowPrivilegeEscalation: false
            runAsNonRoot: true
            capabilities: {drop: [ALL]}
            seccompProfile: {type: RuntimeDefault}
          volumeMounts: [{name: scripts, mountPath: /scripts, readOnly: true}]
      volumes: [{name: scripts, configMap: {name: b2-k6-scripts}}]
YAML
echo $NAME
