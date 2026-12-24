#!/usr/bin/env bash
# main 통계를 다시 계산한다. scheduling 서버에서 돈다. 방식은 AGGREGATE_MODE로 고른다.
#   http  (기본값) 활성 슬롯의 POST /admin/mining/all을 한 번 부른다. 통계 4종이 트랜잭션 하나다.
#   batch Spring Batch Job(statsAggregationJob, #326)을 활성 슬롯과 같은 이미지, 설정의 일회성 컨테이너로 돌린다.
#         단계마다 커밋하고, 같은 날짜로 다시 돌리면 실패한 단계부터 이어 간다. 서빙 슬롯이 재기동돼도 끊기지 않는다.
#         실패하면 DB가 다시 연결을 받을 때까지 기다린 뒤 같은 날짜로 자동으로 이어 간다(최대 AGGREGATE_RETRIES번).
# 집계 단계와 순서는 앱이 정한다. 이 스크립트는 실행과 판정만 한다.
#
#   사용법: aggregate-main.sh [--dry-run]
#   --dry-run  활성 슬롯을 확인하고 실행할 명령만 보여 준다
#
#   UPSTREAM_CONF       Nginx upstream 파일 (기본값 /etc/nginx/conf.d/dfgg-upstream.conf)
#   AGGREGATE_MODE      http | batch (기본값 http)
#   AGGREGATE_TIMEOUT   http: 집계 응답을 기다릴 최대 초 (기본값 3600)
#   AGGREGATE_RUN_DATE  batch: Job 식별 날짜 YYYY-MM-DD (기본값 오늘, KST). 실패한 날짜를 다시 돌릴 때 준다
#   AGGREGATE_MEMORY    batch: 컨테이너 메모리 상한 (기본값 650m)
#   AGGREGATE_HEAP      batch: 최대 힙 (기본값 384m)
#   AGGREGATE_RETRIES     batch: 실패 뒤 이어서 다시 돌릴 최대 횟수 (기본값 3, 0이면 다시 돌리지 않음)
#   AGGREGATE_RETRY_DELAY batch: 실패 직후 DB 확인 전에 기다릴 초 (기본값 120). 장애 복구가 막 시작된 DB를 건드리지 않는다
#   AGGREGATE_DB_WAIT     batch: DB가 다시 연결을 받기까지 기다릴 최대 초 (기본값 1800)
#   AGGREGATE_DB_POLL     batch: DB 연결 확인 간격 초 (기본값 15)
#   AGGREGATE_DB_PROBE    batch: DB 확인 명령 (기본값: 슬롯 .env의 DB_URL 호스트, 포트로 TCP 연결. 시험에서 바꾼다)
#   PODMAN, AGGREGATE_SLEEP  batch: podman, sleep 명령 (시험에서 바꾼다)

set -Eeuo pipefail

upstream=${UPSTREAM_CONF:-/etc/nginx/conf.d/dfgg-upstream.conf}
mode=${AGGREGATE_MODE:-http}
timeout=${AGGREGATE_TIMEOUT:-3600}
run_date=${AGGREGATE_RUN_DATE:-$(TZ=Asia/Seoul date +%F)}
memory=${AGGREGATE_MEMORY:-650m}
heap=${AGGREGATE_HEAP:-384m}
podman=${PODMAN:-podman}
retries=${AGGREGATE_RETRIES:-3}
retry_delay=${AGGREGATE_RETRY_DELAY:-120}
db_wait=${AGGREGATE_DB_WAIT:-1800}
db_poll=${AGGREGATE_DB_POLL:-15}
sleeper=${AGGREGATE_SLEEP:-sleep}
container=dfgg-aggregation
dry_run=false

usage() { echo "usage: $0 [--dry-run]" >&2; exit 2; }
fail() { echo "error: $*" >&2; exit 1; }

while (($#)); do
  case "$1" in
    --dry-run) dry_run=true; shift ;;
    *) usage ;;
  esac
done
[[ "$mode" =~ ^(http|batch)$ ]] || fail "invalid AGGREGATE_MODE: $mode"
[[ "$timeout" =~ ^[0-9]+$ ]] || fail "invalid AGGREGATE_TIMEOUT: $timeout"
[[ "$run_date" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || fail "invalid AGGREGATE_RUN_DATE: $run_date"
for value in "$retries" "$retry_delay" "$db_wait" "$db_poll"; do
  [[ "$value" =~ ^[0-9]+$ ]] || fail "retry settings must be non-negative integers: $value"
done

# 8080(Nginx)은 60초 타임아웃에 걸리므로 활성 슬롯 포트로 직접 부른다.
port=$(grep -oE '127\.0\.0\.1:[0-9]+' "$upstream" | cut -d: -f2) || fail "cannot read $upstream"
case "$port" in
  8081) slot=blue ;;
  8082) slot=green ;;
  *) fail "unexpected upstream port: ${port:-none}" ;;
esac
base="http://127.0.0.1:$port"

