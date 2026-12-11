#!/bin/bash
# Install on CT07 (never on an emulator): WRITE_SECURE_SETTINGS for the mouse-mode opt-out,
# camera for the Xray QR scanner, then restart through force-stop + am start.
# Usage: ct07/install.sh [apk]   (default: ct07/out/Metrolist-CT07.apk)
set -euo pipefail
D="$(cd "$(dirname "$0")" && pwd)"
APK="${1:-$D/out/Metrolist-CT07.apk}"
PKG=com.metrolist.music.ct07
S="${ANDROID_SERIAL:-$(adb devices | awk 'NR>1 && $2=="device" && $1 !~ /^emulator-/ {print $1; exit}')}"
[ -z "$S" ] && { echo "CT07 is not connected"; exit 1; }
A="adb -s $S"
# Installed on an SD card adopted as internal storage: adb install -r puts an update back on /data (and the app then
# starts with empty data there), so install onto that volume with pm --force-uuid, staging the APK on the card.
vol=$($A shell dumpsys package $PKG | sed -n 's/^ *volumeUuid=\([0-9a-f-]*\).*/\1/p' | head -1 | tr -d '\r')
# old adb returns 0 on Failure: check the output
if [ -n "$vol" ]; then
    tmp=/mnt/expand/$vol/local/tmp/$PKG.apk
    $A push "$APK" "$tmp" >/dev/null
    out=$($A shell pm install -r --force-uuid "$vol" "$tmp" 2>&1 || true)
    $A shell rm -f "$tmp"
else
    out=$($A install -r "$APK" 2>&1 || true)
fi
echo "$out" | grep -E "Success|Failure" || true
if ! echo "$out" | grep -q "^Success"; then
    echo "install failed"
    # an update needs room for two copies of the 47 MB APK: on a full /data reinstall keeping data
    echo "$out" | grep -q INSUFFICIENT_STORAGE && echo "not enough space on /data: adb shell pm uninstall -k $PKG, then run again"
    exit 1
fi
$A shell pm grant $PKG android.permission.WRITE_SECURE_SETTINGS || true
$A shell pm grant $PKG android.permission.CAMERA || true
cur=$($A shell settings get global mouse_support_list | tr -d '\r')
if [[ ",$cur," == *",$PKG,"* ]]; then
    new=$(echo "$cur" | tr ',' '\n' | grep -vxF "$PKG" | grep -v '^$' | tr '\n' ',')
    $A shell settings put global mouse_support_list "'$new'"
    echo "• removed from mouse_support_list"
fi
$A shell am force-stop $PKG
$A shell am start -n $PKG/com.metrolist.android.MainActivity
