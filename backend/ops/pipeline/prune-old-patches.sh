#!/usr/bin/env bash
# main에서 최근 패치 몇 개만 남기고 그보다 오래된 패치의 원본 경기 데이터를 지운다. scheduling 서버에서 돈다.
# 남긴 패치는 recent_patches에 저장한다. 집계와 추천이 이 목록을 최근 패치로 쓰므로, 여기서 정한 기준이 모두에 적용된다.
#
#   사용법: prune-old-patches.sh [--dry-run]
#   --dry-run  남길 패치와 지울 경기 수만 보여 준다. 목록도 저장하지 않는다
#
#   지우는 표: raw_matches, raw_match_timelines, normalized_match_participants와 그 이벤트, 룬, 구매 표.
#             패치별 집계 표는 건드리지 않는다.
#   경기의 패치: 정규화된 경기는 normalized_match_participants.patch, 아직 정규화 전이면 raw_data의 gameVersion.
#             패치를 읽지 못한 경기는 지우지 않는다.
#
#   PGSERVICE_MAIN      main 접속 libpq 서비스 이름 (기본값 main)
#   KEEP_PATCHES        남길 최근 패치 수 (기본값 2)
#   PRUNE_MIN_MATCHES   이 경기 수 이상 모인 패치만 "최근 패치"로 센다 (기본값 1000). 새 패치 경기 몇 건에 옛 패치가 지워지지 않게 한다
#   PRUNE_BATCH         한 트랜잭션에서 지울 경기 수 (기본값 2000)
set -euo pipefail

service=${PGSERVICE_MAIN:-main}
keep=${KEEP_PATCHES:-2}
min_matches=${PRUNE_MIN_MATCHES:-1000}
batch=${PRUNE_BATCH:-2000}
dry_run=false

fail() { echo "error: $*" >&2; exit 1; }
log() { echo "$(date +%H:%M:%S) $*"; }
db() { PGSERVICE=$service PGOPTIONS='-c client_min_messages=warning' psql -X -q -A -t -v ON_ERROR_STOP=1 "$@"; }

case "${1:-}" in
  --dry-run) dry_run=true ;;
  "") ;;
  *) echo "usage: $0 [--dry-run]" >&2; exit 2 ;;
esac
[[ "$keep" =~ ^[1-9][0-9]*$ ]] || fail "invalid KEEP_PATCHES: $keep"
[[ "$min_matches" =~ ^[0-9]+$ ]] || fail "invalid PRUNE_MIN_MATCHES: $min_matches"
[[ "$batch" =~ ^[1-9][0-9]*$ ]] || fail "invalid PRUNE_BATCH: $batch"

# 경기별 패치를 영구 작업 표에 모은다. 배치마다 새 연결이라 임시 표는 쓸 수 없다.
db <<SQL
DROP TABLE IF EXISTS prune_match_patch;
CREATE UNLOGGED TABLE prune_match_patch AS
SELECT DISTINCT match_id, patch FROM normalized_match_participants;
INSERT INTO prune_match_patch
SELECT raw.match_id, substring(raw.raw_data FROM '"gameVersion"\s*:\s*"([0-9]+\.[0-9]+)')
FROM raw_matches raw
WHERE NOT EXISTS (SELECT 1 FROM prune_match_patch known WHERE known.match_id = raw.match_id);
DELETE FROM prune_match_patch WHERE patch IS NULL OR patch !~ '^[0-9]+\.[0-9]+$';
CREATE INDEX ON prune_match_patch (match_id);
ANALYZE prune_match_patch;
SQL

# 경기가 충분히 모인 패치 중 최신 keep개. 숫자 순서로 비교한다(16.9 < 16.10).
kept=$(db -v keep="$keep" -v min="$min_matches" <<'SQL'
SELECT string_agg(patch, ',' ORDER BY major DESC, minor DESC) FROM (
  SELECT patch, split_part(patch, '.', 1)::int AS major, split_part(patch, '.', 2)::int AS minor
  FROM prune_match_patch GROUP BY patch HAVING count(*) >= :min
  ORDER BY major DESC, minor DESC LIMIT :keep
) recent
SQL
)
[[ -n "$kept" ]] || { db -c "DROP TABLE prune_match_patch"; fail "no patch has $min_matches matches; nothing pruned"; }
# 목록을 한 트랜잭션에서 바꾼다. 코드 배포 전이라 표가 없으면 건너뛴다(앱도 옛 코드라 이 표를 읽지 않는다).
if ! $dry_run && [[ "$(db -c "SELECT to_regclass('public.recent_patches') IS NOT NULL")" == t ]]; then
  db -v kept="$kept" <<'SQL'
BEGIN;
DELETE FROM recent_patches;
INSERT INTO recent_patches (patch) SELECT unnest(string_to_array(:'kept', ','));
COMMIT;
SQL
  log "saved recent patches: [$kept]"
fi
if [[ "$(tr ',' '\n' <<< "$kept" | wc -l)" -lt "$keep" ]]; then
  db -c "DROP TABLE prune_match_patch"
  log "only [$kept] has enough matches; keep everything"
  exit 0
fi
oldest_kept=${kept##*,}
log "keep patches: [$kept]"

# 남길 패치 중 가장 오래된 것보다 낮은 패치의 경기만 지운다. 더 새 패치(경기가 아직 적은 새 패치)는 남는다.
db -v oldest="$oldest_kept" <<'SQL'
DROP TABLE IF EXISTS prune_targets;
CREATE UNLOGGED TABLE prune_targets AS
SELECT match_id, patch FROM prune_match_patch
WHERE (split_part(patch, '.', 1)::int, split_part(patch, '.', 2)::int)
    < (split_part(:'oldest', '.', 1)::int, split_part(:'oldest', '.', 2)::int);
CREATE INDEX ON prune_targets (match_id);
DROP TABLE prune_match_patch;
SQL
db -F' ' -c "SELECT 'prune patch ' || patch || ': ' || count(*) || ' matches' FROM prune_targets GROUP BY patch ORDER BY patch" \
  | while IFS= read -r line; do log "$line"; done
total=$(db -c "SELECT count(*) FROM prune_targets")
if $dry_run || [[ "$total" == 0 ]]; then
  db -c "DROP TABLE prune_targets"
  log "done: $total matches to prune"
  exit 0
fi

# 자식 표부터 지운다. 정규화 표 일부는 배포 시점에 따라 없을 수 있어 있는 표만 고른다.
tables=()
for table in normalized_match_participant_item_events normalized_match_participant_item_purchases \
             normalized_match_participant_runes normalized_match_participants \
             raw_match_timelines raw_matches; do
  [[ "$(db -c "SELECT to_regclass('public.$table') IS NOT NULL")" == t ]] && tables+=("$table")
done

started=$(date +%s)
while :; do
  sql="CREATE TEMP TABLE chunk ON COMMIT DROP AS SELECT match_id FROM prune_targets ORDER BY match_id LIMIT $batch;"
  for table in "${tables[@]}"; do
    sql+=" DELETE FROM $table WHERE match_id IN (SELECT match_id FROM chunk);"
  done
  sql+=" DELETE FROM prune_targets WHERE match_id IN (SELECT match_id FROM chunk);"
  db -c "BEGIN; $sql COMMIT;" > /dev/null
  left=$(db -c "SELECT count(*) FROM prune_targets")
  log "pruned $(( total - left ))/$total matches"
  [[ "$left" == 0 ]] && break
done
db -c "DROP TABLE prune_targets"
log "done: $total matches pruned in $(( $(date +%s) - started ))s"