run_http() {
  # body는 EXIT trap이 함수가 끝난 뒤에 지우므로 전역으로 둔다.
  local readiness code started elapsed failed completed
  readiness=$(curl --noproxy '*' -sS --max-time 10 "$base/actuator/health/readiness") || fail "active slot not reachable: $base"
  jq -e '.status == "UP"' <<< "$readiness" > /dev/null || fail "active slot is not ready: $readiness"

  if $dry_run; then
    echo "would POST $base/admin/mining/all (timeout ${timeout}s)"
    exit 0
  fi

  body=$(mktemp)
  trap 'rm -f "$body"' EXIT
  started=$(date +%s)
  echo "aggregate: POST $base/admin/mining/all"
  code=$(curl --noproxy '*' -sS --max-time "$timeout" -X POST -o "$body" -w '%{http_code}' \
    "$base/admin/mining/all") || fail "request failed after $(( $(date +%s) - started ))s"
  elapsed=$(( $(date +%s) - started ))

  if [[ "$code" != 200 ]]; then
    failed=$(jq -r '.failedStep // "unknown"' "$body" 2> /dev/null || echo unknown)
    completed=$(jq -r '(.completedSteps // []) | join(",")' "$body" 2> /dev/null || true)
    fail "aggregation failed: http=$code step=$failed completed=[${completed}] elapsed=${elapsed}s"
  fi

  jq -r '.steps[] | "step \(.name): \(.durationMillis)ms"' "$body"
  echo "aggregate done: $(jq -r '.steps | length' "$body") steps, ${elapsed}s"
}

# 활성 슬롯과 같은 이미지, 환경 파일, 마운트로 Job 하나를 돌리고 끝낸다(dfgg@.container와 같은 값).
# 웹과 수집 스케줄러는 끈다. 컨테이너 이름이 하나라 같은 서버에서 집계가 겹쳐 돌 수 없다.
# 겹치지 않음을 확인했으므로 STARTED로 남은 실행은 복구(recover-stale)한 뒤 시작한다.
run_batch() {
  local started elapsed status=0
  local -a command=(
    "$podman" run --rm --name "$container"
    --network host --userns keep-id --memory "$memory"
    --env-file "/etc/dfgg/$slot.env" --env-file "/opt/dfgg/$slot/model.env"
    -v "/opt/dfgg/$slot/.env:/app/.env:ro" -v "/opt/dfgg/$slot/model:/models:ro" -v "$HOME/logs:$HOME/logs"
    -e TZ=Asia/Seoul -e LTR_MODEL_PATH=file:/models/core/model.json -e DFGG_SLOT=aggregation
    -e "LOGGING_FILE_NAME=$HOME/logs/dfgg-aggregation.log" -e "JAVA_TOOL_OPTIONS=-Xms128m -Xmx$heap"
    "localhost/dfgg:$slot"
    --spring.main.web-application-type=none
    --spring.batch.job.enabled=true --spring.batch.job.name=statsAggregationJob
    --dfgg.batch.exit-after-run=true --dfgg.batch.recover-stale=true
    --collection.scheduler.enabled=false --pro-picks.scheduler.enabled=false
    "runDate=$run_date"
  )

  if $dry_run; then
    echo "would run: ${command[*]}"
    exit 0
  fi

  if "$podman" container exists "$container"; then
    fail "aggregation container already exists: $container (another aggregation is running or was left behind)"
  fi

  local attempt=1 max_attempts=$((retries + 1))
  started=$(date +%s)
  while true; do
    status=0
    echo "aggregate: statsAggregationJob runDate=$run_date image=localhost/dfgg:$slot attempt=$attempt/$max_attempts"
    "${command[@]}" || status=$?
    elapsed=$(( $(date +%s) - started ))
    if (( status == 0 )); then
      echo "aggregate done: statsAggregationJob runDate=$run_date attempts=$attempt, ${elapsed}s"
      return
    fi
    if (( attempt >= max_attempts )); then
      fail "aggregation job failed: exit=$status runDate=$run_date attempts=$attempt elapsed=${elapsed}s (rerun with AGGREGATE_RUN_DATE=$run_date to resume)"
    fi
    echo "aggregate: attempt $attempt failed (exit=$status). waiting ${retry_delay}s, then for the database before resuming runDate=$run_date" >&2
    "$sleeper" "$retry_delay"
    wait_for_database || fail "database did not accept connections within ${db_wait}s; runDate=$run_date stays resumable (rerun with AGGREGATE_RUN_DATE=$run_date)"
    attempt=$((attempt + 1))
  done
}

# 11/10처럼 DB가 메모리 부족으로 재시작되면 다시 연결을 받을 때까지 기다린다. 연결을 받기 시작하면 이어서 돌린다.
# 아직 시작 중이어도 다음 시도가 빨리 실패하고 다시 여기로 온다.
wait_for_database() {
  local waited=0
  until probe_database; do
    if (( waited >= db_wait )); then
      return 1
    fi
    echo "aggregate: database not reachable yet (${waited}s)" >&2
    "$sleeper" "$db_poll"
    waited=$((waited + db_poll))
  done
  echo "aggregate: database reachable after ${waited}s"
}

probe_database() {
  if [[ -n "${AGGREGATE_DB_PROBE:-}" ]]; then
    $AGGREGATE_DB_PROBE
    return
  fi
  local url host port
  # DB_URL=jdbc:postgresql://host:5432/db 에서 호스트와 포트를 꺼낸다.
  url=$(grep -E '^DB_URL=' "/opt/dfgg/$slot/.env" 2> /dev/null | tail -1 | cut -d= -f2- | tr -d '"' || true)
  host=$(sed -E 's#^jdbc:postgresql://([^:/]+).*#\1#' <<< "$url")
  port=$(sed -nE 's#^jdbc:postgresql://[^:/]+:([0-9]+).*#\1#p' <<< "$url")
  if [[ -z "$url" || "$host" == "$url" ]]; then
    echo "aggregate: cannot read DB_URL from /opt/dfgg/$slot/.env; resuming without a database check" >&2
    return 0
  fi
  timeout 5 bash -c "exec 3<>/dev/tcp/$host/${port:-5432}" 2> /dev/null
}

if [[ "$mode" == batch ]]; then
  run_batch
else
  run_http
fi
