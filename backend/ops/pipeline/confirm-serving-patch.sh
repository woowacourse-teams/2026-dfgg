#!/usr/bin/env bash
# 복제 뒤, Nginx upstream의 각 앱 서버가 패치 캐시를 새 최근 패치로 바꿨는지 확인한다.
# 앱은 보통 pg_notify로 바로 알아챈다. 따라오지 않은 서버는 POST /admin/serving-patch/refresh로 다시 읽게 한다.
#
#   사용법: confirm-serving-patch.sh --expected <최근 패치. 높은 패치부터 쉼표 구분, 예: 16.24,16.23>
#   결과: 모든 서버가 따라왔으면 0, 끝내 뒤처진 서버가 있거나 파일에서 서버를 찾지 못하면 4.
#         upstream 파일이 없으면 확인하지 않고 0.
#
#   앱의 recommendation.recent-patch-window-size는 prune-old-patches.sh의 KEEP_PATCHES와 같아야 한다. 다르면 늘 뒤처진 것으로 본다.
#
#   UPSTREAM_CONF          Nginx upstream 파일 (기본값 /etc/nginx/conf.d/dfgg-upstream.conf)
#   PATCH_CONFIRM_TIMEOUT  서버마다 기다리는 최대 초 (기본값 120)
#   PATCH_REFRESH_AFTER    따라오지 않으면 이 초마다 갱신을 요청한다 (기본값 30)
#   PATCH_POLL_INTERVAL    확인 간격 초 (기본값 3)

set -Eeuo pipefail

upstream=${UPSTREAM_CONF:-/etc/nginx/conf.d/dfgg-upstream.conf}
timeout=${PATCH_CONFIRM_TIMEOUT:-120}
refresh_after=${PATCH_REFRESH_AFTER:-30}
interval=${PATCH_POLL_INTERVAL:-3}
expected=""

usage() { echo "usage: $0 --expected <patch,patch>" >&2; exit 2; }
log() { echo "$(date +%H:%M:%S) $*"; }

while (($#)); do
  case "$1" in
    --expected) [[ $# -ge 2 ]] || usage; expected=$2; shift 2 ;;
    *) usage ;;
  esac
done
[[ "$expected" =~ ^[0-9]+\.[0-9]+(,[0-9]+\.[0-9]+)*$ ]] || usage

if [[ ! -r "$upstream" ]]; then
  log "serving patch: skip (no upstream file $upstream)"
  exit 0
fi
# 8080(Nginx)은 /admin을 막으므로 upstream에 적힌 앱 주소로 직접 부른다.
mapfile -t servers < <(sed 's/#.*//' "$upstream" | grep -oE '(^|[[:space:]{;])server[[:space:]]+[^[:space:];]+' | awk '{ print $NF }')
if (( ${#servers[@]} == 0 )); then
  echo "warning: no server in $upstream; cannot confirm serving patches" >&2
  exit 4
fi

# 응답 JSON에서 recentPatches만 꺼낸다. 응답이 없거나 2xx가 아니면 error.
serving_patches() {
  local body
  body=$(curl --noproxy '*' -sS --fail --max-time 5 "http://$1/admin/serving-patch" 2>/dev/null) || { echo error; return; }
  sed -nE 's/.*"recentPatches"[[:space:]]*:[[:space:]]*"([0-9.,]*)".*/\1/p' <<< "$body"
}

confirm() {
  local server=$1 started asked now patches
  started=$(date +%s)
  asked=$started
  while true; do
    patches=$(serving_patches "$server")
    if [[ "$patches" == "$expected" ]]; then
      log "serving patch: $server serving $patches"
      return 0
    fi
    now=$(date +%s)
    if (( now - started >= timeout )); then
      log "serving patch: $server still serving ${patches:-none} (expected $expected)"
      return 1
    fi
    if (( now - asked >= refresh_after )); then
      log "serving patch: $server serving ${patches:-none}, requesting refresh"
      curl --noproxy '*' -sS --max-time 10 -o /dev/null -X POST "http://$server/admin/serving-patch/refresh" || true
      asked=$now
    fi
    sleep "$interval"
  done
}

stale=0
for server in "${servers[@]}"; do
  confirm "$server" || stale=$((stale + 1))
done
if (( stale > 0 )); then
  echo "warning: $stale server(s) did not switch to recent patches $expected" >&2
  exit 4
fi
