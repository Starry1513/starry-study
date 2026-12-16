# 群星字幕（安卓）

和电脑版同一套：SenseVoice 本地识别（中/英/日/韩/粤）+ 断句 + "白字定下不再改、灰字是预览" + 两行滚动悬浮字幕。

- 听什么：全部声音，或只听某一个 App（安卓 10+ 的"播放声音捕获"，按 App 的 uid 过滤）
- 有的 App 禁止被录音（部分音乐 / 会员视频 App），那就录不到
- 每次开始系统会问"是否开始录制"；平板已用 root 设好免问（appops PROJECT_MEDIA allow）
- 模型 240MB：优先读 /sdcard/Android/data/com.starry.caption/files/models（群星用 adb 推的），
  没有就从群星电脑下载（http://<电脑>:8787/caption-models/…），再不行从 HuggingFace

构建：在 Linux 上 `bash build.sh`（不用 Gradle：javac + dx + aapt + apksigner），
依赖放 libs/：android-34.jar、sherpa-onnx.aar（v2.0.1）、kotlin-stdlib.jar
