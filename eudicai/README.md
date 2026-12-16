# 群星·欧路 AI（com.starry.eudicai，LSPosed 模块）

让「群星取词」点词时，在弹窗里显示欧路 AI 的语境意。模块只在欧路进程里调用欧路自己的 AI，用欧路当前的登录状态；不读取、不导出凭证，也不在欧路之外访问它的服务器。每次点词只发一个请求。

## 文件
- StarryEudicAI_v02.apk：模块（v0.2）；源码 src_v02.tgz（build.sh 构建，对着 stub/ 里的 Xposed API 存根编译）
- NOTES.md：欧路 26.10.1 的调查笔记（入口、回调、风险）
- eudic-26.10.1.apk：从平板拉下来的欧路，反编译用
- adb.sh / ui.sh：通过 adb 桥接发命令、读界面

## 协议
请求（发给 com.eusoft.eudic，发送方需要签名权限 com.starry.eudicai.USE；群星取词和本模块都用 starry_wallpaper/debug.keystore 签名）：
- com.starry.eudicai.EXPLAIN：id, word, sent, lang(默认 en), reply_pkg(默认 com.starry.lookup), debug(可选，日志里打出全文)
- com.starry.eudicai.CANCEL：id
- com.starry.eudicai.PING
回复（发给 reply_pkg）：com.starry.lookup.EXPLAIN_CHUNK：id, text(到目前为止的全文), done, error, code, src=eudic

## 欧路内部入口（按签名找，名字是混淆过的）
- AiWriterBuilder 里 static (String,String,String,String,boolean)→AiWriterRequest：/writer/explain_with_context
- com.eusoft.dict.break 单例 + (AiWriterRequest, 回调接口, boolean) 发送；取消方法名 ၰ
- 欧路升级后签名对不上时，PING 会返回"欧路接口不可用"，不会让欧路崩溃

## 测试
su -c "am broadcast -a com.starry.eudicai.EXPLAIN -p com.eusoft.eudic --es id t1 --ez debug true --es word bank --es sent 'We sat on the bank of the river.'"
日志：su -c "grep StarryEudicAI /data/adb/lspd/log/modules_*.log | tail"
