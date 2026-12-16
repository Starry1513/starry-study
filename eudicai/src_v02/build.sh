#!/bin/bash
# 群星·欧路 AI（LSPosed 模块）构建：aapt → javac（对着 stub 编译，stub 不打进 dex）→ dx → apksigner
set -e
cd "$(dirname "$0")"
AJ=${AJ:-../starry_hub_android/libs/android-34.jar}; KS=${KS:-../starry_wallpaper/debug.keystore}
rm -rf out gen && mkdir -p out/cls out/stub gen
aapt package -f -M AndroidManifest.xml -S res -A assets -I "$AJ" -J gen -F out/base.apk
javac -nowarn -encoding UTF-8 --release 8 -cp "$AJ" -d out/stub $(find stub -name '*.java') 2>&1 | grep -v "warning\|JAVA_TOOL\|^Note" || true
javac -nowarn -encoding UTF-8 --release 8 -cp "$AJ:out/stub" -d out/cls $(find src gen -name '*.java') 2>&1 | grep -v "warning\|JAVA_TOOL\|^Note" || true
dalvik-exchange --dex --min-sdk-version=26 --output=out/classes.dex out/cls 2>&1 | grep -v JAVA_TOOL || true
cd out && cp base.apk u.apk && aapt add u.apk classes.dex >/dev/null && zipalign -f 4 u.apk a.apk
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android --out ../StarryEudicAI.apk a.apk 2>&1 | grep -v JAVA_TOOL || true
cd .. && ls -la StarryEudicAI.apk
