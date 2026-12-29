#!/usr/bin/env bash
# Runs inside the container. Builds the APK without Gradle: aapt2 -> kotlinc -> r8 -> zipalign -> apksigner.
set -euo pipefail

VERSION_CODE="${VERSION_CODE:-1}"
VERSION_NAME="${VERSION_NAME:-0.2}"
JAR="$ANDROID_HOME/platforms/android-34/android.jar"
R8="$ANDROID_HOME/build-tools/34.0.0/lib/d8.jar"
STDLIB=/opt/kotlinc/lib/kotlin-stdlib.jar
OUT=/src/build
KS=/src/keystore/zidoo-tv.jks

rm -rf "$OUT"
mkdir -p "$OUT/dex" /src/dist

echo "1/5 Resources"
aapt2 compile --dir /src/android/res -o "$OUT/res.zip"
aapt2 link -I "$JAR" \
  --manifest /src/android/AndroidManifest.xml \
  --min-sdk-version 28 --target-sdk-version 28 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  -o "$OUT/app.unaligned.apk" "$OUT/res.zip"

echo "2/5 Kotlin"
kotlinc $(find /src/android/src -name '*.kt') -cp "$JAR" -no-jdk -no-reflect -nowarn -jvm-target 1.8 \
  -Xno-param-assertions -Xno-call-assertions -Xno-receiver-assertions -d "$OUT/classes.jar"

echo "3/5 R8"
cat > "$OUT/rules.pro" <<'R'
-dontobfuscate
-keep class se.tony.zidootv.MainActivity { *; }
-dontwarn **
R
java -cp "$R8" com.android.tools.r8.R8 --release --lib "$JAR" --min-api 28 \
  --pg-conf "$OUT/rules.pro" --output "$OUT/dex" "$OUT/classes.jar" "$STDLIB"
(cd "$OUT/dex" && zip -q -j "$OUT/app.unaligned.apk" classes.dex)

echo "4/5 Alignment"
zipalign -f -p 4 "$OUT/app.unaligned.apk" "$OUT/app.aligned.apk"

echo "5/5 Signing"
if [ ! -f "$KS" ]; then
  # The same key must be used every time, otherwise the app cannot be updated.
  keytool -genkeypair -keystore "$KS" -alias zidootv -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass zidootv -keypass zidootv -dname "CN=Zidoo TV" > /dev/null 2>&1
fi
apksigner sign --ks "$KS" --ks-pass pass:zidootv --key-pass pass:zidootv \
  --out /src/dist/ZidooTV.apk "$OUT/app.aligned.apk"
rm -f /src/dist/ZidooTV.apk.idsig

echo "Done: dist/ZidooTV.apk ($(du -h /src/dist/ZidooTV.apk | cut -f1))"
