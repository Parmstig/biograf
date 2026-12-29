#!/usr/bin/env bash
# Installerar dist/ZidooTV.apk på Zidoon över nätverket med adb (från containern).
# Kräver att nätverks-ADB/USB-felsökning är påslaget på spelaren.
# Första gången visar tv:n en fråga om att tillåta datorn: välj "Tillåt alltid".
set -euo pipefail
cd "$(dirname "$0")"
PLAYER="${1:-192.168.1.24}"
mkdir -p .adb
docker run --rm --network host --user "$(id -u):$(id -g)" -e HOME=/tmp \
  -v "$PWD":/src -v "$PWD/.adb":/tmp/.android zidoo-tv-builder bash -c "
    adb connect $PLAYER:5555 &&
    adb -s $PLAYER:5555 wait-for-device &&
    adb -s $PLAYER:5555 install -r /src/dist/ZidooTV.apk &&
    adb -s $PLAYER:5555 shell monkey -p se.tony.zidootv -c android.intent.category.LAUNCHER 1 > /dev/null &&
    echo 'Installerad och startad.'"
