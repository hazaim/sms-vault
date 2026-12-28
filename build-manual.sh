#!/usr/bin/env bash
# Manual APK build without Gradle (aapt2 + javac + d8 + apksigner).
# Normal development should use Android Studio / ./gradlew assembleRelease.
# This script exists so the APK can be built in restricted-network environments
# where dependency AARs/JARs were fetched beforehand into ../deps.
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-$PWD/../toolchain/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"
ANDROID_HOME="${ANDROID_HOME:-$PWD/../toolchain/android-sdk}"
BT="$ANDROID_HOME/build-tools/35.0.0"
PLATFORM="$ANDROID_HOME/platforms/android-35/android.jar"
DEPS="$PWD/../deps"
BUILD="$PWD/build-manual"
rm -rf "$BUILD"
mkdir -p "$BUILD/compiled-res" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

# 1. Compile resources: app + every dependency AAR
"$BT/aapt2" compile --dir app/src/main/res -o "$BUILD/compiled-res/app.zip"
RES_ZIPS=("$BUILD/compiled-res/app.zip")
EXTRA_PACKAGES=""
for extracted in "$DEPS"/*/extracted; do
    name="$(basename "$(dirname "$extracted")")"
    if [ -d "$extracted/res" ]; then
        "$BT/aapt2" compile --dir "$extracted/res" -o "$BUILD/compiled-res/$name.zip"
        RES_ZIPS+=("$BUILD/compiled-res/$name.zip")
    fi
    pkg="$(grep -o 'package="[^"]*"' "$extracted/AndroidManifest.xml" | head -1 | cut -d'"' -f2 || true)"
    if [ -n "$pkg" ]; then
        EXTRA_PACKAGES="${EXTRA_PACKAGES:+$EXTRA_PACKAGES:}$pkg"
    fi
done

# 2. Manifest copy with package attribute (Gradle normally injects this)
sed 's|<manifest |<manifest package="com.haz.smsvault" |' \
    app/src/main/AndroidManifest.xml > "$BUILD/AndroidManifest.xml"

# 3. Link resources, generate R.java for app + dependency packages
"$BT/aapt2" link \
    -I "$PLATFORM" \
    --manifest "$BUILD/AndroidManifest.xml" \
    --min-sdk-version 26 \
    --target-sdk-version 35 \
    --version-code 17 \
    --version-name 2.6.0 \
    --extra-packages "$EXTRA_PACKAGES" \
    --java "$BUILD/gen" \
    -o "$BUILD/app-unsigned.apk" \
    "${RES_ZIPS[@]}"

# 4. Compile Java sources
JARS=()
for jar in "$DEPS"/*/*.jar "$DEPS"/*/extracted/classes.jar; do
    case "$jar" in
        *kotlin-stdlib-common*|*annotations-13.0*) continue ;;
    esac
    JARS+=("$jar")
done
CP="$(IFS=:; echo "${JARS[*]}")"
find app/src/main/java "$BUILD/gen" -name "*.java" > "$BUILD/sources.txt"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 \
    -cp "$PLATFORM:$CP" \
    -d "$BUILD/classes" @"$BUILD/sources.txt" 2> "$BUILD/javac.log" || {
        cat "$BUILD/javac.log"; exit 1; }

# 5. Dex with R8 shrink when available (native multidex, minSdk 26),
#    otherwise plain d8.
if [ -f "$PWD/../toolchain/r8.jar" ]; then
    cat app/proguard-rules.pro > "$BUILD/keep-rules.pro"
    for rules in "$DEPS"/*/extracted/proguard.txt; do
        [ -f "$rules" ] && cat "$rules" >> "$BUILD/keep-rules.pro"
    done
    "$JAVA_HOME/bin/java" -Xmx1536m -cp "$PWD/../toolchain/r8.jar" com.android.tools.r8.R8 \
        --release --min-api 26 --lib "$PLATFORM" \
        --pg-conf "$BUILD/keep-rules.pro" \
        --output "$BUILD/dex" \
        $(find "$BUILD/classes" -name "*.class") "${JARS[@]}"
else
    "$BT/d8" --min-api 26 --lib "$PLATFORM" --output "$BUILD/dex" \
        $(find "$BUILD/classes" -name "*.class") "${JARS[@]}"
fi

# 6. Package, align, sign
cp "$BUILD/app-unsigned.apk" "$BUILD/app-with-dex.apk"
(cd "$BUILD/dex" && zip -q "$BUILD/app-with-dex.apk" classes*.dex)
"$BT/zipalign" -f 4 "$BUILD/app-with-dex.apk" "$BUILD/app-aligned.apk"

# shellcheck disable=SC1091
STORE_FILE="$(grep '^storeFile=' keystore.properties | cut -d= -f2)"
STORE_PASS="$(grep '^storePassword=' keystore.properties | cut -d= -f2)"
KEY_ALIAS="$(grep '^keyAlias=' keystore.properties | cut -d= -f2)"
KEY_PASS="$(grep '^keyPassword=' keystore.properties | cut -d= -f2)"
"$BT/apksigner" sign \
    --ks "$STORE_FILE" --ks-pass "pass:$STORE_PASS" \
    --ks-key-alias "$KEY_ALIAS" --key-pass "pass:$KEY_PASS" \
    --out "$BUILD/sms-vault-2.6.0.apk" "$BUILD/app-aligned.apk"
"$BT/apksigner" verify --verbose "$BUILD/sms-vault-2.6.0.apk" | head -5
ls -lh "$BUILD/sms-vault-2.6.0.apk"
echo "APK: $BUILD/sms-vault-2.6.0.apk"
