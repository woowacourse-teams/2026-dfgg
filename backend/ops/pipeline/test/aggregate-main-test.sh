#!/usr/bin/env bash
# aggregate-main.sh를 가짜 앱(python http.server)으로 시험한다. curl·jq·python3가 필요하다.
#
#   사용법 (Docker):
#   docker run --rm -v "$PWD/backend/ops/pipeline:/w:ro" amazonlinux:2023 \
#     bash -c 'dnf -q -y install jq > /dev/null 2>&1; /w/test/aggregate-main-test.sh'

set -Eeuo pipefail

here=$(cd "$(dirname "$0")" && pwd)
pipeline=$(dirname "$here")
work=$(mktemp -d)
port=8082
server_pid=""
trap 'kill "$server_pid" 2> /dev/null || true; rm -rf "$work"' EXIT

# 응답은 $work/mode 파일로 고른다: ok | fail | notready
cat > "$work/app.py" <<'EOF'
import json, sys
from http.server import BaseHTTPRequestHandler, HTTPServer
work = sys.argv[1]

def mode():
    return open(f"{work}/mode").read().strip()

class App(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, code, body):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        status = "DOWN" if mode() == "notready" else "UP"
        self.reply(200, {"status": status})

    def do_POST(self):
        open(f"{work}/posted", "a").write(self.path + "\n")
        if mode() == "fail":
            self.reply(500, {"detail": "집계 단계 실패: champion-positions",
                             "failedStep": "champion-positions", "completedSteps": ["item-stats"]})
            return
        self.reply(200, {"steps": [{"name": "item-stats", "durationMillis": 1200, "result": {}},
                                   {"name": "champion-positions", "durationMillis": 30, "result": {}}],
                         "durationMillis": 1230})

HTTPServer(("127.0.0.1", 8082), App).serve_forever()
EOF
echo ok > "$work/mode"
python3 "$work/app.py" "$work" &
server_pid=$!
for _ in $(seq 1 50); do curl -s "http://127.0.0.1:$port/" > /dev/null && break; sleep 0.1; done

printf 'upstream dfgg_backend {\n    server 127.0.0.1:%s;\n    keepalive 16;\n}\n' "$port" > "$work/upstream.conf"
export UPSTREAM_CONF="$work/upstream.conf"

passed=0
failed=0
check() {
  local name=$1
  shift
  if "$@"; then
    passed=$((passed + 1)); echo "ok   $name"
    return
  fi
  failed=$((failed + 1)); echo "FAIL $name"
}
has() { grep -qF -- "$1" <<< "$2"; }
fails() { ! "$@" > /dev/null 2>&1; }
run() { "$pipeline/aggregate-main.sh" "$@" 2>&1; }
posts() { [[ -f "$work/posted" ]] && wc -l < "$work/posted" || echo 0; }

# 1. 성공
out=$(run)
check "활성 슬롯 포트로 전체 집계를 부른다" has "POST http://127.0.0.1:8082/admin/mining/all" "$out"
check "단계별 소요 시간을 남긴다" has "step item-stats: 1200ms" "$out"
check "끝나면 단계 수를 알린다" has "aggregate done: 2 steps" "$out"
check "엔드포인트는 /admin/mining/all이다" test "$(head -1 "$work/posted")" = "/admin/mining/all"

# 2. dry-run은 부르지 않는다
before=$(posts)
check "dry-run은 성공한다" has "would POST http://127.0.0.1:8082/admin/mining/all" "$(run --dry-run)"
check "dry-run은 집계를 부르지 않는다" test "$(posts)" = "$before"

# 3. 실패
echo fail > "$work/mode"
check "집계가 실패하면 0이 아닌 코드로 끝난다" fails "$pipeline/aggregate-main.sh"
out=$(run || true)
check "실패한 단계와 끝난 단계를 알린다" has "step=champion-positions completed=[item-stats]" "$out"

