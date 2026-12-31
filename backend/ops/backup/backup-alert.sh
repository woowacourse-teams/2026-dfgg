#!/usr/bin/env bash
# 백업 유닛이 실패하면 Slack으로 알린다. systemd OnFailure로 불린다.
#
#   사용법: backup-alert.sh <실패한 유닛 이름>
#   ALERT_WEBHOOK_URL  Slack Incoming Webhook. ~/.config/dfgg/alert.env에 둔다(파이프라인 알림과 같은 주소)

set -euo pipefail

unit=${1:?usage: backup-alert.sh <unit>}
if [[ -z "${ALERT_WEBHOOK_URL:-}" ]]; then
  echo "ALERT_WEBHOOK_URL is not set in ~/.config/dfgg/alert.env; $unit failure was not delivered" >&2
  exit 1
fi

log=$(journalctl --user -u "$unit" -n 5 -o cat --no-pager 2>/dev/null || true)
text=$(printf ':rotating_light: *[DB 백업 실패]* %s (%s)\n```%s```' "$unit" "$(hostname)" "$log")
jq -n --arg text "$text" '{text: $text}' \
  | curl -fsS --max-time 10 -H 'Content-Type: application/json' --data-binary @- "$ALERT_WEBHOOK_URL" > /dev/null
echo "alerted: $unit"
