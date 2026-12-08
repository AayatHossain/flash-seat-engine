{{- define "flash-seat.labels" -}}
app.kubernetes.io/part-of: flash-seat
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end }}

{{/*
A secret value: the development default, or with secrets.generate a random one that later upgrades keep.
Usage: include "flash-seat.secretValue" (list $ "<secret name>" "<key>" "<development default>")
*/}}
{{- define "flash-seat.secretValue" -}}
{{- $root := index . 0 -}}
{{- $name := index . 1 -}}
{{- $key := index . 2 -}}
{{- if $root.Values.secrets.generate -}}
{{- $existing := lookup "v1" "Secret" $root.Release.Namespace $name -}}
{{- if and $existing (hasKey $existing.data $key) -}}
{{- index $existing.data $key | b64dec -}}
{{- else -}}
{{- randAlphaNum 40 -}}
{{- end -}}
{{- else -}}
{{- index . 3 -}}
{{- end -}}
{{- end }}
