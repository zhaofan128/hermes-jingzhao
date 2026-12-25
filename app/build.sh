set -e
B=$HOME/workspace/youtube-zh/app-build
export JAVA_HOME=$B/jdk-17.0.21.1+2; export PATH=$JAVA_HOME/bin:$PATH
BT=$B/sdk/build-tools/34.0.0; AJ=$B/sdk/platforms/android-34/android.jar
SHERPA_AAR=$HOME/workspace/freehand/app/libs/sherpa-onnx-1.12.34.aar
KOTLIN=$HOME/workspace/android-toolchain/sdk/cmdline-tools/latest/lib/external/org/jetbrains/kotlin/kotlin-stdlib/1.9.0/kotlin-stdlib-1.9.0.jar
cd "$(dirname "$0")"; rm -rf out; mkdir -p out/classes out/dex out/aar out/gen out/res
cd out/aar && unzip -q "$SHERPA_AAR" classes.jar "jni/arm64-v8a/*" && cd ../..
$BT/aapt2 compile --dir res -o out/res/res.zip
$BT/aapt2 link -o out/unsigned.apk -I $AJ --manifest AndroidManifest.xml out/res/res.zip --java out/gen --min-sdk-version 26 --target-sdk-version 34 --version-code 19 --version-name 2.8 -A assets -0 onnx
$JAVA_HOME/bin/javac -encoding UTF-8 -source 17 -target 17 -cp $AJ:out/aar/classes.jar:$KOTLIN -d out/classes $(find src -name '*.java') $(find out/gen -name '*.java')
$BT/d8 --lib $AJ --min-api 26 --output out/dex $(find out/classes -name '*.class') out/aar/classes.jar $KOTLIN
cd out/dex && zip -q ../unsigned.apk classes*.dex && cd ../..
mkdir -p out/lib/arm64-v8a && cp out/aar/jni/arm64-v8a/*.so out/lib/arm64-v8a/
cd out && zip -q -0 unsigned.apk lib/arm64-v8a/*.so && cd ..
$BT/zipalign -f -p 4 out/unsigned.apk out/aligned.apk
$BT/apksigner sign --ks ~/workspace/youtube-zh/YtZhApp/manual/debug.keystore --ks-pass pass:android --key-pass pass:android --out ~/workspace/your_files/Hermes-Jingzhao-2.8.apk out/aligned.apk
$BT/apksigner verify ~/workspace/your_files/Hermes-Jingzhao-2.8.apk && echo SIGN_OK
ls -lh ~/workspace/your_files/Hermes-Jingzhao-2.8.apk
