package com.xiaobai.module;

interface IVoiceModule {
    /** 一次性识别：整段音频已录完，上传后返回文本。 */
    String transcribe(in byte[] pcm, int count);
    /** 流式识别：开一个会话（用户还在说话时调用）。返回 "" 表示已开始。 */
    String streamBegin();
    /** 流式识别：追加采集到的一帧音频，返回当前增量文本（可为空）。 */
    String streamFeed(in byte[] pcm, int count);
    /** 流式识别：结束并返回最终文本；返回 "" 表示无结果，调用方可回退一次性识别。 */
    String streamFinish();
}
