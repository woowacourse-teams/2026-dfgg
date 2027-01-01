#!/usr/bin/env bash
# S3에 올린 덤프를 받아 prod DB에 교체해 넣고, 재기동이 필요한지 판단한다.
# 대상 서버에서 실행한다. 접속은 libpq 서비스 이름(--target 값)으로, ~/.pg_service.conf·~/.pgpass에 있어야 한다.
#
#   사용법: load-target.sh --target prod --dump <이름>
#   교체 전에 같은 덤프로 replicate.sh --dry-run을 먼저 돌려, 검사에 걸리면 prod를 건드리지 않고 멈춘다.
#   결과(GITHUB_OUTPUT이 있으면 거기에도 쓴다):
#     status=done|wait   wait는 main과 대상의 Flyway 버전이 달라 이번에는 건너뛴 것(코드 배포 중)
#     restart=yes|no     앱은 알림을 받아 스스로 새 패치로 바꾼다(confirm-serving-patch.sh로 확인).
#                        끝내 바꾸지 못한 서버가 있을 때만 yes
#     cache=ok|stale     교체 뒤 앱 서버들이 Build 캐시를 새 복제 버전으로 바꿨는지(confirm-build-cache.sh).
#                        stale이어도 테이블 교체는 끝났으므로 실패로 끝내지 않는다
#
#   DUMP_S3_PREFIX  덤프 위치 (기본값 s3://dfgg-prod/dfgg/backup)
#   DUMP_ROOT       서버의 덤프 폴더 (기본값 /opt/dfgg/replication)

set -Eeuo pipefail

here=$(cd "$(dirname "$0")" && pwd)
prefix=${DUMP_S3_PREFIX:-s3://dfgg-prod/dfgg/backup}
root=${DUMP_ROOT:-/opt/dfgg/replication}
target="" name=""

usage() { echo "usage: $0 --target prod --dump <name>" >&2; exit 2; }
fail() { echo "error: $*" >&2; exit 1; }
output() {
  echo "$1"
  if [[ -n "${GITHUB_OUTPUT:-}" ]]; then echo "$1" >> "$GITHUB_OUTPUT"; fi
}

while (($#)); do
  case "$1" in
    --target) [[ $# -ge 2 ]] || usage; target=$2; shift 2 ;;
    --dump) [[ $# -ge 2 ]] || usage; name=$2; shift 2 ;;
    *) usage ;;
  esac
done
[[ "$target" == prod ]] || usage
[[ "$name" =~ ^[A-Za-z0-9._-]+$ ]] || fail "invalid dump name: $name"
command -v psql > /dev/null || fail "psql is not installed"

recent_patches() {
  PGSERVICE=$target psql -X -q -A -t -v ON_ERROR_STOP=1 -f "$here/sql/recent-patches.sql"
}

dump="$root/$name"
mkdir -p "$root"
rm -rf "$dump"
aws s3 cp --recursive --only-show-errors "$prefix/$name/" "$dump/" || fail "cannot download $prefix/$name/"

set +e
"$here/replicate.sh" load --target "$target" --dump "$dump" --dry-run
code=$?
if [[ "$code" == 0 ]]; then
  "$here/replicate.sh" load --target "$target" --dump "$dump"
  code=$?
fi
set -e
if [[ "$code" == 3 ]]; then
  output status=wait
  output restart=no
  exit 0
fi
[[ "$code" == 0 ]] || fail "replicate.sh failed with $code"

patches=$(recent_patches)
echo "recent patches: [$patches]"
output status=done
if [[ -z "$patches" ]]; then
  echo "recent_patches is empty; skip serving patch check"
  output restart=no
elif "$here/confirm-serving-patch.sh" --expected "$patches"; then
  output restart=no
else
  echo "::warning::some servers still serve old patches (expected $patches)"
  output restart=yes
fi

# 앱은 pg_notify로 새 버전을 알아채고 새 세대를 채운 뒤 바꾼다.
version=$(PGSERVICE=$target psql -X -q -A -t -c "SELECT version FROM data_version WHERE name = 'serving_stats'" 2>/dev/null || true)
if [[ "$version" =~ ^[0-9]+$ ]] && "$here/confirm-build-cache.sh" --expected "$version"; then
  output cache=ok
elif [[ "$version" =~ ^[0-9]+$ ]]; then
  echo "::warning::some servers still serve Build cache older than stats version $version"
  output cache=stale
else
  echo "data_version not found; skip Build cache check"
  output cache=ok
fi

rm -rf "$dump"
