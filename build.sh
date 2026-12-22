#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODE="${1:-build}"
VERSION_NAME="${NOVELSHELL_VERSION_NAME:-1.5.0}"
VERSION_CODE="${NOVELSHELL_VERSION_CODE:-14}"
SDK_ROOT="${ANDROID_SDK_ROOT:-/usr/lib/android-sdk}"
ANDROID_JAR="$SDK_ROOT/platforms/android-23/android.jar"
BUILD_TOOLS="$SDK_ROOT/build-tools/29.0.3"
R8_JAR="${R8_JAR:-/tmp/shupage-build-tools/r8-8.3.37.jar}"
BUILD_DIR="$ROOT/build"
DEPS_DIR="$BUILD_DIR/deps"
TEST_CLASS_DIR="$BUILD_DIR/test-classes"
GEN_DIR="$BUILD_DIR/gen"
CLASS_DIR="$BUILD_DIR/classes"
DEX_DIR="$BUILD_DIR/dex"
UNSIGNED_APK="$BUILD_DIR/NovelShell-unsigned.apk"
ALIGNED_APK="$BUILD_DIR/NovelShell-aligned.apk"
SIGNED_APK="$BUILD_DIR/NovelShell.apk"
JSOUP_JAR="$DEPS_DIR/jsoup-1.14.3.jar"
JSON_JAR="$DEPS_DIR/json-20240303.jar"
JSOUP_SHA256="92af19ec57cc77637db4490f0f5011f0444d353209ce36083bac428f9b81a39c"
JSON_SHA256="3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed"

case "$MODE" in
    build|test) ;;
    *) echo "Usage: $0 [build|test]" >&2; exit 2 ;;
esac

for tool in sha256sum javac java python3; do
    command -v "$tool" >/dev/null || { echo "Missing tool: $tool" >&2; exit 1; }
done
mkdir -p "$DEPS_DIR"

fetch_locked_jar() {
    local target="$1" url="$2" expected="$3" temporary
    if [[ ! -f "$target" ]]; then
        temporary="$target.part.$$"
        if command -v curl >/dev/null; then
            curl -fL --retry 2 --connect-timeout 20 "$url" -o "$temporary"
        else
            python3 -c 'import sys,urllib.request; urllib.request.urlretrieve(sys.argv[1], sys.argv[2])' "$url" "$temporary"
        fi
        local downloaded
        downloaded="$(sha256sum "$temporary" | awk '{print $1}')"
        if [[ "$downloaded" != "$expected" ]]; then
            rm -f "$temporary"
            echo "SHA256 mismatch for $target: expected $expected, got $downloaded" >&2
            return 1
        fi
        mv "$temporary" "$target"
    fi
    local actual
    actual="$(sha256sum "$target" | awk '{print $1}')"
    if [[ "$actual" != "$expected" ]]; then
        echo "SHA256 mismatch for cached dependency $target: expected $expected, got $actual" >&2
        return 1
    fi
}

fetch_locked_jar "$JSOUP_JAR" \
    "https://repo.maven.apache.org/maven2/org/jsoup/jsoup/1.14.3/jsoup-1.14.3.jar" \
    "$JSOUP_SHA256"

