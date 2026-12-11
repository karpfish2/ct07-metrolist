#!/bin/bash
# Test helper: sends keys to CT07 one by one, but only while Metrolist CT07 is the focused window.
# Usage: ct07/keys.sh [-d seconds] KEY... (DPAD_DOWN, DPAD_CENTER, 5, MENU…; a number like 2.5 = pause)
# Optional: SHOT=path.png saves a screenshot at the end.
set -euo pipefail
S="${ANDROID_SERIAL:-$(adb devices | awk 'NR>1 && $2=="device" && $1 !~ /^emulator-/ {print $1; exit}')}"
DELAY=1.2
if [ "${1:-}" = "-d" ]; then DELAY="$2"; shift 2; fi
for k in "$@"; do
    if [[ "$k" =~ ^[0-9]+\.[0-9]+$ ]]; then sleep "$k"; continue; fi
    focus=$(adb -s "$S" shell dumpsys window windows | grep -m1 mCurrentFocus | tr -d '\r')
    if [[ "$focus" != *com.metrolist.music.ct07* ]]; then
        echo "stopped before $k: focus is ${focus##* }"
        exit 1
    fi
    case "$k" in
        [0-9]) code="KEYCODE_$k" ;;
        KEYCODE_*) code="$k" ;;
        *) code="KEYCODE_$k" ;;
    esac
    adb -s "$S" shell input keyevent "$code"
    sleep "$DELAY"
done
if [ -n "${SHOT:-}" ]; then adb -s "$S" exec-out screencap -p > "$SHOT"; fi
