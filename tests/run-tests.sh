#!/usr/bin/env bash
# JVM unit/negative tests for core logic (crypto, backup JSON, MIME).
# Requires: JDK 17 and tests/lib/json.jar (org.json) + Android platform jar.
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-$PWD/../toolchain/jdk}"
ANDROID_JAR="${ANDROID_JAR:-$PWD/../toolchain/android-sdk/platforms/android-35/android.jar}"
JSON_JAR="$PWD/../tests/lib/json.jar"
[ -f "$JSON_JAR" ] || JSON_JAR="$PWD/tests/lib/json.jar"
OUT="$PWD/tests/out"
rm -rf "$OUT"; mkdir -p "$OUT"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -cp "$JSON_JAR:$ANDROID_JAR" -d "$OUT" \
    tests/shims/android/util/Base64.java \
    app/src/main/java/com/haz/smsvault/CryptoUtil.java \
    app/src/main/java/com/haz/smsvault/SmsMessage.java \
    app/src/main/java/com/haz/smsvault/SmsStore.java \
    app/src/main/java/com/haz/smsvault/GmailClient.java \
    app/src/main/java/com/haz/smsvault/BackupPlanner.java \
    app/src/main/java/com/haz/smsvault/MailTransport.java \
    app/src/main/java/com/haz/smsvault/GmailImapClient.java \
    app/src/main/java/com/haz/smsvault/MailProvider.java \
    app/src/main/java/com/haz/smsvault/ExportFormats.java \
    tests/src/TestSuite.java tests/src/DeepTestSuite.java
"$JAVA_HOME/bin/java" -Djava.net.preferIPv4Stack=true -cp "$OUT:$JSON_JAR:$ANDROID_JAR" TestSuite
"$JAVA_HOME/bin/java" -Djava.net.preferIPv4Stack=true -cp "$OUT:$JSON_JAR:$ANDROID_JAR" com.haz.smsvault.DeepTestSuite
