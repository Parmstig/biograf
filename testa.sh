#!/usr/bin/env bash
# Kör testerna för sett-status och återupptagning i byggcontainern. Rör inte spelaren.
set -euo pipefail
cd "$(dirname "$0")"
docker build -q -t zidoo-tv-builder docker/ > /dev/null
docker run --rm --user "$(id -u):$(id -g)" -e HOME=/tmp -v "$PWD":/src:ro zidoo-tv-builder bash -c '
  set -e
  cd /tmp
  wget -q https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar -O json.jar
  kotlinc /src/android/src/se/tony/zidootv/State.kt /src/android/src/se/tony/zidootv/Json.kt /src/android/src/se/tony/zidootv/Fresh.kt /src/test/StateTest.kt -cp json.jar -nowarn -d t.jar
  java -cp t.jar:json.jar:/opt/kotlinc/lib/kotlin-stdlib.jar StateTestKt'
