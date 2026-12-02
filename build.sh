#!/usr/bin/env bash
# 不依赖 Android Studio / Gradle：直接 aapt2 + javac + d8 + zipalign + apksigner。
# 需要：JDK 17+、Android SDK 的 build-tools 与 platforms（apt 装 android-sdk-build-tools 也行）。
set -euo pipefail
cd "$(dirname "$0")"

PKG=${PKG:-com.lcs.likehaptic}
VERSION_CODE=${VERSION_CODE:-26}
VERSION_NAME=${VERSION_NAME:-2.6}
MIN_SDK=${MIN_SDK:-21}
TARGET_SDK=${TARGET_SDK:-28}

SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/lib/android-sdk}}
BT=$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1 || true)
AJ=$(ls "$SDK"/platforms/*/android.jar 2>/dev/null | sort -V | tail -1 || true)

if [ -z "${BT:-}" ]; then
    echo "找不到 build-tools。请设置 ANDROID_HOME 指向 Android SDK。" >&2
    exit 1
fi
if [ -z "${AJ:-}" ]; then
    echo "找不到 platforms/*/android.jar。请设置 ANDROID_HOME。" >&2
    exit 1
fi

TOOLS=.tools
R8=$TOOLS/r8.jar
R8_URL=https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.2.42/r8-8.2.42.jar
KS=${KEYSTORE:-$TOOLS/debug.jks}
KS_PASS=${KEYSTORE_PASS:-android}
KS_ALIAS=${KEYSTORE_ALIAS:-debug}

OUT=build
DIST=dist
MANIFEST=app/src/main/AndroidManifest.xml

mkdir -p "$TOOLS" "$DIST"
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/gen" "$OUT/dex"

echo "== SDK: $SDK"
echo "== build-tools: $BT"

if [ ! -f "$R8" ]; then
    echo "== 下载 d8（$(basename "$R8_URL")）"
    python3 -c "import urllib.request,sys;urllib.request.urlretrieve('$R8_URL','$R8')"
fi

echo "== 资源编译"
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip"

# aapt2 需要 manifest 里带 package 属性；AGP 8 又禁止带。
# 所以仓库里那份不带，这里临时补一个出来，保证两边共用同一个源文件。
python3 - "$MANIFEST" "$OUT/AndroidManifest.xml" "$PKG" "$VERSION_CODE" "$VERSION_NAME" <<'PY'
import re, sys
src, dst, pkg, vcode, vname = sys.argv[1:6]
s = open(src, encoding="utf-8").read()
i = s.index("<manifest")
j = s.index(">", i)
head = s[i:j]
if "package=" not in head:
    head = head.replace("<manifest", '<manifest package="%s"' % pkg, 1)
head = re.sub(r'android:versionCode="\d+"', 'android:versionCode="%s"' % vcode, head)
head = re.sub(r'android:versionName="[^"]*"', 'android:versionName="%s"' % vname, head)
open(dst, "w", encoding="utf-8").write(s[:i] + head + s[j:])
PY

echo "== 链接"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$AJ" \
    --manifest "$OUT/AndroidManifest.xml" \
    --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    --java "$OUT/gen" \
    "$OUT/res.zip"

echo "== javac"
find app/src/main/java "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -nowarn -source 8 -target 8 -bootclasspath "$AJ" -d "$OUT/classes" @"$OUT/sources.txt"

echo "== d8"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
java -cp "$R8" com.android.tools.r8.D8 --min-api "$MIN_SDK" --lib "$AJ" \
    --output "$OUT/dex" @"$OUT/classes.txt"

echo "== 打包"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
python3 - "$OUT/unsigned.apk" "$OUT/dex/classes.dex" <<'PY'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
PY

echo "== 对齐"
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

if [ ! -f "$KS" ]; then
    echo "== 生成调试签名（发布请换自己的 keystore：KEYSTORE=/path/to/x.jks）"
    keytool -genkeypair -keystore "$KS" -alias "$KS_ALIAS" -keyalg RSA -keysize 2048 \
        -validity 10000 -storepass "$KS_PASS" -keypass "$KS_PASS" \
        -dname "CN=LikeHaptic, O=LikeHaptic, C=CN" >/dev/null 2>&1
fi

echo "== 签名"
apksigner sign --ks "$KS" --ks-key-alias "$KS_ALIAS" \
    --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
    --v1-signing-enabled true --v2-signing-enabled true \
    --out "$DIST/LikeHaptic-$VERSION_NAME.apk" "$OUT/aligned.apk"

apksigner verify --print-certs "$DIST/LikeHaptic-$VERSION_NAME.apk" | head -3
echo "== 完成：$DIST/LikeHaptic-$VERSION_NAME.apk"
