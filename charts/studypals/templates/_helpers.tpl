{{- define "studypals.image" -}}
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