if [[ "$MODE" == "test" ]]; then
    fetch_locked_jar "$JSON_JAR" \
        "https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar" \
        "$JSON_SHA256"
    rm -rf "$TEST_CLASS_DIR"
    mkdir -p "$TEST_CLASS_DIR"
    javac --release 8 -encoding UTF-8 -classpath "$JSOUP_JAR:$JSON_JAR" \
        -d "$TEST_CLASS_DIR" \
        "$ROOT/app/src/main/java/com/shu9999/reader/SiteProfileValidator.java" \
        "$ROOT/app/src/main/java/com/shu9999/reader/HtmlProfileExtractor.java" \
        "$ROOT/app/src/main/java/com/shu9999/reader/SiteHttpClient.java" \
        "$ROOT/app/src/main/java/com/shu9999/reader/SafeHtmlPreview.java" \
         "$ROOT/app/src/main/java/com/shu9999/reader/DownloadCheckpointStore.java" \
         "$ROOT/app/src/main/java/com/shu9999/reader/ProfileDownloadTask.java" \
           "$ROOT/app/src/main/java/com/shu9999/reader/AdBlockPolicy.java" \
           "$ROOT/app/src/main/java/com/shu9999/reader/NavigationTarget.java" \
           "$ROOT/app/src/main/java/com/shu9999/reader/AnalysisHistoryStore.java" \
           "$ROOT/app/src/main/java/com/shu9999/reader/ApiConfigHistoryStore.java" \
           "$ROOT/app/src/main/java/com/shu9999/reader/SiteOriginRegistry.java" \
         "$ROOT/app/src/main/java/com/shu9999/reader/AiAdRulePolicy.java" \
          "$ROOT/app/src/main/java/com/shu9999/reader/RenderedResourceEvidence.java" \
          "$ROOT/app/src/main/java/com/shu9999/reader/RenderedResourceCaptureSession.java" \
         "$ROOT/app/src/main/java/com/shu9999/reader/AiAdRuleStore.java" \
        "$ROOT/app/src/main/java/com/shu9999/reader/SourceName.java" \
           "$ROOT/tests/html-engine/HtmlEngineTest.java" \
         "$ROOT/tests/ProfileDownloadTaskTest.java" \
           "$ROOT/tests/AdBlockPolicyTest.java" \
           "$ROOT/tests/NavigationTargetTest.java" \
          "$ROOT/tests/AnalysisHistoryStoreTest.java" \
           "$ROOT/tests/ApiConfigHistoryStoreTest.java" \
           "$ROOT/tests/SiteProfileValidatorTest.java" \
           "$ROOT/tests/SiteOriginRegistryTest.java" \
         "$ROOT/tests/AiAdRulePolicyTest.java" \
          "$ROOT/tests/RenderedResourceEvidenceTest.java" \
          "$ROOT/tests/RenderedResourceCaptureSessionTest.java" \
         "$ROOT/tests/AiAdRuleStoreTest.java" \
        "$ROOT/tests/SourceNameTest.java"
    java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.HtmlEngineTest
    java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.ProfileDownloadTaskTest
    java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.AdBlockPolicyTest
    java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.NavigationTargetTest
    java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.AnalysisHistoryStoreTest
    java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.ApiConfigHistoryStoreTest
    java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.SiteProfileValidatorTest
    java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.SiteOriginRegistryTest
     java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.AiAdRulePolicyTest
    java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.RenderedResourceEvidenceTest
    java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.RenderedResourceCaptureSessionTest
     java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.AiAdRuleStoreTest
    java -cp "$TEST_CLASS_DIR:$JSOUP_JAR:$JSON_JAR" com.shu9999.reader.SourceNameTest
    exit 0
fi

