#!/bin/bash
# CT07 fork: builds the embedded Xray core and the QR decoder for armeabi-v7a (API 23+)
# into androidApp/src/ct07/jniLibs/armeabi-v7a/. Sources come from KeyGram (apps/telegram/core, qr/);
# only the JNI export names differ (com.metrolist.android.xray.*).
# Update Xray: XRAY=v26.12.1 ./build.sh   (XTLS/Xray-core tag; default is the one in go.mod)
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:=$HOME/Library/Android/sdk}"
NDK="$ANDROID_HOME/ndk/$(ls "$ANDROID_HOME/ndk" | sort -V | tail -1)"
BIN="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin"
CC="$BIN/armv7a-linux-androideabi23-clang"
OUT_DIR=../androidApp/src/ct07/jniLibs/armeabi-v7a
mkdir -p "$OUT_DIR"

if [ -n "${XRAY:-}" ]; then
    # the module path has no /v26, so pin the tag's commit (go makes a pseudo-version)
    SHA=$(gh api "repos/XTLS/Xray-core/git/ref/tags/$XRAY" --jq .object.sha)
    go get "github.com/xtls/xray-core@$SHA"
    go mod tidy
    echo "$XRAY" > xray-tag.txt
fi

echo "• go build ($(go version | cut -d' ' -f3), Xray $(cat xray-tag.txt))"
GOOS=android GOARCH=arm GOARM=7 CGO_ENABLED=1 CC="$CC" \
    go build -buildmode=c-shared -trimpath -ldflags "-s -w -buildid= -checklinkname=0" -o "$OUT_DIR/libxray.so" .
rm -f "$OUT_DIR/libxray.h"

echo "• quirc"
# 16-bit regions: with 254 quirc runs out of regions on noisy camera frames and dense codes and finds no QR at all
# (token QR parts in Metrolist CT07). Costs 2 bytes per pixel, 600 KB for a 640x480 frame.
"$CC" -shared -fPIC -O2 -Wall -Wno-unused-function \
    -DQUIRC_MAX_REGIONS=65534 -Wl,-s -Wl,--gc-sections -ffunction-sections -fdata-sections \
    -o "$OUT_DIR/libqr.so" qr/qrjni.c qr/quirc/quirc.c qr/quirc/decode.c qr/quirc/identify.c qr/quirc/version_db.c -lm

ls -l "$OUT_DIR"
