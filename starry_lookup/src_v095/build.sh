set -e
cd /home/claude/lookup
AJ=/mnt/user-data/uploads/android/starry_hub_android/libs/android-34.jar; KS=/mnt/user-data/uploads/android/starry_wallpaper/debug.keystore
ORT=/mnt/user-data/uploads/android/tools/buildlibs/ort/classes.jar; R8=/mnt/user-data/uploads/android/tools/buildlibs/r8-8.13.25.jar
OLD=/mnt/user-data/uploads/android/starry_lookup/StarryLookup_v071.apk
[ -f assets/dict.tsv ] || unzip -o -q $OLD assets/dict.tsv -d .
rm -rf out gen && mkdir -p out/cls gen out/native
unzip -o -q $OLD 'lib/*' -d out/native
aapt package -f -0 onnx -M AndroidManifest.xml -S res -A assets -I "$AJ" -J gen -F out/base.apk
javac -nowarn -encoding UTF-8 --release 8 -cp "$AJ:$ORT" -d out/cls $(find src gen -name "*.java") 2>&1 | grep -v "JAVA_TOOL\|obsolete\|Xlint\|^Note\|warning" || true
ls out/cls/com/starry/lookup/Ocr.class >/dev/null
(cd out/cls && jar cf ../app.jar .)
java -cp "$R8" com.android.tools.r8.D8 --release --min-api 26 --lib "$AJ" --output out out/app.jar "$ORT" 2>&1 | grep -v "JAVA_TOOL" || true
ls out/classes.dex >/dev/null
cd out && cp base.apk u.apk && aapt add u.apk classes.dex >/dev/null
(cd native && aapt add ../u.apk $(find lib -name '*.so') >/dev/null)
zipalign -f -p 4 u.apk a.apk
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android --out ../StarryLookup.apk a.apk 2>&1 | grep -v JAVA_TOOL || true
cd .. && ls -la StarryLookup.apk && unzip -l StarryLookup.apk | tail -1
