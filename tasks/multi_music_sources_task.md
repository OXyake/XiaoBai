# 任务说明：编写机器人多曲源接入模块 (BiliMusic + Navidrome + 网易云音乐 + QQ音乐)

## 角色与模型
你是负责曲源开发与扩展的子代理（模型：antigravity/gemini-3.8-flash）。

## 核心目标与播放优先级
根据用户最新指令，在已完成的 `bili-music` 模块基础上，继续扩展接入 **Navidrome**、**网易云音乐** 和 **QQ音乐**，并实现严格的串联降级优先级引擎：
**1. 本地已有曲目/缓存 (Local/Cache)** 
**2. BiliMusic (B站免登录Web检索与音频流解析)**
**3. Navidrome (自有私有音乐库 OpenSubsonic API)**
**4. 网易云音乐 (NetEase Cloud Music 免登录/公开接口)**
**5. QQ音乐 (QQ Music 免登录/公开接口)**

前一级若无搜索结果、解析失败或网络异常，平滑降级至下一级，不打断用户体验，不输出刺耳错误语音。

## 详细功能需求与约束

### 1. 严格约束
- **严禁使用 ADB**：你是主机开发子代理，严禁执行 `adb` 命令或触碰机器人实机。安装与真机验收由主代理负责。
- **目录隔离**：所有开发在 `/root/work/xiaobai-ai/bili-music/`（或其子模块）中完成，不修改现存其他生产模块。
- **凭据安全**：Navidrome 基础地址为 `http://192.168.124.245:4533`，用户名为 `yake`。密码必须通过配置文件（如 `music_config.json` 或 `shared_prefs` 键值）动态加载，**绝不硬编码在 Java 源码、git 提交或 APK 资源中**。
- **Android 4.4 (API 19) 深度兼容**：
  - 纯 Java 7 语法（严禁使用 Lambda、Stream、`java.time`）。
  - 网络库沿用已验证的 `okhttp-3.2.0.jar` + `okio-1.6.0.jar`，结合 `BiliTls` 现代化 TLS 工厂。
  - 构建产物必须符合 API 19、DEX 035，并经过 v1 (JAR signing) 签名验证。

### 2. 各曲源实现细节
1. **Navidrome (OpenSubsonic API)**：
   - 接口遵循 OpenSubsonic / Subsonic 1.16.1 规范：
     - 搜索：`/rest/search3.view?query={kw}&u={user}&t={token}&s={salt}&v=1.16.1&c=xiaobai&f=json`
     - 播放直链：`/rest/stream.view?id={songId}&u={user}&t={token}&s={salt}&v=1.16.1&c=xiaobai`
     - 鉴权算法：`token = md5(password + salt)`，`salt` 为随机字符串。
     - 解析返回的歌曲列表：`title`, `artist`, `duration`, `streamUrl`。
2. **网易云音乐 (NetEase)**：
   - 免登录搜索端点（例如通过标准公开 Web 接口或经过验证的免登录检索 API）：
     - 提取歌名、歌手、时长、音频直链（如 `http://music.163.com/song/media/outer/url?id={id}.mp3` 或官方流解析）。
3. **QQ音乐 (QQ Music)**：
   - 免登录搜索与公开曲目解析（Web 搜索端点提取 songmid、时长、免费歌曲播放流）。
4. **统一调度器 (UnifiedMusicManager / MusicSourceRouter)**：
   - 统一接口：`List<BiliTrack> searchAndResolve(String keyword, int limit)`
   - 按优先级瀑布式依次尝试：本地 -> BiliMusic -> Navidrome -> 网易云 -> QQ音乐。
   - 保留防盗链代理（`BiliStreamProxy`），当且仅当曲源直链需要特定 Referer 时经过回环代理，普通直链（如 Navidrome、网易云直链）直接透传播放。

### 3. 表情与动作联动
- 开始播放：表情 104（开心笑脸）或 137（调皮），动作提示 `motion_cue: gentle_sway`。
- 播放中：维持节奏动效（`wave_active`）。
- 播放结束 / 停止：表情 102（待机）或 101（眨眼），动作提示 `motion_cue: turn_center`（安全回正）。

### 4. 产物与测试
- 编写完备的脱机单元测试（包含 Navidrome Mock、网易云/QQ 响应 Mock、瀑布降级测试）。
- 执行 `python3 build.py` 打包出签名完整的 APK。
- 在 `/root/work/xiaobai-ai/bili-music/REPORT.md` 中更新完工报告与集成说明。
