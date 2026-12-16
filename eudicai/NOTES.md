# 欧路 26.10.1 AI 语境解释 调查笔记（2026-11-17）

APK：eudic-26.10.1.apk（从平板拉取）。jadx 反编译在云端做；字符串用重复密钥 XOR 加密（p303.Cnew），已写脚本还原。
保护：libnmmvm.so（NMMP 类 dex 虚拟化）→ com.eusoft.dict.Cbreak 的方法体全是 native，但签名在、可以反射调用。另有 RootBeer root 检测。
Application：com.eusoft.dict.MainApplication

## 入口
1. 构造请求（纯 Java，未加壳）：
   com.eusoft.dict.AiWriterBuilder.m16961(String text, String context, String lang, String grammar, boolean stream)
   → AiWriterRequest{query="/writer/explain_with_context", body={"text","lang","context","stream","grammar"}}
   text=单词，context=句子，lang="en"（源语言代码，R.string.LANGUAGE），grammar=""，stream=true
2. 发送（native，内部自己拼 userid/token、走当前登录态）：
   com.eusoft.dict.Cbreak.m20912()                        // 单例
     .m20947(AiWriterRequest, p309.c<AiWriterResponse> cb, boolean stream)
   取消：Cbreak.m20912().m21081()
3. 回调 p309.c<T>：onResult(T) / onFailure(int, Exception)，流式时 onResult 被调用多次
   AiWriterBuilder.AiWriterResponse：
     code 206 = isAppend → result 是追加片段
     code 205 = isReplace → resultSpan 是全文替换
     result == null → 结束
     success、needLogin(401/6)、needPurchase(402)、needVip(412)、getMessage()
   参考用法：SpeakingExamCardView$startStreamTone$1$1、AIAnalyseChatView$Cfinal

## 另外两条（不打算用）
- Cbreak.m21080(word, engineJson, c<String>) → 拿 PromptDataModel.TopicModel（单词 AI 解释的对话主题），然后 AIChatFragment 跑聊天。只有单词，没句子；绑 UI。
- Cbreak.m21018(text, color, c<String>, p369.Ctry<AiWriterResponse>) → AIAnalyseChatView 的句子分析（流式）。
