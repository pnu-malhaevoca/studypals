{{- define "studypals.image" -}}
{{- if kindIs "float64" .tag -}}
{{- fail (printf "%s: image.tag must be a quoted string" .repository) -}}
{{- end -}}
{{- printf "%s:%s" (required "image.repository is required" .repository) (required "image.tag is required" .tag | toString) -}}
{{- end -}}

{{- define "studypals.apiGitSha" -}}
{{- if .Values.api.gitSha -}}
{{- .Values.api.gitSha -}}
{{- else if regexMatch "^[0-9a-f]{7,40}$" (.Values.api.image.tag | toString) -}}
{{- .Values.api.image.tag -}}
{{- else -}}
unknown
{{- end -}}
{{- end -}}
