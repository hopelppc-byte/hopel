#!/usr/bin/env bash
# Manual build: aapt2 + javac + d8 + zipalign + apksigner. No Gradle/AndroidX.
set -euo pipefail
cd "$(dirname "$0")"

TOOLS="${TOOLS:-$HOME/workspace/tools}"
export JAVA_HOME="${JAVA_HOME:-$TOOLS/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
ANDROID_HOME="${ANDROID_HOME:-$TOOLS/android-sdk}"
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
OUT="${OUT:-$HOME/workspace/your_files/airvision-probe/AirVisionProbe.apk}"
KEYSTORE="${KEYSTORE:-$PWD/debug.keystore}"

mkdir -p build/classes build/dex "$(dirname "$OUT")"
rm -rf build/classes/* build/dex/* build/res.zip build/unsigned.apk build/aligned.apk

echo "== aapt2 compile/link =="
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/unsigned.apk \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  --min-sdk-version 26 --target-sdk-version 34 \
  build/res.zip

echo "== javac =="
find src -name '*.java' > build/sources.txt
# -cp (not -bootclasspath): android.jar lacks LambdaMetafactory for javac's
# invokedynamic bootstrap; d8 desugars lambdas for min-api 26.
"$JAVA_HOME/bin/javac" -cp "$ANDROID_JAR" \
  -source 8 -target 8 -encoding UTF-8 \
  -d build/classes @build/sources.txt

echo "== d8 =="
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 \
  --output build/dex $(find build/classes -name '*.class')

echo "== package =="
cp build/unsigned.apk build/with-dex.apk
(cd build/dex && zip -q ../with-dex.apk classes.dex)
"$BT/zipalign" -f 4 build/with-dex.apk build/aligned.apk

if [ ! -f "$KEYSTORE" ]; then
  echo "== create debug keystore =="
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KEYSTORE" \
    -storepass android -keypass android -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=AirVision Probe,C=TW"
fi

echo "== sign =="
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android \
  --key-pass pass:android --out "$OUT" build/aligned.apk

echo "== verify =="
"$BT/apksigner" verify --verbose "$OUT"
"$BT/aapt2" dump badging "$OUT" | head -20
ls -lh "$OUT"