for tool in "$BUILD_TOOLS/aapt" "$BUILD_TOOLS/zipalign" "$BUILD_TOOLS/apksigner" javac java jar keytool; do
    if [[ "$tool" == */* ]]; then
        [[ -x "$tool" ]] || { echo "Missing tool: $tool" >&2; exit 1; }
    else
        command -v "$tool" >/dev/null || { echo "Missing tool: $tool" >&2; exit 1; }
    fi
done
[[ -f "$ANDROID_JAR" ]] || { echo "Missing Android API 23: $ANDROID_JAR" >&2; exit 1; }
if [[ ! -f "$R8_JAR" ]]; then
    mkdir -p "$(dirname "$R8_JAR")"
    R8_URL="https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.3.37/r8-8.3.37.jar"
    if command -v curl >/dev/null; then
        curl -fL "$R8_URL" -o "$R8_JAR"
    else
        python3 -c 'import sys,urllib.request; urllib.request.urlretrieve(sys.argv[1], sys.argv[2])' "$R8_URL" "$R8_JAR"
    fi
fi

rm -rf "$GEN_DIR" "$CLASS_DIR" "$DEX_DIR"
mkdir -p "$GEN_DIR" "$CLASS_DIR" "$DEX_DIR"

"$BUILD_TOOLS/aapt" package -f -m \
    -J "$GEN_DIR" \
    -M "$ROOT/app/src/main/AndroidManifest.xml" \
    -S "$ROOT/app/src/main/res" \
    -I "$ANDROID_JAR" \
    --min-sdk-version 23 \
    --target-sdk-version 28 \
    --version-code "$VERSION_CODE" \
    --version-name "$VERSION_NAME" \
    -F "$UNSIGNED_APK"

shopt -s globstar nullglob
JAVA_SOURCES=("$ROOT"/app/src/main/java/**/*.java "$GEN_DIR"/**/*.java)
[[ ${#JAVA_SOURCES[@]} -gt 0 ]] || { echo "No Java sources found" >&2; exit 1; }
javac --release 8 -encoding UTF-8 -classpath "$ANDROID_JAR:$JSOUP_JAR" \
    -d "$CLASS_DIR" "${JAVA_SOURCES[@]}"
jar --create --file "$BUILD_DIR/classes.jar" -C "$CLASS_DIR" .
java -cp "$R8_JAR" com.android.tools.r8.D8 \
    --lib "$ANDROID_JAR" \
    --min-api 23 \
    --output "$DEX_DIR" \
    "$BUILD_DIR/classes.jar" "$JSOUP_JAR"

for dex in "$DEX_DIR"/classes*.dex; do
    [[ -f "$dex" ]] || continue
    jar --update --file "$UNSIGNED_APK" -C "$DEX_DIR" "$(basename "$dex")"
done
"$BUILD_TOOLS/zipalign" -f 4 "$UNSIGNED_APK" "$ALIGNED_APK"

KEYSTORE="${NOVELSHELL_KEYSTORE:-$BUILD_DIR/novelshell.keystore}"
KEY_ALIAS="${NOVELSHELL_KEY_ALIAS:-novelshell}"
PASSWORD_FILE="$BUILD_DIR/signing.password"
if [[ -n "${NOVELSHELL_KEYSTORE_PASSWORD:-}" ]]; then
    STORE_PASS="$NOVELSHELL_KEYSTORE_PASSWORD"
elif [[ -f "$PASSWORD_FILE" ]]; then
    IFS= read -r STORE_PASS < "$PASSWORD_FILE"
else
    STORE_PASS="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
    (umask 077 && printf '%s\n' "$STORE_PASS" > "$PASSWORD_FILE")
fi
[[ -n "$STORE_PASS" ]] || { echo "Keystore password is empty" >&2; exit 1; }
if [[ ! -f "$KEYSTORE" ]]; then
    keytool -genkeypair -noprompt \
        -keystore "$KEYSTORE" \
        -storepass "$STORE_PASS" \
        -keypass "$STORE_PASS" \
        -alias "$KEY_ALIAS" \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=NovelShell, OU=Local Build, O=NovelShell, C=CN"
fi
"$BUILD_TOOLS/apksigner" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$STORE_PASS" \
    --key-pass "pass:$STORE_PASS" \
    --out "$SIGNED_APK" \
    "$ALIGNED_APK"
"$BUILD_TOOLS/apksigner" verify --verbose "$SIGNED_APK"
"$BUILD_TOOLS/aapt" dump badging "$SIGNED_APK" | sed -n '1,3p'

DELIVERY_DIR="${NOVELSHELL_DELIVERY_DIR:-}"
if [[ -z "$DELIVERY_DIR" && -d "/sdcard/Download/DSH-Go" ]]; then
    DELIVERY_DIR="/sdcard/Download/DSH-Go/NovelShell"
fi
if [[ -n "$DELIVERY_DIR" ]]; then
    mkdir -p "$DELIVERY_DIR"
    DELIVERY_APK_NAME="NovelShell-v${VERSION_NAME}.apk"
    cp "$SIGNED_APK" "$DELIVERY_DIR/$DELIVERY_APK_NAME"
    echo "APK: $DELIVERY_DIR/$DELIVERY_APK_NAME"
else
    echo "APK: $SIGNED_APK"
fi
