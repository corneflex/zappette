#!/bin/bash
# Checks the phone and TV screens in a browser, with the real core and simulated services.
#   npm install && npx playwright install chromium && pip install -r tools/requirements.txt
#   bash tools/screens.sh [--servers]     (--servers: keep running, without the checks)
cd "$(dirname "$0")/.."
export CHECKS_DIR=${CHECKS_DIR:-/tmp/zappette-checks}
mkdir -p "$CHECKS_DIR"
jobs_=()
stop() { kill "${jobs_[@]}" 2>/dev/null; wait 2>/dev/null; }
trap stop EXIT

python3 tools/fake_web.py 8095 >"$CHECKS_DIR/fake_web.log" 2>&1 & jobs_+=($!)
python3 tools/fake_tuya.py 8097 "$CHECKS_DIR/fake_tuya.log" >"$CHECKS_DIR/fake_tuya.err" 2>&1 & jobs_+=($!)
for _ in $(seq 50); do grep -q prêt "$CHECKS_DIR/fake_tuya.log" 2>/dev/null && break; sleep .1; done
${GRADLE:-./gradlew} --parallel :core:dev :tv-logic:dev >"$CHECKS_DIR/servers.log" 2>&1 & jobs_+=($!)

echo "Starting servers (log: $CHECKS_DIR/servers.log)…"
for port in 8080 8090; do
  for i in $(seq 300); do curl -sf -o /dev/null "http://localhost:$port/" && break
    if [ "$i" = 300 ] || ! kill -0 "${jobs_[2]}" 2>/dev/null; then echo "Server $port does not start."; tail -30 "$CHECKS_DIR/servers.log"; exit 1; fi; sleep 1; done
done
state() { curl -sf -d '{}' "http://localhost:$1/call/state" | node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>process.stdout.write(JSON.stringify(JSON.parse(s).value)))'; }
state 8080 >"$CHECKS_DIR/phone_state.json" && state 8090 >"$CHECKS_DIR/tv_state.json" || { echo "Cannot read the state."; exit 1; }

if [ "$1" = --servers ]; then echo "Phone: http://localhost:8080   TV: http://localhost:8090   (Ctrl+C to stop)"; wait "${jobs_[2]}"; exit; fi

failed=0
check() { echo "== $1"; node "tools/$1.js" "${@:2}" || { failed=$((failed + 1)); echo "FAILED: $1"; }; }
check tempo
check size
check player_zoom
check sync
check claude "$PWD" "$CHECKS_DIR/phone_state.json" "$CHECKS_DIR/tv_state.json"
# Timed on the real clock: needs an idle machine.
[ -n "$SKIP_RHYTHM" ] || check rhythm
echo; [ $failed = 0 ] && echo "All checks pass." || echo "$failed check(s) failed."
exit $((failed > 0))
