#!/bin/bash
# 群星取词构建（v0.7 起带 OCR）：aapt → javac → d8（ORT 有 lambda，老 dx 不行）→ 加 arm64 原生库 → zipalign → apksigner
set -e
cd /home/claude/lookup
AJ=/mnt/user-data/uploads/android/starry_hub_android/libs/android-34.jar; KS=/mnt/user-data/uploads/android/starry_wallpaper/debug.keystore
ORT=/home/claude/ort/aar; D8=/home/claude/bt/n/android-16/lib/d8.jar
rm -rf out gen && mkdir -p out/cls gen out/native/lib/arm64-v8a
aapt package -f -0 onnx -M AndroidManifest.xml -S res -A assets -I "$AJ" -J gen -F out/base.apk
javac -nowarn -encoding UTF-8 --release 8 -cp "$AJ:$ORT/classes.jar" -d out/cls $(find src gen -name "*.java") 2>&1 | grep -v "JAVA_TOOL\|obsolete\|Xlint\|^Note" || true
ls out/cls/com/starry/lookup/Ocr.class >/dev/null
(cd out/cls && jar cf ../app.jar .)
java -cp "$D8" com.android.tools.r8.D8 --release --min-api 26 --lib "$AJ" --output out out/app.jar "$ORT/classes.jar" 2>&1 | grep -v "JAVA_TOOL" || true
ls out/classes.dex >/dev/null
cp $ORT/jni/arm64-v8a/*.so out/native/lib/arm64-v8a/
cd out && cp base.apk u.apk && aapt add u.apk classes.dex >/dev/null
(cd native && aapt add ../u.apk lib/arm64-v8a/libonnxruntime.so lib/arm64-v8a/libonnxruntime4j_jni.so >/dev/null)
zipalign -f -p 4 u.apk a.apk
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android --out ../StarryLookup.apk a.apk 2>&1 | grep -v JAVA_TOOL || true
cd .. && ls -la StarryLookup.apk