echo notready > "$work/mode"
before=$(posts)
check "활성 슬롯이 준비되지 않았으면 부르지 않고 실패한다" fails "$pipeline/aggregate-main.sh"
check "준비 안 됨일 때 집계 요청이 없다" test "$(posts)" = "$before"

echo ok > "$work/mode"
printf 'upstream dfgg_backend {\n    server 127.0.0.1:9999;\n}\n' > "$work/upstream.conf"
check "알 수 없는 upstream 포트면 실패한다" fails "$pipeline/aggregate-main.sh"

# 4. batch 방식: 가짜 podman이 받은 인자를 남기고, $work/podman-exit로 종료 코드를 고른다
printf 'upstream dfgg_backend {\n    server 127.0.0.1:8081;\n}\n' > "$work/upstream.conf"
cat > "$work/podman" <<EOF
#!/usr/bin/env bash
if [[ "\$1 \$2" == "container exists" ]]; then [[ -f "$work/container-exists" ]]; exit; fi
printf '%s\n' "\$@" > "$work/podman-args"
echo run >> "$work/podman-runs"
code=0
if [[ -s "$work/podman-exits" ]]; then
  code=\$(head -1 "$work/podman-exits"); tail -n +2 "$work/podman-exits" > "$work/podman-exits.next"; mv "$work/podman-exits.next" "$work/podman-exits"
elif [[ -f "$work/podman-exit" ]]; then
  code=\$(cat "$work/podman-exit")
fi
exit "\$code"
EOF
chmod +x "$work/podman"
# 가짜 sleep은 기다린 초를 남기기만 한다. 가짜 DB 확인은 db-down 파일이 있는 동안 실패하고, 확인할 때마다 하나씩 줄인다.
cat > "$work/sleep" <<EOF
#!/usr/bin/env bash
echo "\$1" >> "$work/slept"
EOF
cat > "$work/probe" <<EOF
#!/usr/bin/env bash
echo probe >> "$work/probes"
if [[ -s "$work/db-down" ]]; then tail -n +2 "$work/db-down" > "$work/db-down.next"; mv "$work/db-down.next" "$work/db-down"; exit 1; fi
exit 0
EOF
chmod +x "$work/sleep" "$work/probe"
export PODMAN="$work/podman" AGGREGATE_SLEEP="$work/sleep" AGGREGATE_DB_PROBE="$work/probe"
batch() { AGGREGATE_MODE=batch AGGREGATE_RUN_DATE=2026-11-28 "$pipeline/aggregate-main.sh" "$@" 2>&1; }
runs() { [[ -f "$work/podman-runs" ]] && wc -l < "$work/podman-runs" | tr -d ' ' || echo 0; }
reset_batch() { rm -f "$work/podman-runs" "$work/podman-exits" "$work/podman-exit" "$work/slept" "$work/probes" "$work/db-down"; }
args() { cat "$work/podman-args"; }

out=$(batch)
check "batch: 성공하면 끝났다고 알린다" has "aggregate done: statsAggregationJob runDate=2026-11-28" "$out"
check "batch: 활성 슬롯(8081=blue)의 이미지를 쓴다" has "localhost/dfgg:blue" "$(args)"
check "batch: 활성 슬롯의 환경 파일을 쓴다" has "/etc/dfgg/blue.env" "$(args)"
check "batch: 날짜를 Job 파라미터로 넘긴다" has "runDate=2026-11-28" "$(args)"
check "batch: 웹을 끈다" has "--spring.main.web-application-type=none" "$(args)"
check "batch: 수집 스케줄러를 끈다" has "--collection.scheduler.enabled=false" "$(args)"
check "batch: 끝나면 종료 코드로 결과를 돌려준다" has "--dfgg.batch.exit-after-run=true" "$(args)"
check "batch: 컨테이너 이름이 하나다" has "dfgg-aggregation" "$(args)"

