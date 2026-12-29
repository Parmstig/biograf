#!/usr/bin/env bash
# Installs dist/ZidooTV.apk on the Zidoo over the network with adb (from the container).
# Requires network ADB/USB debugging to be enabled on the player.
# The first time, the TV asks whether to allow the computer: choose "Always allow".
# Usage: ./install.sh <IP address of the player>
set -euo pipefail
cd "$(dirname "$0")"
PLAYER="${1:?Usage: ./install.sh <IP address of the player>}"
mkdir -p .adb
docker run --rm --network host --user "$(id -u):$(id -g)" -e HOME=/tmp \
  -v "$PWD":/src -v "$PWD/.adb":/tmp/.android zidoo-tv-builder bash -c "
    adb connect $PLAYER:5555 &&
    adb -s $PLAYER:5555 wait-for-device &&
    adb -s $PLAYER:5555 install -r /src/dist/ZidooTV.apk &&
    adb -s $PLAYER:5555 shell monkey -p se.tony.zidootv -c android.intent.category.LAUNCHER 1 > /dev/null &&
    echo 'Installed and started.'"
