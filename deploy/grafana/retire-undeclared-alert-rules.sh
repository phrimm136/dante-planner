#!/usr/bin/env bash
# Delete each alert rule in the managed folder that no rule file declares (the audit's undeclared set).
# Usage: GRAFANA_URL=... GRAFANA_TOKEN=... bash retire-undeclared-alert-rules.sh
set -euo pipefail
: "${GRAFANA_URL:?set GRAFANA_URL}"
: "${GRAFANA_TOKEN:?set GRAFANA_TOKEN}"

auth=(-H "Authorization: Bearer ${GRAFANA_TOKEN}")
get() { curl -sS --fail-with-body "${auth[@]}" "${GRAFANA_URL}$1"; }

FOLDER="${GRAFANA_ALERT_FOLDER:-danteplanner-alerts}"
folders=$(get /api/folders) || { echo "listing folders failed: ${folders}"; exit 1; }
folder_uids=$(printf '%s' "$folders" | jq -r --arg t "$FOLDER" '.[] | select(.title==$t) | .uid')
[ -n "$folder_uids" ] || { echo "folder ${FOLDER} not found"; exit 1; }
[[ "$folder_uids" != *$'\n'* ]] || { echo "more than one folder is titled ${FOLDER}; retiring nothing:"; echo "$folder_uids"; exit 1; }
live=$(get /api/v1/provisioning/alert-rules) || { echo "listing alert rules failed: ${live}"; exit 1; }
retiring=$(printf '%s' "$live" | python3 "$(dirname "$0")/rules.py" retirements "$folder_uids")

retired=0
while IFS=$'\t' read -r uid title; do
  [ -n "$uid" ] || continue
  resp=$(curl -sS -w '\n%{http_code}' "${auth[@]}" -H "X-Disable-Provenance: true" -X DELETE \
    "${GRAFANA_URL}/api/v1/provisioning/alert-rules/${uid}") || resp=$'\n000'
  code=${resp##*$'\n'}
  [ "$code" = 204 ] || { echo "   FAILED retiring ${title} (uid ${uid}, HTTP ${code}): ${resp%$'\n'*}"; exit 1; }
  echo "   retired: ${title}  (uid ${uid})"
  retired=$((retired + 1))
done <<< "$retiring"
echo "== done: ${retired} undeclared rule(s) retired from folder ${FOLDER}"
