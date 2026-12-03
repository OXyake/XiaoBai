# 任务说明：编写机器人 BiliMusic 在线音乐曲源模块

## 角色与模型
你是负责在线音乐曲源开发的子代理（模型：antigravity/gemini-3.8-flash）。

## 核心目标
使用 BiliMusic 概念，在安卓客户端内编写一套轻耦合的在线音乐曲源解析与播放适配模块。
利用 OkHttp（负责网络请求与解析，使用 B 站免登录的 Web 搜索接口获取音频流）+ 机器人现有的播放器与协议对接。

## 严格限制与约束
1. **单设备所有者原则**：你绝对不得执行任何 `adb` 命令，不得连接机器人或修改真机状态。所有设备安装和测试由主代理/设备代理统一负责。你只需在主机工作区完成设计、代码、单元测试和构建。
2. **完全隔离的工作目录**：你的所有工作、代码、测试、说明均保存在 `/root/work/xiaobai-ai/bili-music/` 目录下，不得修改其他现存生产模块源码。
3. **GitHub First 原则**：先在 GitHub 搜索现有的 BiliMusic / Bilibili audio search / stream 提取开源实现，参考成熟的解析与防盗链 Header 方案（注意 B 站音频流必须携带 User-Agent 和 Referer: https://www.bilibili.com）。
4. **Android 4.4 (API 19) 兼容性**：
   - 目标平台是 Android 4.4.2 (API 19, ARMv7)。
   - 网络请求库若使用 OkHttp，注意标准 OkHttp 3.12.x 是支持 API 19 / TLS 1.2 的版本；或者使用标准 Android HttpURLConnection / 轻量 HTTP 客户端封装。
   - 严禁使用 Java 8+ 不被 API 19 支持的高版本特性，避免 D8/dex 编译失败。
5. **轻耦合架构 (Loose Coupling)**：
   - 参考 `/root/work/xiaobai-ai/module-api/src/com/xiaobai/module/LocalProtocol.java`。
   - 曲源模块只负责“搜索关键词 -> 解析获取音频直链 URL/元数据（歌名、时长、歌手、封面）”，通过标准接口提供给播放器播放。
6. **表情与转头互动**：
   - 在播放音乐和故事的生命周期中加入表情和转头互动定义：
     - 开始播放：表情（如 104 开心、137 调皮），动作提示（如 motion_cue: gentle_sway / turn_interactive）；
     - 播放中：表情维持与音浪；
     - 停止/结束：表情恢复（102 待机/101 眨眼），头部安全回中（turn_center / Level 2 校准中心）。
7. **输出要求**：
   - 完整的 Java 源码、模块清单、build.py 构建脚本；
   - 完备的主机端单元测试（覆盖搜索解析、URL 提取、异常降级、表情/动作事件分发）；
   - 在 `/root/work/xiaobai-ai/bili-music/REPORT.md` 中编写交付报告，包含接口定义、测试证据与集成指南。
