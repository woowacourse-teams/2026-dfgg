#!/usr/bin/env bash
# confirm-build-cache.sh를 가짜 앱 서버(python http.server) 두 대로 시험한다. bash 4+, curl, python3가 필요하다.
#
#   사용법 (저장소 루트에서): backend/ops/pipeline/test/confirm-build-cache-test.sh

set -Eeuo pipefail

here=$(cd "$(dirname "$0")" && pwd)
pipeline=$(dirname "$here")
work=$(mktemp -d)
pids=()
cleanup() { for pid in "${pids[@]}"; do kill "$pid" 2> /dev/null || true; done; rm -rf "$work"; }
trap cleanup EXIT

passed=0 failed=0
check() {
  # eq: 셋째 = 넷째, has: 넷째(출력)에 셋째(찾을 말)가 있다
  local name=$1 kind=$2 expected=$3 actual=$4
  if { [[ "$kind" == eq ]] && [[ "$actual" == "$expected" ]]; } || { [[ "$kind" == has ]] && [[ "$actual" == *"$expected"* ]]; }; then
    echo "ok   $name"; passed=$((passed + 1))
  else
    echo "FAIL $name"; echo "     expected($kind): $expected"; echo "     actual: $actual"; failed=$((failed + 1))
  fi
}

# 가짜 앱: GET은 state 파일의 servingVersion을, POST refresh는 refresh 파일의 값으로 바꾸고 호출을 기록한다.
cat > "$work/app.py" <<'PY'
import http.server, json, os, sys
state_dir = sys.argv[1]; port = int(sys.argv[2])
def path(name): return os.path.join(state_dir, f"{port}.{name}")
def read(name, default):
    try: return open(path(name)).read().strip()
    except FileNotFoundError: return default
class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args): pass
    def reply(self, code, body):
        data = json.dumps(body).encode(); self.send_response(code)
        self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(data)))
        self.end_headers(); self.wfile.write(data)
    def do_GET(self):
        if read("mode", "on") == "off": return self.reply(404, {})
        self.reply(200, {"servingVersion": int(read("serving", "0")), "knownVersion": 0, "generation": 1, "refreshing": False})
    def do_POST(self):
        open(path("refreshed"), "a").write("x")
        on_refresh = read("on_refresh", "")
        if on_refresh: open(path("serving"), "w").write(on_refresh)
        self.reply(200, {})
http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()
PY

free_port() { python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])'; }
port_a=$(free_port); port_b=$(free_port)
for port in "$port_a" "$port_b"; do
  python3 "$work/app.py" "$work" "$port" & pids+=($!)
done
for port in "$port_a" "$port_b"; do
  for _ in $(seq 1 50); do curl -s "http://127.0.0.1:$port/admin/build-cache" > /dev/null && break; sleep 0.1; done
done
printf 'upstream dfgg_backend {\n    server 127.0.0.1:%s;\n    server 127.0.0.1:%s max_fails=1;\n    keepalive 16;\n}\n' \
  "$port_a" "$port_b" > "$work/upstream.conf"

reset() { rm -f "$work"/*.serving "$work"/*.refreshed "$work"/*.on_refresh "$work"/*.mode; }
set_state() { echo "$3" > "$work/$1.$2"; }
confirm() {
  set +e
  out=$(UPSTREAM_CONF="$work/upstream.conf" CACHE_CONFIRM_TIMEOUT=3 CACHE_REFRESH_AFTER=1 CACHE_POLL_INTERVAL=0.2 \
    "$pipeline/confirm-build-cache.sh" "$@" 2>&1)
  code=$?
  set -e
}

# 1. 두 서버 모두 이미 새 버전이면 갱신을 요청하지 않는다
reset; set_state "$port_a" serving 5; set_state "$port_b" serving 6
confirm --expected 5
check "모두 따라왔으면 0으로 끝난다" eq "$code" 0
check "upstream의 두 서버를 모두 확인한다" has "127.0.0.1:$port_b serving 6" "$out"
check "따라온 서버에는 갱신을 요청하지 않는다" eq "$(ls "$work" | grep -c refreshed || true)" 0

# 2. 알림을 놓친 서버는 갱신 요청 뒤 따라온다
reset; set_state "$port_a" serving 5; set_state "$port_b" serving 4; set_state "$port_b" on_refresh 5
confirm --expected 5
check "갱신 요청으로 따라오면 0으로 끝난다" eq "$code" 0
check "뒤처진 서버에 갱신을 요청한다" has "127.0.0.1:$port_b serving 4, requesting refresh" "$out"
check "갱신 요청은 한 번이다" eq "$(cat "$work/$port_b.refreshed")" x

# 3. 끝내 따라오지 않으면 4로 끝난다
reset; set_state "$port_a" serving 5; set_state "$port_b" serving 4
confirm --expected 5
check "끝내 뒤처지면 4로 끝난다" eq "$code" 4
check "뒤처진 서버를 알린다" has "still serving 4" "$out"

# 4. 캐시를 끈 서버(404)는 확인하지 않는다
reset; set_state "$port_a" mode off; set_state "$port_b" serving 5
confirm --expected 5
check "캐시를 끈 서버는 건너뛴다" has "127.0.0.1:$port_a cache off" "$out"
check "캐시를 끈 서버가 있어도 0으로 끝난다" eq "$code" 0

# 5. upstream 파일이 없으면 확인하지 않는다
set +e
out=$(UPSTREAM_CONF="$work/none.conf" "$pipeline/confirm-build-cache.sh" --expected 5 2>&1); code=$?
set -e
check "upstream이 없으면 건너뛰고 0으로 끝난다" eq "$code" 0
check "건너뛴 이유를 남긴다" has "skip (no upstream file" "$out"

echo "passed=$passed failed=$failed"
(( failed == 0 ))
