#!/usr/bin/env bash
# Builds dist/ZidooTV.apk in Docker. The first time takes a few minutes (the Android tools are downloaded).
set -euo pipefail
cd "$(dirname "$0")"
docker build -q -t zidoo-tv-builder docker/ > /dev/null
docker run --rm --user "$(id -u):$(id -g)" -e HOME=/tmp \
  -e VERSION_CODE="$(( $(date +%s) / 60 ))" -e VERSION_NAME="0.2.$(date +%m%d.%H%M)" \
  -v "$PWD":/src zidoo-tv-builder bash /src/docker/build.sh
