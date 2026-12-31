#!/usr/bin/env bash
# 복제 뒤, Nginx upstream의 각 앱 서버가 Build 캐시를 새 복제 버전으로 바꿨는지 확인한다.
# 앱은 보통 pg_notify로 바로 알아챈다. 알림을 놓친 서버는 POST /admin/build-cache/refresh로 다시 읽게 한다.
#
#   사용법: confirm-build-cache.sh --expected <복제 버전>
#   결과: 모든 서버가 따라왔으면 0, 끝내 뒤처진 서버가 있으면 4. upstream 파일이 없으면 확인하지 않고 0.
#
#   UPSTREAM_CONF          Nginx upstream 파일 (기본값 /etc/nginx/conf.d/dfgg-upstream.conf)
#   CACHE_CONFIRM_TIMEOUT  서버마다 기다리는 최대 초 (기본값 180, 새 세대 워밍업 상한 45초보다 길게)
#   CACHE_REFRESH_AFTER    이 초가 지나도 안 따라오면 갱신을 요청한다 (기본값 30)
#   CACHE_POLL_INTERVAL    확인 간격 초 (기본값 3)

set -Eeuo pipefail

upstream=${UPSTREAM_CONF:-/etc/nginx/conf.d/dfgg-upstream.conf}
timeout=${CACHE_CONFIRM_TIMEOUT:-180}
refresh_after=${CACHE_REFRESH_AFTER:-30}
interval=${CACHE_POLL_INTERVAL:-3}
expected=""

usage() { echo "usage: $0 --expected <version>" >&2; exit 2; }
log() { echo "$(date +%H:%M:%S) $*"; }

while (($#)); do
  case "$1" in
    --expected) [[ $# -ge 2 ]] || usage; expected=$2; shift 2 ;;
    *) usage ;;
  esac
done
[[ "$expected" =~ ^[0-9]+$ ]] || usage

if [[ ! -r "$upstream" ]]; then
  log "build cache: skip (no upstream file $upstream)"
  exit 0
fi
# 8080(Nginx)은 /admin을 막으므로 upstream에 적힌 앱 주소로 직접 부른다.
mapfile -t servers < <(grep -oE '^[[:space:]]*server[[:space:]]+[^[:space:];]+' "$upstream" | awk '{ print $2 }')
if (( ${#servers[@]} == 0 )); then
  log "build cache: skip (no server in $upstream)"
  exit 0
fi

# 응답 JSON에서 servingVersion만 꺼낸다. 404(캐시를 끈 서버)는 off.
serving_version() {
  local body code
  body=$(curl --noproxy '*' -sS --max-time 5 -w '\n%{http_code}' "http://$1/admin/build-cache" 2>/dev/null) || { echo error; return; }
  code=${body##*$'\n'}
  body=${body%$'\n'*}
  if [[ "$code" == 404 ]]; then echo off; return; fi
  if [[ "$code" != 200 ]]; then echo error; return; fi
  grep -oE '"servingVersion"[[:space:]]*:[[:space:]]*[0-9]+' <<< "$body" | grep -oE '[0-9]+$' || echo error
}

confirm() {
  local server=$1 started now version refreshed=false
  started=$(date +%s)
  while true; do
    version=$(serving_version "$server")
    if [[ "$version" == off ]]; then
      log "build cache: $server cache off"
      return 0
    fi
    if [[ "$version" =~ ^[0-9]+$ ]] && (( version >= expected )); then
      log "build cache: $server serving $version"
      return 0
    fi
    now=$(date +%s)
    if (( now - started >= timeout )); then
      log "build cache: $server still serving ${version} (expected $expected)"
      return 1
    fi
    if ! $refreshed && (( now - started >= refresh_after )); then
      log "build cache: $server serving ${version}, requesting refresh"
      curl --noproxy '*' -sS --max-time 10 -o /dev/null -X POST "http://$server/admin/build-cache/refresh" || true
      refreshed=true
    fi
    sleep "$interval"
  done
}

stale=0
for server in "${servers[@]}"; do
  confirm "$server" || stale=$((stale + 1))
done
if (( stale > 0 )); then
  echo "warning: $stale server(s) did not switch to stats version $expected" >&2
  exit 4
fi
