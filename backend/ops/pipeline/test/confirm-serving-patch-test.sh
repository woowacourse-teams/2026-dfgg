#!/usr/bin/env bash
# confirm-serving-patch.sh를 가짜 앱 서버(python http.server) 두 대로 시험한다. bash 4+, curl, python3가 필요하다.
#
#   사용법 (저장소 루트에서): backend/ops/pipeline/test/confirm-serving-patch-test.sh

set -Eeuo pipefail

here=$(cd "$(dirname "$0")" && pwd)
pipeline=$(dirname "$here")
work=$(mktemp -d)
pids=()
cleanup() { for pid in "${pids[@]}"; do kill "$pid" 2> /dev/null || true; done; }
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

# 가짜 앱: GET은 serving 파일의 최근 패치를 준다(missing이면 404). POST refresh는 on_refresh 값으로 바꾸고 호출을 기록한다.
cat > "$work/app.py" <<'PY'
import http.server, json, os, sys
state_dir = sys.argv[1]; port = int(sys.argv[2])
def path(name): return os.path.join(state_dir, f"{port}.{name}")
def read(name):
    try: return open(path(name)).read().strip()
    except FileNotFoundError: return ""
def write(name, value):
    with open(path(name), "w") as file: file.write(value)
class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args): pass
    def reply(self, code, body):
        data = json.dumps(body).encode(); self.send_response(code)
        self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(data)))
        self.end_headers(); self.wfile.write(data)
    def do_GET(self):
        if read("serving") == "missing": return self.reply(404, {})
        self.reply(200, {"recentPatches": read("serving")})
    def do_POST(self):
        write("refreshed", read("refreshed") + "x")
        if read("on_refresh"): write("serving", read("on_refresh"))
        self.reply(200, {})
http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()
PY

free_port() { python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])'; }
port_a=$(free_port); port_b=$(free_port)
for port in "$port_a" "$port_b"; do
  python3 "$work/app.py" "$work" "$port" & pids+=($!)
done
for port in "$port_a" "$port_b"; do
  for _ in $(seq 1 50); do curl -s "http://127.0.0.1:$port/admin/serving-patch" > /dev/null && break; sleep 0.1; done
done
printf 'upstream dfgg_backend {\n    server 127.0.0.1:%s;\n    server 127.0.0.1:%s max_fails=1;\n    keepalive 16;\n}\n' \
  "$port_a" "$port_b" > "$work/upstream.conf"

# 서버의 상태를 새로 쓴다: <포트> <지금 패치> [갱신 요청 뒤 패치]
state() { echo "$2" > "$work/$1.serving"; echo "${3:-}" > "$work/$1.on_refresh"; : > "$work/$1.refreshed"; }
refreshed() { cat "$work/$1.refreshed"; }
confirm() {
  set +e
  out=$(UPSTREAM_CONF="$work/upstream.conf" PATCH_CONFIRM_TIMEOUT=3 PATCH_REFRESH_AFTER=1 PATCH_POLL_INTERVAL=0.2 \
    "$pipeline/confirm-serving-patch.sh" --expected 16.24,16.23 2>&1)
  code=$?
  set -e
}

state "$port_a" 16.24,16.23; state "$port_b" 16.24,16.23
confirm
check "모두 따라왔으면 0으로 끝난다" eq 0 "$code"
check "upstream의 두 서버를 모두 확인한다" has "127.0.0.1:$port_b serving 16.24,16.23" "$out"
check "따라온 서버에는 갱신을 요청하지 않는다" eq "" "$(refreshed "$port_a")$(refreshed "$port_b")"

state "$port_a" 16.24,16.23; state "$port_b" 16.23,16.22 16.24,16.23
confirm
check "갱신 요청으로 따라오면 0으로 끝난다" eq 0 "$code"
check "뒤처진 서버에 갱신을 요청한다" has "127.0.0.1:$port_b serving 16.23,16.22, requesting refresh" "$out"

state "$port_a" 16.24,16.23; state "$port_b" 16.23,16.22
confirm
check "끝내 뒤처지면 4로 끝난다" eq 4 "$code"
check "뒤처진 서버를 알린다" has "still serving 16.23,16.22" "$out"

state "$port_a" missing; state "$port_b" 16.24,16.23
confirm
check "확인 API가 없는 옛 앱은 뒤처진 것으로 본다" eq 4 "$code"

set +e
out=$(UPSTREAM_CONF="$work/none.conf" "$pipeline/confirm-serving-patch.sh" --expected 16.24 2>&1); code=$?
set -e
check "upstream이 없으면 건너뛰고 0으로 끝난다" eq 0 "$code"

echo "passed=$passed failed=$failed"
(( failed == 0 ))
