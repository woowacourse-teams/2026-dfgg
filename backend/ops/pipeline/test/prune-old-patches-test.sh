#!/usr/bin/env bash
# prune-old-patches.sh를 로컬 Postgres로 시험한다.
#
#   사용법 (Docker, 저장소 루트에서):
#   docker run --rm -e POSTGRES_PASSWORD=test -v "$PWD/backend/ops/pipeline:/w:ro" postgres:16 \
#     bash -c 'docker-entrypoint.sh postgres > /dev/null 2>&1 & until pg_isready -q -h localhost; do sleep 1; done; sleep 2;
#              PGHOST=localhost PGUSER=postgres PGPASSWORD=test /w/test/prune-old-patches-test.sh'
set -uo pipefail

pipeline=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
passed=0
failed=0

check() {
  local name=$1
  shift
  if "$@"; then passed=$((passed + 1)); echo "  ok   $name"; else failed=$((failed + 1)); echo "  FAIL $name"; fi
}
eq() { [[ "$1" == "$2" ]] || { echo "     expected [$2] got [$1]"; return 1; }; }
has() { [[ "$2" == *"$1"* ]] || { echo "     [$1] not in output"; return 1; }; }
sql() { psql -X -q -A -t -v ON_ERROR_STOP=1 -d prune_test -c "$1"; }

cat > "$work/service.conf" <<EOF
[main]
host=${PGHOST:-localhost}
dbname=prune_test
user=${PGUSER:-postgres}
EOF
export PGSERVICEFILE=$work/service.conf PGSERVICE_MAIN=main PRUNE_MIN_MATCHES=3 PRUNE_BATCH=2
saved() { sql "SELECT string_agg(patch, ',' ORDER BY patch) FROM recent_patches"; }
prune() { "$pipeline/prune-old-patches.sh" "$@" 2>&1; }

psql -X -q -d postgres -c "DROP DATABASE IF EXISTS prune_test" -c "CREATE DATABASE prune_test"
sql "CREATE TABLE raw_matches (match_id varchar(32) PRIMARY KEY, raw_data text);
     CREATE TABLE raw_match_timelines (match_id varchar(32) PRIMARY KEY, raw_data text);
     CREATE TABLE normalized_match_participants (match_id varchar(32), patch varchar(16));
     CREATE TABLE normalized_match_participant_item_events (match_id varchar(32), patch varchar(16));
     CREATE TABLE normalized_match_participant_runes (match_id varchar(32), patch varchar(16));
     CREATE TABLE champion_item_stats (patch varchar(16));
     CREATE TABLE recent_patches (patch varchar(16) PRIMARY KEY);
     INSERT INTO recent_patches VALUES ('16.8'), ('16.7');
     INSERT INTO champion_item_stats VALUES ('16.8')"

# 패치마다 경기 수: 16.8 3건, 16.9 3건, 16.10 3건(정규화됨), 16.11 1건(새 패치, 아직 적음), 패치를 못 읽는 경기 1건.
add() {
  local id=$1 patch=$2 normalized=$3
  sql "INSERT INTO raw_matches VALUES ('$id', '{\"info\":{\"gameVersion\":\"$patch.123.4567\"}}');
       INSERT INTO raw_match_timelines VALUES ('$id', '{}')"
  if [[ "$normalized" == yes ]]; then
    sql "INSERT INTO normalized_match_participants VALUES ('$id', '$patch'), ('$id', '$patch');
         INSERT INTO normalized_match_participant_item_events VALUES ('$id', '$patch');
         INSERT INTO normalized_match_participant_runes VALUES ('$id', '$patch')"
  fi
}
for n in 1 2 3; do add "KR_8$n" 16.8 yes; add "KR_9$n" 16.9 no; add "KR_10$n" 16.10 yes; done
add KR_111 16.11 no
sql "INSERT INTO raw_matches VALUES ('KR_X', '{\"info\":{}}')"

out=$(prune --dry-run)
while IFS= read -r line; do echo "     | $line"; done <<< "$out"
check "경기가 충분한 패치 중 최신 2개를 남긴다 (16.9는 숫자 순서로 16.10보다 낮다)" has "keep patches: [16.10,16.9]" "$out"
check "dry-run은 지울 경기 수만 보여 준다" has "3 matches to prune" "$out"
check "dry-run은 아무것도 지우지 않는다" eq "$(sql 'SELECT count(*) FROM raw_matches')" 11
check "dry-run은 최근 패치 목록을 바꾸지 않는다" eq "$(saved)" "16.7,16.8"
check "작업 표를 남기지 않는다" eq "$(sql "SELECT count(*) FROM pg_tables WHERE tablename LIKE 'prune_%'")" 0

out=$(prune)
while IFS= read -r line; do echo "     | $line"; done <<< "$out"
check "남긴 패치를 최근 패치 목록으로 저장한다 (경기가 적은 16.11은 넣지 않는다)" eq "$(saved)" "16.10,16.9"
check "가장 오래된 패치의 원본 경기를 지운다" eq "$(sql "SELECT count(*) FROM raw_matches WHERE match_id LIKE 'KR_8%'")" 0
check "타임라인도 지운다" eq "$(sql "SELECT count(*) FROM raw_match_timelines WHERE match_id LIKE 'KR_8%'")" 0
check "정규화 표와 이벤트, 룬도 지운다" eq "$(sql "SELECT (SELECT count(*) FROM normalized_match_participants WHERE patch = '16.8') + (SELECT count(*) FROM normalized_match_participant_item_events WHERE patch = '16.8') + (SELECT count(*) FROM normalized_match_participant_runes WHERE patch = '16.8')")" 0
check "정규화 전 경기도 raw_data의 패치로 남긴다" eq "$(sql "SELECT count(*) FROM raw_matches WHERE match_id LIKE 'KR_9%'")" 3
check "경기가 적은 새 패치는 남긴다" eq "$(sql "SELECT count(*) FROM raw_matches WHERE match_id = 'KR_111'")" 1
check "패치를 못 읽은 경기는 남긴다" eq "$(sql "SELECT count(*) FROM raw_matches WHERE match_id = 'KR_X'")" 1
check "패치별 집계 표는 건드리지 않는다" eq "$(sql 'SELECT count(*) FROM champion_item_stats')" 1
check "작업 표를 남기지 않는다 (삭제 뒤)" eq "$(sql "SELECT count(*) FROM pg_tables WHERE tablename LIKE 'prune_%'")" 0

out=$(prune)
check "다시 돌리면 지울 것이 없다" has "0 matches to prune" "$out"

out=$(KEEP_PATCHES=5 prune)
check "남길 만큼 패치가 없으면 아무것도 지우지 않는다" has "keep everything" "$out"
check "그래도 경기가 충분한 패치는 저장한다" eq "$(saved)" "16.10,16.9"

out=$(PRUNE_MIN_MATCHES=100 prune)
check "경기가 충분한 패치가 없으면 목록을 그대로 둔다" eq "$(saved)" "16.10,16.9"

sql "DROP TABLE recent_patches"
out=$(prune)
check "목록 테이블이 없는 옛 스키마에서도 정리는 끝난다" has "0 matches to prune" "$out"

echo "passed=$passed failed=$failed"
[[ "$failed" == 0 ]]
