#!/usr/bin/env bash
# DB를 pg_dump -Fc로 떠서 S3에 바로 올린다. 서버 디스크에 중간 파일을 두지 않는다.
#
#   사용법: backup-db.sh <이름> [pg_dump 옵션...]
#     backup-db.sh main                  db-main: main DB 전체 (주 1회)
#     backup-db.sh feedback -t feedback  prod: feedback 테이블만 (매일)
#
#   PGSERVICE         접속할 libpq 서비스 이름 (기본값 main)
#   BACKUP_S3_PREFIX  올릴 위치 (기본값 s3://dfgg-prod/dfgg/backup). 그 아래 backup-YYMMDD/<이름>-HHMM.dump로 올린다
#
#   실행마다 파일 이름이 달라 앞선 덤프를 덮어쓰지 않는다. 덤프가 끝까지 성공했을 때만 같은 이름의 .ok에 크기를 적어 올린다.
#   실패한 덤프는 지울 권한이 없어 남으므로, 복구할 때는 .ok가 있는 덤프만 쓴다.

set -Eeuo pipefail

name=${1:?usage: backup-db.sh <name> [pg_dump options...]}
shift
[[ "$name" =~ ^[a-z][a-z0-9-]*$ ]] || { echo "invalid name: $name" >&2; exit 2; }

export PGSERVICE=${PGSERVICE:-main}
prefix=${BACKUP_S3_PREFIX:-s3://dfgg-prod/dfgg/backup}
key="$prefix/backup-$(date +%y%m%d)/$name-$(date +%H%M).dump"

# 스트림 업로드는 크기를 모르면 조각 수 한도(1만 개 x 8MB)에 걸린다. DB 크기를 상한으로 알려 준다.
db_bytes=$(psql -X -A -t -v ON_ERROR_STOP=1 -c "SELECT pg_database_size(current_database())")

echo "[$(date +%T)] dump $PGSERVICE -> $key (db $((db_bytes / 1024 / 1024))MB)"
pg_dump -Fc -Z 6 --exclude-table='tmp_*' "$@" \
  | aws s3 cp --only-show-errors --expected-size "$db_bytes" - "$key"

size=$(aws s3api head-object --bucket "$(cut -d/ -f3 <<< "$key")" --key "$(cut -d/ -f4- <<< "$key")" \
  --query ContentLength --output text)
(( size > 0 )) || { echo "empty dump: $key" >&2; exit 1; }
printf 'size=%s\nat=%s\n' "$size" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" | aws s3 cp --only-show-errors - "$key.ok"
echo "[$(date +%T)] done $((size / 1024 / 1024))MB"
