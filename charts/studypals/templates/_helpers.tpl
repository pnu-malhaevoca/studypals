{{- define "studypals.image" -}}
{{- if kindIs "float64" .tag -}}
{{- fail (printf "%s: image.tag must be a quoted string" .repository) -}}
{{- end -}}
{{- printf "%s:%s" (required "image.repository is required" .repository) (required "image.tag is required" .tag | toString) -}}
{{- end -}}

{{- /* Keys the existingSecret must hold. api reads each one by secretKeyRef. */ -}}
{{- define "studypals.secretKeys" -}}
POSTGRESQL_USER POSTGRESQL_PASSWORD POSTGRESQL_DATABASE REDIS_PASSWORD JWT_SECRET
{{- end -}}

{{- /* Keys the existingSecret may hold. Pods read them with optional: true.
INTERNAL_API_TOKEN (#59): admin calls api's internal API with it; absent turns that API off. */ -}}
{{- define "studypals.optionalSecretKeys" -}}
INTERNAL_API_TOKEN
{{- end -}}

{{- /* checksum/secret for a pod: hash of the sealed values of the keys it reads and picks up on a restart.
Call with (list $ (list "KEY" ...)). Pods sharing a key list it on both sides so they roll together:
JWT_SECRET (api, vision) and INTERNAL_API_TOKEN (api, admin).
Database and Redis credentials are left out. postgres and redis only pick up a new password
when they restart, so rolling api alone would leave it with credentials they do not accept yet.
Empty when the Secret is managed by hand. */ -}}
{{- define "studypals.secretChecksum" -}}
{{- $root := index . 0 -}}
{{- if $root.Values.sealedSecret.enabled -}}
{{- $encrypted := $root.Values.sealedSecret.encryptedData | default dict -}}
{{- $values := list -}}
{{- range index . 1 -}}
{{- $values = append $values (get $encrypted . | toString) -}}
{{- end -}}
{{- $values | toJson | sha256sum -}}
{{- end -}}
{{- end -}}

{{- /* NetworkPolicy peer: Prometheus of the team1 MonitoringStack that scrapes api and vision (k8s/monitoring). */ -}}
{{- define "studypals.prometheusPeer" -}}
{{- $prometheus := .Values.networkPolicy.prometheus | default dict -}}
- namespaceSelector:
    matchLabels:
      kubernetes.io/metadata.name: {{ required "networkPolicy.prometheus.namespace is required" $prometheus.namespace | quote }}
  podSelector:
    matchLabels:
      {{- required "networkPolicy.prometheus.podLabels is required" $prometheus.podLabels | toYaml | nindent 6 }}
{{- end -}}

{{- define "studypals.apiGitSha" -}}
{{- if and (ne .Values.api.gitSha nil) (not (kindIs "string" .Values.api.gitSha)) -}}
{{- fail "api.gitSha must be a quoted string; use --set-string for CLI overrides" -}}
{{- end -}}
{{- if .Values.api.gitSha -}}
{{- .Values.api.gitSha -}}
{{- else if regexMatch "^[0-9a-f]{7,40}$" (.Values.api.image.tag | toString) -}}
{{- .Values.api.image.tag -}}
{{- else -}}
unknown
{{- end -}}
{{- end -}}
