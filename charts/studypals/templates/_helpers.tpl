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
