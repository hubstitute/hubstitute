{{- define "hubstitute.fullname" -}}
{{- printf "%s-hubstitute" .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{- define "hubstitute.labels" -}}
app.kubernetes.io/name: hubstitute
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
helm.sh/chart: {{ printf "%s-%s" .Chart.Name .Chart.Version }}
{{- end -}}

{{- define "hubstitute.selector" -}}
app.kubernetes.io/name: hubstitute
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/component: {{ .component }}
{{- end -}}

{{- define "hubstitute.externalUrl" -}}
{{- if .Values.externalUrl -}}
{{- .Values.externalUrl -}}
{{- else -}}
{{- printf "http://%s.%s.svc.cluster.local:%v" (include "hubstitute.fullname" .) .Release.Namespace .Values.service.port -}}
{{- end -}}
{{- end -}}

{{- define "hubstitute.platforms" -}}
{{- $platforms := list -}}
{{- range $label, $image := .Values.act.platforms -}}
{{- $platforms = append $platforms (printf "%s=%s" $label $image) -}}
{{- end -}}
{{- join "," $platforms -}}
{{- end -}}
