#!/usr/bin/env bash
# Run only inside ar-emulator-action's disposable CI emulator, after its install/grant step.
set -euo pipefail
: "${AR_OUT:?}" "${APP_PACKAGE:?}" "${LAUNCH_ACTIVITY:?}" "${HOLD_SECONDS:?}"
mkdir -p "$AR_OUT"

finish() {
  printf '%s\n' "$1" > "$AR_OUT/verdict.txt"
  printf '%s\n' "$2" > "$AR_OUT/reason.txt"
}

# Installation, camera and emulator failures are classified by the action before this command.
# From here on, failure to launch or place is an app failure.
finish fail 'The bench did not complete.'
timeout 10 adb logcat -c || true
# Optional: BENCH_MODEL names another GLB under bench/ (the app validates the path).
model_args=()
if [[ -n "${BENCH_MODEL:-}" ]]; then model_args=(--es model "$BENCH_MODEL"); fi
if [[ "${BENCH_CHARACTER:-0}" == 1 ]]; then model_args+=(--ez live_character true); fi
if ! timeout 20 adb shell am start -W -n "$LAUNCH_ACTIVITY" "${model_args[@]}" > "$AR_OUT/launch.txt" 2>&1; then
  finish fail 'The debug AR activity could not launch.'
  exit 1
fi
# Character run: capture each observed stage, and require the complete ordered sequence.
if [[ "${BENCH_CHARACTER:-0}" == 1 ]]; then
  deadline=$((SECONDS + HOLD_SECONDS))
  for stage in placed walk-1 walk-2 action complete; do
    while (( SECONDS < deadline )); do
      timeout 10 adb logcat -d -s MeshyLiveBench:I > "$AR_OUT/live-logcat.txt" || true
      if grep -q "event=$stage replay=true" "$AR_OUT/live-logcat.txt"; then break; fi
      sleep 1
    done
    if ! grep -q "event=$stage replay=true" "$AR_OUT/live-logcat.txt"; then
      finish fail "Character bench did not reach $stage with a replayed room."
      exit 1
    fi
    timeout 30 adb exec-out screencap -p > "$AR_OUT/$stage.png" || true
    if [[ ! -s "$AR_OUT/$stage.png" ]]; then finish fail "Missing $stage frame."; exit 1; fi
  done
  timeout 30 adb logcat -d -v threadtime > "$AR_OUT/logcat.txt" || true
  adb shell pidof "$APP_PACKAGE" > /dev/null
  finish pass 'Character placed, walked to two targets, played an action and returned to Idle. Inspect captured frames.'
  exit 0
fi
# At ~1 fps, keep the full hold even if an anchor appears early, so the final frame can render.
# The replayed camera moves through the room: two earlier frames show the same anchored model
# from other viewpoints. A slow capture must not fail the bench.
third=$((HOLD_SECONDS / 3))
sleep "$third"
timeout 30 adb exec-out screencap -p > "$AR_OUT/view-1.png" || true
sleep "$third"
timeout 30 adb exec-out screencap -p > "$AR_OUT/view-2.png" || true
sleep "$((HOLD_SECONDS - 2 * third))"
# A slow emulator can hit these timeouts: keep going and judge what was captured.
timeout 60 adb logcat -d -v threadtime > "$AR_OUT/logcat.txt" || true
timeout 30 adb exec-out screencap -p > "$AR_OUT/last-frame.png" || true
if ! adb shell pidof "$APP_PACKAGE" > /dev/null; then
  finish fail 'The app process exited during the AR bench.'
  exit 1
fi
if [[ ! -s "$AR_OUT/last-frame.png" ]]; then
  finish fail 'The final screenshot is empty.'
  exit 1
fi
# Require the latest heartbeat to prove tracking and placement still hold at capture time.
heartbeat=$(awk '/MeshyArBench:/{line=$0} END{print line}' "$AR_OUT/logcat.txt")
if [[ "$heartbeat" == *'session=tracking'* && "$heartbeat" == *'placed=yes'* ]]; then
  finish pass 'An AR session tracked and the bundled model was placed. Inspect last-frame.png.'
else
  finish fail 'No final heartbeat confirmed a tracking session with a placed model.'
  exit 1
fi