reset_batch
echo 5 > "$work/podman-exit"
check "batch: 다시 돌려도 계속 실패하면 0이 아닌 코드로 끝난다" fails env AGGREGATE_RETRIES=0 AGGREGATE_MODE=batch AGGREGATE_RUN_DATE=2026-11-28 "$pipeline/aggregate-main.sh"
check "batch: 실패하면 같은 날짜로 다시 돌리라고 알린다" has "AGGREGATE_RUN_DATE=2026-11-28" "$(AGGREGATE_RETRIES=0 batch || true)"

# 5. 자동 재시작: 실패하면 기다렸다가 DB가 연결을 받으면 같은 날짜로 이어 간다
reset_batch
printf '5\n0\n' > "$work/podman-exits"
out=$(batch)
check "재시작: 한 번 실패해도 다시 돌려 성공한다" has "aggregate done: statsAggregationJob runDate=2026-11-28 attempts=2" "$out"
check "재시작: 컨테이너를 두 번 띄운다" test "$(runs)" = 2
check "재시작: 다시 돌릴 때도 같은 날짜로 이어 간다" has "runDate=2026-11-28" "$(args)"
check "재시작: 실패 직후 정한 시간만큼 기다린다" test "$(head -1 "$work/slept")" = 120
check "재시작: 다시 돌리기 전에 DB를 확인한다" test -f "$work/probes"

reset_batch
printf '5\n0\n' > "$work/podman-exits"
printf 'down\ndown\n' > "$work/db-down"
out=$(batch)
check "재시작: DB가 연결을 받을 때까지 기다린 뒤 이어 간다" has "database reachable after 30s" "$out"
check "재시작: DB를 세 번 확인했다(실패 두 번, 성공 한 번)" test "$(wc -l < "$work/probes" | tr -d ' ')" = 3
check "재시작: DB를 기다린 뒤 성공한다" has "attempts=2" "$out"

reset_batch
printf '5\n5\n5\n5\n' > "$work/podman-exits"
check "재시작: 정한 횟수를 넘겨 실패하면 0이 아닌 코드로 끝난다" fails batch
check "재시작: 처음 한 번 + 다시 세 번, 모두 네 번 띄운다" test "$(runs)" = 4

reset_batch
printf '5\n' > "$work/podman-exits"
for _ in $(seq 1 200); do echo down; done > "$work/db-down"
out=$(AGGREGATE_DB_WAIT=60 batch || true)
check "재시작: DB가 끝내 돌아오지 않으면 다시 돌리지 않고 실패한다" has "database did not accept connections within 60s" "$out"
check "재시작: DB가 안 돌아오면 컨테이너를 다시 띄우지 않는다" test "$(runs)" = 1

reset_batch
check "재시작 설정이 숫자가 아니면 실패한다" fails env AGGREGATE_RETRIES=many AGGREGATE_MODE=batch AGGREGATE_RUN_DATE=2026-11-28 "$pipeline/aggregate-main.sh"

rm -f "$work/podman-args"
touch "$work/container-exists"
check "batch: 집계 컨테이너가 이미 있으면 실행하지 않고 실패한다" fails batch
check "batch: 이미 있을 때 컨테이너를 띄우지 않는다" test ! -f "$work/podman-args"
rm -f "$work/container-exists"

check "batch: dry-run은 명령만 보여 준다" has "would run:" "$(batch --dry-run)"
check "batch: dry-run은 컨테이너를 띄우지 않는다" test ! -f "$work/podman-args"
check "알 수 없는 방식이면 실패한다" fails env AGGREGATE_MODE=queue "$pipeline/aggregate-main.sh"
check "날짜 형식이 틀리면 실패한다" fails env AGGREGATE_MODE=batch AGGREGATE_RUN_DATE=20261128 "$pipeline/aggregate-main.sh"

echo "passed=$passed failed=$failed"
[[ "$failed" == 0 ]]
