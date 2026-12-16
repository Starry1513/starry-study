#!/bin/bash
# 不用 Gradle 的极简构建：javac → dx → aapt → zipalign → apksigner
# 依赖（Ubuntu）：aapt apksigner dalvik-exchange zipalign + JDK
# 另需：android-34.jar（AOSP 的 android.jar）、sherpa-onnx-2.0.1.aar、kotlin-stdlib.jar
set -e
cd "$(dirname "$0")"
LIB=${LIB:-./libs}
AJ=$LIB/android-34.jar
rm -rf build && mkdir -p build/classes build/apk/lib/arm64-v8a build/aar
unzip -oq $LIB/sherpa-onnx.aar -d build/aar
cp $LIB/kotlin-stdlib.jar build/ks.jar
zip -dq build/ks.jar 'META-INF/versions/*' 'module-info.class' 2>/dev/null || true

javac -nowarn -encoding UTF-8 --release 8 -cp "$AJ:build/aar/classes.jar:build/ks.jar" -d build/classes $(find src -name '*.java') 2>&1 | grep -v "JAVA_TOOL_OPTIONS\|warning\|bootstrap" || true
[ -f build/classes/com/starry/caption/MainActivity.class ] || { echo "javac 失败"; exit 1; }
(cd build/classes && jar cf ../app.jar com)
dalvik-exchange --dex --min-sdk-version=26 --output=build/apk/classes.dex build/app.jar build/aar/classes.jar build/ks.jar 2>&1 | grep -v JAVA_TOOL_OPTIONS || true
cp build/aar/jni/arm64-v8a/*.so build/apk/lib/arm64-v8a/

aapt package -f -M AndroidManifest.xml -I $AJ -F build/base.apk
(cd build/apk && zip -qr -0 ../base.apk lib && zip -qr ../base.apk classes.dex)
zipalign -f -p 4 build/base.apk build/aligned.apk
[ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore -storepass android -keypass android -alias starry \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Starry" 2>&1 | grep -v JAVA_TOOL_OPTIONS || true
apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android --out StarryCaption.apk build/aligned.apk 2>&1 | grep -v JAVA_TOOL_OPTIONS || true
ls -la StarryCaption.apk
