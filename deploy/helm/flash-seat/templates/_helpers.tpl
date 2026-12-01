{{- define "flash-seat.labels" -}}
app.kubernetes.io/part-of: flash-seat
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end }}
