#!/usr/bin/env bash
# 景兆 HERMES 2.9.0 手工构建脚本（与 Gradle 二选一，均使用同一份源码）
# 自动定位 JDK / Android SDK / sherpa-onnx AAR，不依赖个人机器路径。
set -e
cd "$(dirname "$0")"

# --- JDK ---
if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
  JAVAC="$JAVA_HOME/bin/javac"
elif command -v javac >/dev/null 2>&1; then
  JAVAC="$(command -v javac)"
  JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$JAVAC")")")"
else
  echo "错误: 找不到 javac，请安装 JDK 17 或设置 JAVA_HOME" >&2; exit 1
fi

# --- Android SDK ---
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then
  for c in "$HOME/Android/Sdk" /opt/android-sdk /root/android-sdk; do
    [ -f "$c/platforms/android-34/android.jar" ] && SDK="$c" && break
  done
fi
BT="$SDK/build-tools/34.0.0"
AJ="$SDK/platforms/android-34/android.jar"
[ -f "$AJ" ] || { echo "错误: 找不到 Android SDK 34 ($AJ)，请设置 ANDROID_HOME" >&2; exit 1; }
[ -x "$BT/aapt2" ] || { echo "错误: 找不到 build-tools 34.0.0 ($BT)" >&2; exit 1; }

# --- sherpa-onnx AAR (离线 ASR/TTS) ---
SHERPA_VER="1.12.34"
AAR="${SHERPA_AAR:-app/libs/sherpa-onnx-$SHERPA_VER.aar}"
if [ ! -f "$AAR" ]; then
  AAR="build/libs/sherpa-onnx-$SHERPA_VER.aar"
  mkdir -p build/libs
  [ -f "$AAR" ] || curl -fsSL -o "$AAR" \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$SHERPA_VER/sherpa-onnx-$SHERPA_VER.aar"
fi

# --- kotlin-stdlib (OfflineTts 回调接口) ---
KVER="1.9.24"
KOTLIN="$(find "$HOME/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/$KVER" \
  -name "kotlin-stdlib-$KVER.jar" 2>/dev/null | head -1 || true)"
if [ -z "$KOTLIN" ]; then
  KOTLIN="build/libs/kotlin-stdlib-$KVER.jar"
  mkdir -p build/libs
  [ -f "$KOTLIN" ] || curl -fsSL -o "$KOTLIN" \
    "https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/$KVER/kotlin-stdlib-$KVER.jar"
fi

# --- 签名密钥（仅本机开发用，不入库） ---
KS="${SIGN_KEYSTORE:-build/debug.keystore}"
if [ ! -f "$KS" ]; then
  mkdir -p build
  "$JAVA_HOME/bin/keytool" -genkeypair -v -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Hermes Jingzhao, OU=Dev, O=Hermes, L=CN, S=CN, C=CN" >/dev/null 2>&1
fi

# 统一转绝对路径，避免后续 cd 子目录后相对路径失效
AAR="$(readlink -f "$AAR")"
KOTLIN="$(readlink -f "$KOTLIN")"
KS="$(readlink -f "$KS")"

rm -rf out; mkdir -p out/classes out/dex out/aar out/gen out/res
(cd out/aar && unzip -qo "$AAR" classes.jar "jni/arm64-v8a/*" "jni/armeabi-v7a/*")
"$BT/aapt2" compile --dir res -o out/res/res.zip
"$BT/aapt2" link -o out/unsigned.apk -I "$AJ" --manifest AndroidManifest.xml out/res/res.zip \
  --java out/gen --min-sdk-version 26 --target-sdk-version 34 --version-code 29 --version-name 2.9.0 \
  -A assets -0 onnx -0 bbpe -0 fst
"$JAVAC" -encoding UTF-8 -source 17 -target 17 -cp "$AJ:out/aar/classes.jar:$KOTLIN" \
  -d out/classes $(find src -name '*.java') $(find out/gen -name '*.java')
"$BT/d8" --lib "$AJ" --min-api 26 --output out/dex \
  $(find out/classes -name '*.class') out/aar/classes.jar "$KOTLIN"
(cd out/dex && zip -q ../unsigned.apk classes*.dex)
mkdir -p out/lib/arm64-v8a out/lib/armeabi-v7a
cp -r out/aar/jni/arm64-v8a/. out/lib/arm64-v8a/
cp -r out/aar/jni/armeabi-v7a/. out/lib/armeabi-v7a/
(cd out && zip -q -0 unsigned.apk lib/arm64-v8a/*.so lib/armeabi-v7a/*.so)
"$BT/zipalign" -f -p 4 out/unsigned.apk out/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out out/Hermes-Jingzhao-2.9.0.apk out/aligned.apk
"$BT/apksigner" verify out/Hermes-Jingzhao-2.9.0.apk && echo "SIGN_OK"
ls -lh out/Hermes-Jingzhao-2.9.0.apk
