#!/usr/bin/env bash
# 构建 Xiaobai Player APK（无需 Gradle，仅需 JDK + Android build-tools + platform android-19）
# 用法: ./build.sh [SDK 路径]，默认 /opt/android-sdk
set -euo pipefail
SDK=${1:-${ANDROID_HOME:-/opt/android-sdk}}
BT=$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)
PLATFORM=$(ls -d "$SDK"/platforms/android-19 2>/dev/null | head -1)
JAR="$PLATFORM/android.jar"
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=${XIAOBAI_BUILD_DIR:-"$HERE/build"}
if [ -n "${XIAOBAI_BUILD_DIR:-}" ] && [ -e "$OUT" ]; then
    printf '%s\n' "Custom build output must be a new directory: $OUT" >&2
    exit 1
fi
KS="$HERE/keys/debug.keystore"

[ -x "$BT/aapt" ] || { echo "找不到 aapt，检查 SDK: $SDK"; exit 1; }
[ -f "$JAR" ] || { echo "找不到 android-19/android.jar"; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$HERE/keys"

CP="$JAR"
for f in "$HERE"/libs/*.jar; do
    [ -f "$f" ] && CP="$CP:$f"
done

# Preserve synthetic parameter names for JDK21/D8 compatibility.
javac -parameters -source 8 -target 8 -Xlint:-options -nowarn -bootclasspath "$JAR" -cp "$CP" -d "$OUT/classes" \
    $(find "$HERE/src" -name '*.java')

"$BT/d8" --min-api 19 --lib "$JAR" --output "$OUT/dex" \
    $(find "$OUT/classes" -name '*.class') \
    $(ls "$HERE"/libs/*.jar 2>/dev/null || true)

"$BT/aapt" package -f -M "$HERE/AndroidManifest.xml" -I "$JAR" \
    -F "$OUT/unsigned.apk"

python3 - "$OUT/unsigned.apk" "$OUT/dex/classes.dex" <<'PY'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
PY

if [ ! -f "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -storepass xiaobai -keypass xiaobai \
        -alias xiaobai -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Xiaobai Player,O=Local,C=CN" >/dev/null 2>&1
fi

"$BT/apksigner" sign --ks "$KS" --ks-pass pass:xiaobai --key-pass pass:xiaobai \
    --out "$OUT/xiaobai-player.apk" "$OUT/unsigned.apk"

"$BT/apksigner" verify "$OUT/xiaobai-player.apk"
echo "OK: $OUT/xiaobai-player.apk"
