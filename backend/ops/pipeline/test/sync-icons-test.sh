#!/usr/bin/env bash
# sync-icons.sh를 가짜 앱, 가짜 Data Dragon, 가짜 S3(python http.server 하나)로 시험한다. curl·jq·python3가 필요하다.
#
#   사용법 (Docker):
#   docker run --rm -v "$PWD/backend/ops/pipeline:/w:ro" amazonlinux:2023 \
#     bash -c 'dnf -q -y install jq > /dev/null 2>&1; /w/test/sync-icons-test.sh'

set -Eeuo pipefail

here=$(cd "$(dirname "$0")" && pwd)
pipeline=$(dirname "$here")
work=$(mktemp -d)
port=8082
server_pid=""
trap 'kill "$server_pid" 2> /dev/null || true; rm -rf "$work"' EXIT

# $work/latest: Data Dragon 최신 버전, $work/icons/<패치>: 그 패치 아이콘이 S3에 있음,
# $work/fail: 이 경로의 동기화가 500을 낸다, $work/notready: 앱이 준비되지 않음, $work/no-upload: 동기화해도 아이콘을 만들지 않음
cat > "$work/app.py" <<'EOF'
import json, os, sys
from http.server import BaseHTTPRequestHandler, HTTPServer
work = sys.argv[1]

class App(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, code, body=b""):
        self.send_response(code)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        if self.path == "/actuator/health/readiness":
            status = "DOWN" if os.path.exists(f"{work}/notready") else "UP"
            self.reply(200, json.dumps({"status": status}).encode())
        elif self.path == "/api/versions.json":
            latest = open(f"{work}/latest").read().strip()
            self.reply(200, json.dumps([latest, "16.1.1"]).encode())
        elif self.path.startswith("/images/"):
            patch = self.path.split("/")[2]
            marker = self.path.endswith("/summoner-spells/SummonerFlash.png")
            self.reply(200 if marker and os.path.exists(f"{work}/icons/{patch}") else 403)
        else:
            self.reply(404)

    def do_POST(self):
        open(f"{work}/posted", "a").write(self.path + "\n")
        failing = open(f"{work}/fail").read().strip() if os.path.exists(f"{work}/fail") else ""
        if self.path == failing:
            self.reply(500, b'{"detail":"boom"}')
            return
        if self.path == "/admin/summoner-spells" and not os.path.exists(f"{work}/no-upload"):
            latest = open(f"{work}/latest").read().strip()
            open(f"{work}/icons/" + ".".join(latest.split(".")[:2]), "w").close()
        self.reply(204)

HTTPServer(("127.0.0.1", 8082), App).serve_forever()
EOF
mkdir -p "$work/icons"
echo 16.24.1 > "$work/latest"
python3 "$work/app.py" "$work" &
server_pid=$!
for _ in $(seq 1 50); do curl -s "http://127.0.0.1:$port/" > /dev/null && break; sleep 0.1; done

printf 'upstream dfgg_backend {\n    server 127.0.0.1:%s;\n    keepalive 16;\n}\n' "$port" > "$work/upstream.conf"
export UPSTREAM_CONF="$work/upstream.conf"
export DDRAGON_URL="http://127.0.0.1:$port"
export ICON_BASE_URL="http://127.0.0.1:$port/images"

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
run() { GITHUB_OUTPUT="$work/output" "$pipeline/sync-icons.sh" "$@" 2>&1; }
posted() { [[ -f "$work/posted" ]] && tr '\n' ' ' < "$work/posted" || true; }
reset() { rm -f "$work/posted" "$work/output" "$work/fail" "$work/notready" "$work/no-upload"; }

# 1. 이미 있는 패치면 아무것도 부르지 않는다
touch "$work/icons/16.24"
out=$(run)
check "있는 패치: 이미 있다고 알린다" has "icons for 16.24 already exist" "$out"
check "있는 패치: 동기화를 부르지 않는다" test -z "$(posted)"
check "있는 패치: synced=no를 남긴다" has "synced=no" "$(cat "$work/output")"
check "있는 패치: 패치를 남긴다" has "patch=16.24" "$(cat "$work/output")"

# 2. 새 패치면 카탈로그 네 가지를 순서대로 동기화한다
reset
echo 16.25.1 > "$work/latest"
out=$(run)
check "새 패치: 감지했다고 알린다" has "new patch 16.25" "$out"
check "새 패치: 챔피언, 아이템, 룬, 스펠 순서로 부른다" test "$(posted)" = "/admin/champions /admin/items /admin/runes /admin/summoner-spells "
check "새 패치: 끝나면 아이콘이 생겼는지 확인하고 알린다" has "icons for 16.25 synced" "$out"
check "새 패치: synced=yes를 남긴다" has "synced=yes" "$(cat "$work/output")"

# 3. 한 번 동기화한 패치는 다음 실행에서 건너뛴다
reset
run > /dev/null
check "다시 실행: 동기화를 부르지 않는다" test -z "$(posted)"

# 4. 실패
reset
echo 16.26.1 > "$work/latest"
echo /admin/items > "$work/fail"
check "동기화가 실패하면 0이 아닌 코드로 끝난다" fails run
check "실패: 실패한 경로와 응답 코드를 알린다" has "POST /admin/items returned 500" "$(run || true)"
check "실패: 실패한 뒤 단계는 부르지 않는다" fails has "/admin/runes" "$(posted)"

reset
touch "$work/no-upload"
check "동기화가 끝났는데 아이콘이 없으면 실패한다" fails run
check "아이콘이 없을 때 이유를 알린다" has "icons for 16.26 are still missing" "$(run || true)"

reset
touch "$work/notready"
check "앱이 준비되지 않았으면 실패한다" fails run
check "준비 안 됨: 동기화를 부르지 않는다" test -z "$(posted)"

# 5. dry-run
reset
out=$(run --dry-run)
check "dry-run: 부를 경로를 보여 준다" has "would POST http://127.0.0.1:8082/admin/champions" "$out"
check "dry-run: 동기화를 부르지 않는다" test -z "$(posted)"

reset
printf 'upstream dfgg_backend {\n    server 127.0.0.1:9999;\n}\n' > "$work/upstream.conf"
check "알 수 없는 upstream 포트면 실패한다" fails run

echo "passed=$passed failed=$failed"
[[ "$failed" == 0 ]]
