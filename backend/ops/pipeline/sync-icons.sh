#!/usr/bin/env bash
# Data Dragon에 새 패치가 나왔는데 S3에 그 패치 아이콘 폴더가 없으면, main 활성 슬롯의 카탈로그 동기화를 불러 만든다.
# scheduling 서버에서 돈다. 앱은 서빙 패치(DB 최신 패치) 폴더의 아이콘을 내보내고, 폴더가 없으면 기동 때 이전 패치 폴더로 물러난다.
# 동기화는 챔피언, 아이템, 룬, 스펠 순서이고, 이미 있는 이미지는 앱이 건너뛴다. 마지막인 스펠 아이콘 하나로 폴더가 끝까지 찼는지 본다.
#
#   사용법: sync-icons.sh [--dry-run]
#   결과(GITHUB_OUTPUT이 있으면 거기에도 쓴다): patch=<major.minor>, synced=yes|no
#
#   UPSTREAM_CONF   Nginx upstream 파일 (기본값 /etc/nginx/conf.d/dfgg-upstream.conf)
#   DDRAGON_URL     Data Dragon 주소 (기본값 https://ddragon.leagueoflegends.com)
#   ICON_BASE_URL   아이콘 폴더 공개 주소 (기본값 https://techcourse-project-2026.s3.ap-northeast-2.amazonaws.com/dfgg/images)
#   SYNC_TIMEOUT    동기화 요청 하나를 기다릴 최대 초 (기본값 900)

set -Eeuo pipefail

upstream=${UPSTREAM_CONF:-/etc/nginx/conf.d/dfgg-upstream.conf}
ddragon=${DDRAGON_URL:-https://ddragon.leagueoflegends.com}
icons=${ICON_BASE_URL:-https://techcourse-project-2026.s3.ap-northeast-2.amazonaws.com/dfgg/images}
timeout=${SYNC_TIMEOUT:-900}
catalogs=(champions items runes summoner-spells)
dry_run=false

usage() { echo "usage: $0 [--dry-run]" >&2; exit 2; }
fail() { echo "error: $*" >&2; exit 1; }
output() {
  echo "$1"
  if [[ -n "${GITHUB_OUTPUT:-}" ]]; then echo "$1" >> "$GITHUB_OUTPUT"; fi
}

while (($#)); do
  case "$1" in
    --dry-run) dry_run=true; shift ;;
    *) usage ;;
  esac
done
[[ "$timeout" =~ ^[0-9]+$ ]] || fail "invalid SYNC_TIMEOUT: $timeout"

# 8080(Nginx)은 /admin을 막고 60초에 끊으므로 활성 슬롯 포트로 직접 부른다.
port=$(grep -oE '127\.0\.0\.1:[0-9]+' "$upstream" | cut -d: -f2) || fail "cannot read $upstream"
[[ "$port" =~ ^808[12]$ ]] || fail "unexpected upstream port: ${port:-none}"
base="http://127.0.0.1:$port"

latest=$(curl -sS --max-time 20 "$ddragon/api/versions.json" | jq -r '.[0]') || fail "cannot read Data Dragon versions"
[[ "$latest" =~ ^[0-9]+\.[0-9]+\. ]] || fail "unexpected Data Dragon version: $latest"
patch=$(cut -d. -f1-2 <<< "$latest")
marker="$icons/$patch/summoner-spells/SummonerFlash.png"

# 공개 버킷은 없는 객체에 403을 준다. 200, 403, 404 말고는 판단할 수 없으므로 멈춘다.
icon_status() {
  curl -sS --max-time 20 -o /dev/null -I -w '%{http_code}' "$marker" || echo 000
}

output "patch=$patch"
status=$(icon_status)
case "$status" in
  200)
    echo "icons for $patch already exist"
    output synced=no
    exit 0
    ;;
  403|404) echo "new patch $patch: icons missing ($marker -> $status)" ;;
  *) fail "cannot check icons for $patch: $marker -> $status" ;;
esac

readiness=$(curl --noproxy '*' -sS --max-time 10 "$base/actuator/health/readiness") || fail "active slot not reachable: $base"
jq -e '.status == "UP"' <<< "$readiness" > /dev/null || fail "active slot is not ready: $readiness"

if $dry_run; then
  for catalog in "${catalogs[@]}"; do echo "would POST $base/admin/$catalog"; done
  exit 0
fi

for catalog in "${catalogs[@]}"; do
  started=$(date +%s)
  code=$(curl --noproxy '*' -sS --max-time "$timeout" -o /dev/null -w '%{http_code}' -X POST "$base/admin/$catalog") \
    || fail "POST /admin/$catalog failed after $(( $(date +%s) - started ))s"
  [[ "$code" =~ ^2 ]] || fail "POST /admin/$catalog returned $code"
  echo "synced $catalog: $code, $(( $(date +%s) - started ))s"
done

status=$(icon_status)
[[ "$status" == 200 ]] || fail "icons for $patch are still missing after sync: $marker -> $status"
echo "icons for $patch synced"
output synced=yes
