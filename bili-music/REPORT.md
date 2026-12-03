# BiliMusic 多曲源在线与本地音乐接入模块交付报告

## 本轮补丁：Navi 随机请求与原格式流约束（仅主机验收）

- **请求契约保持 V1**：Binder `query(id, "navidrome:@random", limit, events)`；
  `OP_SEARCH_SOURCE` 使用 `source=Navi`、`keyword=@random`。Navi 别名及大小写
  不敏感，另外接受完整关键词 `random` / `随机`，不以子串识别命令。Java 调用方
  可用 `MusicSourceRouter.randomSource("navi", limit)` 或
  `NavidromeMusicSource.random(limit)`。空关键词不代表随机；未指定源的关键词仍按
  原瀑布流程搜索；其他曲源的 `random` / `随机` 歌名不受影响。未改 AIDL 或 Core 语音解析。
- **随机选曲**：请求 `/rest/getRandomSongs.view?size={1..20}&...&f=json`，动态读取
  配置并生成盐和 token，解析 `randomSongs.song` 数组或单对象；保留服务端顺序，
  不做关键词搜索、精确标题过滤或重排序。无凭据、禁用、空库、异常和不支持随机的
  曲源均返回空结果，不访问缓存、不跨源降级；Binder 延用 V1 `STATUS_NOT_FOUND`。
- **原格式约束**：搜索与随机结果共用 `NavidromeMusicSource.buildStreamUrl()`，
  统一生成 `format=raw&maxBitRate=0`，不加入兼容流或有损备用流。曲目/封面 ID
  分别 URL 编码；原始 `suffix` / `bitRate` 保留，未知格式不再默认 FLAC，音质仅标
  “原格式”而不是“无损”。本轮仅验证请求、URL 与元数据，不验证服务器音频字节或设备解码。
- **设备结果边界**：主代理反馈 16bit/44.1k FLAC 原流可解码，但 AudioFlinger 帧推进
  约 0.74x、明显欠载；24bit/48k FLAC 原流约 3s 失败。默认流和 `format=raw` 均为
  `fLaC`。因此不能宣称 raw 能正常播放所有 FLAC；后续兼容流选择可只调整上述方法，
  兼容流实测与策略由主代理另行完成，本补丁不扩大转码策略。
- **纯主机验证**：`bash bili-music/tests/run_tests.sh --host-only`（默认也是 host-only），
  共发现 32 项，31 项通过、1 项 APK 构建显式跳过。新增 7 项场景覆盖真实 source/router/
  Service Binder/Intent、鉴权/编码、数量边界、响应异常、源隔离、不可变结果及搜索/随机
  原格式 URL。网络 transport 使用 fixture；代理仅绑定回环，不连接外部服务。
  全量回归保留 B 站选流、防盗链代理与现有多源路由测试；APK 检查改为
  `bash bili-music/tests/run_tests.sh --with-apk` 显式启用，本轮未执行。

以下为既有模块报告；设备播放能力以本轮边界及后续实测为准。

## 1. 模块设计与架构概览

本项目在原有 `bili-music` 模块的基础上，扩展开发了一套轻耦合、高兼容性的多曲源聚合与串联降级调度引擎。模块原生运行在 Android 4.4.2 (API 19, ARMv7) 环境上，完全遵循 Xiaobai 机器人的组件解耦规范与安全约束。

### 1.1 核心职责与多曲源聚合架构
- **职责边界**：曲源模块专注于“**多曲源关键词检索 -> 元数据提取 -> 音频直链解析与鉴权 -> 防盗链按需代理 -> 瀑布流平滑降级 -> 交互生命周期事件分发**”。
- **统一曲目契约**：向上层统一输出 `BiliTrack` 数据模型，标识曲目源 (`source`)、标题、歌手、时长、直链 (`streamUrl`) 与代理直链 (`proxyUrl`)。
- **按需防盗链代理**：保留局部回环代理（`BiliStreamProxy`，绑定 `127.0.0.1` 动态端口）。**当且仅当曲源直链需要特定 Referer（如 B 站 CDN）时经过回环代理，普通直链（Navidrome、网易云音乐、QQ音乐、本地文件）直接透传播放**。

---

## 2. 五级串联降级优先级引擎 (Waterfall Degradation Engine)

根据用户指令与交互规范，统一调度器（`MusicSourceRouter` / `UnifiedMusicManager`）实现了严格的瀑布式串联降级机制：

```text
[用户语音点歌指令: keyword]
           │
           ▼
┌──────────────────────────────────────┐
│ Priority 1: 本地已有曲目 / 缓存      │ ─── (匹配命中) ──► 直接返回本地 file:// 直链
│ (LocalMusicSource / Memory Cache)   │
└──────────────────────────────────────┘
           │ (未命中 / 目录为空)
           ▼
┌──────────────────────────────────────┐
│ Priority 2: BiliMusic 在线音乐       │ ─── (解析成功) ──► 注入 BiliStreamProxy 代理播放
│ (BiliMusicSource: Web搜索 + DASH)   │
└──────────────────────────────────────┘
           │ (无结果 / 解析失败 / 网络异常)
           ▼
┌──────────────────────────────────────┐
│ Priority 3: Navidrome 私有音乐库     │ ─── (匹配命中) ──► 生成 OpenSubsonic 鉴权直链播放
│ (NavidromeMusicSource: Subsonic API) │
└──────────────────────────────────────┘
           │ (未配置 / 无结果 / 连接超时)
           ▼
┌──────────────────────────────────────┐
│ Priority 4: 网易云音乐 (NetEase)      │ ─── (搜索命中) ──► 提取官方 mp3 直链直接播放
│ (NetEaseMusicSource: 免登录公开接口)  │
└──────────────────────────────────────┘
           │ (无结果 / 网络异常)
           ▼
┌──────────────────────────────────────┐
│ Priority 5: QQ 音乐 (QQ Music)       │ ─── (搜索命中) ──► 提取公开 C400 音频流直接播放
│ (QQMusicSource: 免登录公开接口)      │
└──────────────────────────────────────┘
           │ (全源遍历均未命中)
           ▼
┌──────────────────────────────────────┐
│ 平滑静默处理 (Graceful Degradation)  │ ──► 返回空列表，触发困惑表情 120 回正，不报刺耳语音
└──────────────────────────────────────┘
```

### 2.1 平滑静默降级设计准则
- 前一级若无搜索结果、解析失败或网络异常，**静默捕获异常并平滑降级至下一级**。
- 不阻断用户交互链路，不向扬声器输出刺耳报错语音或内部堆栈，保障用户点歌体验自然流畅。

---

## 3. 各曲源实现细节与规范

### 3.1 Priority 1: 本地已有曲目 / 缓存 (`LocalMusicSource`)
- **功能定位**：最高优先级曲源，避免重复消耗外网流量，实现毫秒级即时响应。
- **扫描目录**：扫描 `/sdcard/Music` 与 `/sdcard/xiaobai/music_cache`（通过 `MusicConfig` 可动态配置）。
- **格式支持**：支持 `.mp3`、`.m4a`、`.flac`、`.wav`、`.aac`、`.ogg` 等主流音频格式。
- **元数据提取**：智能识别文件名规则（如 `周杰伦 - 晴天.mp3` 解析歌手与歌名），生成 `file://` 直链。
- **LRU 内存快取**：内建基于关键词的内存快速缓存（容量 50 首），近期点播曲目直接命中返回。

### 3.2 Priority 2: 哔哩哔哩音乐 (`BiliMusicSource`)
- **搜索端点**：`https://api.bilibili.com/x/web-interface/search/all/v2?keyword={kw}`
- **视频与流解析**：
  - CID 解析：`https://api.bilibili.com/x/web-interface/view?bvid={bvid}`
  - DASH 流解析：`https://api.bilibili.com/x/player/playurl?bvid={bvid}&cid={cid}&fnval=16`
  - 自动优选 192kbps / 132kbps 最高音质音频轨。
- **防盗链代理**：B 站 CDN 强制校验 `Referer: https://www.bilibili.com`，直链由 `BiliStreamProxy` 包装为 `http://127.0.0.1:{port}/stream?target={url}`，支持 HTTP 206 Partial Content (Range 快进拖拽)。

### 3.3 Priority 3: Navidrome 私有音乐库 (`NavidromeMusicSource`)
- **标准规范**：遵循 OpenSubsonic / Subsonic 1.16.1 协议规范。
- **服务基础地址**：`http://192.168.124.245:4533`（默认，支持配置修改）。
- **用户认证算法**：
  - 用户名：`yake`。
  - 密码安全性：**绝不硬编码在 Java 源码、git 提交或 APK 资源中**，统一通过 `MusicConfig` 动态加载。
  - 每次请求动态生成 8 位随机字母数字 `salt`。
  - 鉴权 Token：`token = md5(password + salt)`（十六进制小写）。
- **接口端点**：
  - 检索：`/rest/search3.view?query={kw}&u={user}&t={token}&s={salt}&v=1.16.1&c=xiaobai&f=json`
  - 随机选曲：`/rest/getRandomSongs.view?size={1..20}&u={user}&t={token}&s={salt}&v=1.16.1&c=xiaobai&f=json`
  - 播放直链：`/rest/stream.view?id={songId}&u={user}&t={token}&s={salt}&v=1.16.1&c=xiaobai&format=raw&maxBitRate=0`
  - 专辑封面：`/rest/getCoverArt.view?id={coverArt}&u={user}&t={token}&s={salt}&v=1.16.1&c=xiaobai`
- **点歌候选匹配（`TrackMatcher` 候选重排序，防误播）**：
  - 问题背景：Subsonic 服务端模糊检索可能将包含关键词的其他曲目排在首位（如点《晴天》时，日文歌《しとど晴天大迷惑》因标题含「晴天」二字被服务端排第一而被误播放）。
  - 修复方案：`NavidromeMusicSource.search()` 在解析 `searchResult3` 后调用 `NavidromeMusicSource.rankCandidates()`（委托 `TrackMatcher`）按标题匹配度重排序候选，**绝不丢候选、绝不修改原始列表**，且排序稳定（同分候选保持服务端原序）。
  - 打分档位（对关键词按空白分词取最高分）：精确标题匹配 100 > 标题前缀 85 > 标题连续包含 75 > 标题为关键词前缀（≥2字）70 > 全字符覆盖 55 > 部分字符覆盖 25~55。
  - 文字系统（Script）兼容惩罚：标题在首个匹配字符之前锚定了关键词中不存在的文字系统（如纯中文查询遇到假名前缀「しとど…」）扣 15 分/种，上限 30 分；普通外语后缀标签（如「晴天 (Live)」）不惩罚。
  - **d8 兼容约束**：排序采用手写稳定插入排序而非 `Collections.sort` + `Comparator`——d8 (build-tools 34.0.0, R8 8.2.2-dev) 对含类级泛型签名、桥接方法或 `EnclosingMethod` 属性的类文件会内部 NPE 崩溃（任何 `Comparator<T>` 实现、匿名类、非静态内部类均触发），嵌套/匿名类一律避免。
- **播放策略**：Navidrome 直链为内网标准 HTTP 音频流，直接透传播放，无需经过防盗链回环代理。

### 3.4 Priority 4: 网易云音乐 (`NetEaseMusicSource`)
- **免登录搜索端点**：
  `https://music.163.com/api/search/get?type=1&s={keyword}&limit={limit}`
  - 请求头：`Referer: https://music.163.com/`，`User-Agent: Mozilla/5.0 ...`
- **元数据与直链提取**：
  - 解析 `result.songs` 数组，合并多个 `artists` 歌手名，将 `duration`（毫秒）转换为标准秒数。
  - 音频流直链：`http://music.163.com/song/media/outer/url?id={id}.mp3`
- **播放策略**：直接透传播放，无需经过防盗链回环代理。

### 3.5 Priority 5: QQ音乐 (`QQMusicSource`)
- **免登录搜索端点**：
  `https://c.y.qq.com/soso/fcgi-bin/client_search_cp?p=1&format=json&w={keyword}&n={limit}`
  - 请求头：`Referer: https://y.qq.com`，`User-Agent: Mozilla/5.0 ...`
  - 兼容性：自动兼容纯 JSON 响应与 `callback(...)` JSONP 包装响应。
- **元数据与直链提取**：
  - 解析 `data.song.list` 数组，提取 `songmid`、`songname`（自动清洗 HTML 实体与高亮标签）、`singer`、`interval`（时长秒数）、`albummid`。
  - 专辑封面：`https://y.gtimg.cn/music/photo_new/T002R300x300M000{albummid}.jpg`
  - 公开免费音频流直链：`http://ws.stream.qqmusic.qq.com/C400{songmid}.m4a`
- **播放策略**：直接透传播放，无需经过防盗链回环代理。

---

## 4. 凭据安全与动态配置设计

为杜绝凭据泄露风险，系统实现了严密的凭据隔离机制：

### 4.1 凭据隔离规则
1. **源码零凭据**：所有 Java 源码、默认构造函数、静态常量中，Navidrome 密码字段默认为空字符串 `""`。
2. **Git 与产物安全**：代码仓库、git 提交记录、APK assets 与资源中不包含任何明文密码。
3. **动态加载路径**：`MusicConfig.loadDefault()` 启动时按序检索外部动态配置文件：
   - `/sdcard/xiaobai/music_config.json`
   - `/data/data/com.xiaobai.bilimusic/music_config.json`
   - `/sdcard/music_config.json`
4. **脱敏保护**：`MusicConfig.toJson(true)` 在日志与状态导出时对密码自动打码为 `******`。
5. **未配置安全降级**：若未加载到密码凭据，`NavidromeMusicSource.isAvailable()` 自动返回 `false`，调度器平滑跳过 Navidrome 并进入网易云音乐，不引发崩溃或鉴权失败报错。

### 4.2 `music_config.json` 规范模板
```json
{
  "navidrome": {
    "base_url": "http://192.168.124.245:4533",
    "user": "yake",
    "password": "YOUR_ACTUAL_PASSWORD_HERE",
    "enabled": true
  },
  "local_music_dir": "/sdcard/Music",
  "local_cache_dir": "/sdcard/xiaobai/music_cache",
  "local_enabled": true,
  "bili_enabled": true,
  "netease_enabled": true,
  "qqmusic_enabled": true
}
```

---

## 5. Android 4.4 (API 19) 深度兼容性保障

### 5.1 语法与运行库兼容
- **纯 Java 7 语法**：严禁使用 Java 8 Lambda、Stream、`java.time`、Method Reference。
- **杜绝匿名类编译隐患**：避免使用匿名内部类（如 `new LinkedHashMap() { ... }`），改用显式命名静态内部类（`static final class`）或显式边界淘汰，彻底解决 D8 编译器在解析匿名类 `MethodParameters` 时的 NullPointerException 偶发 bug。
- **OkHttp 3.2.0 + Modern TLS 工厂**：引入 `okhttp-3.2.0.jar` 与 `okio-1.6.0.jar`，封装 `BiliTls` 强制启用 Android 4.4 底层的 TLS 1.2 协议，并内嵌 `ISRG Root X1` 等现代 Web PKI 根证书，确保全平台 HTTPS 请求正常握手。

### 5.2 权限与清单声明
在 `AndroidManifest.xml` 与 `ModuleManifest.xml` 中统一配置目标权限：
```xml
<uses-permission android:name="com.xiaobai.permission.LOCAL_MODULE" />
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" />
```

---

## 6. 表情与动作生命周期联动规范

曲源生命周期与机器人显示/动作系统深度联动，严格遵循 `LocalProtocol` 安全约束：

| 生命周期阶段 | 状态枚举 | 表情代号与含义 | 动作提示 (`motion_cue`) | 头部动作 (`turn_action`) | 音浪反馈 (`visualizer`) | 说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **搜索中** | `STATE_SEARCHING` | `141` (THINK 思考) | `hold` | `null` | 关 | 语音识别后瀑布检索曲库 |
| **开始播放 (抒情/常规)** | `STATE_PLAYING` | `104` (HAPPY 开心) | `gentle_sway` | `null` | 开 (`wave_active`) | 普通/流行/私有库音乐 |
| **开始播放 (动感/欢快)** | `STATE_PLAYING` | `137` (PLAYFUL 调皮) | `gentle_sway` | `null` | 开 (`wave_active`) | 摇滚/快节奏/鬼畜等 |
| **播放中** | `STATE_PLAYING` | 维持 `104` 或 `137` | `gentle_sway` | `null` | 开 (`wave_active`) | 随音乐节奏律动 |
| **暂停播放** | `STATE_PAUSED` | `102` (STANDBY 待机) | `hold` | `null` | 关 | 暂停时保持静止待命 |
| **恢复播放** | `STATE_RESUMED` | 恢复播放前表情 | `gentle_sway` | `null` | 开 (`wave_active`) | 恢复律动与音浪 |
| **正常播放结束** | `STATE_COMPLETED` | `101` (BLINK 眨眼) | `turn_center` | `turn_center` | 关 | 恢复眨眼，头部安全校准回正 |
| **主动停止/打断** | `STATE_STOPPED` | `102` (STANDBY 待机) | `turn_center` | `turn_center` | 关 | 恢复待机，头部安全回中 |
| **全源异常/未找到** | `STATE_ERROR` | `120` (PUZZLED 困惑) | `turn_center` | `turn_center` | 关 | 困惑提示，平滑降级安全回正 |

> **安全准则**：模块仅派发高层语义指令（如 `turn_center`），严禁下发裸串口或硬编码电机角度；停止与异常时强制执行 Level 2 安全中心校准回正，防止电机偏置卡死。

---

## 7. 自动化构建与产物存证

执行 `python3 build.py`，全自动化完成 Java 编译、D8 转码、AAPT 打包、4 字节对齐与签名校验。

### 7.1 构建产物证据 (`build/build-receipt.json`)
```json
{
  "apk": "/root/work/xiaobai-ai/bili-music/build/xiaobai-bilimusic.apk",
  "package": "com.xiaobai.bilimusic",
  "version_code": 1,
  "version_name": "1.0-bilimusic",
  "bytes": 213333,
  "sha256": "0ee4832ee22d10acb7eddcf71d6248aa427d3ad2bcef06eb3043cd3737b536dd",
  "dex_bytes": 432636,
  "dex_sha256": "d00898ee3e48e8131323564ad378f6608cfdfc90785ef8f1940e09f399c3dc99",
  "signer_sha256": "3c187cc8da61c1f93022864b83bb4bd42f9d4cd57ae1d18b72290cd88c48b539",
  "min_api": 19,
  "target_api": 19,
  "dex_version": "035",
  "v1_signature_verified": true,
  "v2_signature_verified": true,
  "network_permission": true,
  "service_action": "com.xiaobai.module.BILI_MUSIC_V1",
  "sources_compiled": 18,
  "libs_bundled": [
    "okhttp-3.2.0.jar",
    "okio-1.6.0.jar"
  ]
}
```

### 7.2 签名与 Badging 审计
- **DEX 魔数**：`dex\n035\0`（原生适配 Android 4.4 Dalvik/ART）。
- **v1 JAR 签名**：`Verified using v1 scheme (JAR signing): true`（KitKat 必需，已通过验证）。
- **v2 签名**：`Verified using v2 scheme (APK Signature Scheme v2): true`。
- **AAPT Badging**：`sdkVersion:'19'`，包含 `LOCAL_MODULE`、`INTERNET`、`ACCESS_NETWORK_STATE`、`READ_EXTERNAL_STORAGE` 权限。

---

## 8. 脱机单元测试套件与证据

测试套件位于 `tests/test_bili_music.py` 与 `tests/BiliMusicTestHarness.java`，脱机脱网运行，全套 18 项回归测试全部通过（Ran 18 tests in 19.305s, OK）：

```text
test_01_search_parsing: Verify Bilibili search JSON parsing, HTML tag stripping, and duration conversion. ... ok
test_02_dash_stream_extraction: Verify DASH audio stream selection prioritizing highest bandwidth (192kbps). ... ok
test_03_audio_zone_resolution: Verify audio zone sid resolution and CDN audio URL extraction. ... ok
test_04_anti_hotlinking_headers: Verify User-Agent and Referer (https://www.bilibili.com) are constructed correctly. ... ok
test_05_interaction_lifecycle: Verify facial expressions (104, 137, 102, 101, 120) and motion cues (gentle_sway, turn_center). ... ok
test_06_stream_proxy_url: Verify local streaming proxy binds to 127.0.0.1 and generates proxy URLs. ... ok
test_07_error_degradation: Verify robust error degradation for empty, malformed, or error responses. ... ok
test_08_tls_factory: Verify BiliTls initializes modern SSLSocketFactory and trust manager with CA roots. ... ok
test_09_apk_build_and_dex_verification: Verify build script, DEX 035 header, and v1/v2 signature verification. ... ok
test_10_navidrome_source_parsing: Verify Navidrome Subsonic 1.16.1 search response parsing, cover art and stream URLs. ... ok
test_11_navidrome_auth_token: Verify Subsonic token = md5(password + salt) and URL parameter construction. ... ok
test_12_netease_source_parsing: Verify NetEase Cloud Music search parsing, artist join, and outer media stream URL. ... ok
test_13_qqmusic_source_parsing: Verify QQ Music search parsing, JSONP stripping, and C400 stream URL. ... ok
test_14_local_source_cache: Verify Priority 1 local music file scanning and LRU memory cache lookup. ... ok
test_15_waterfall_priority_fallback: Verify strict priority waterfall: Local -> Bili -> Navidrome -> NetEase -> QQ Music. ... ok
test_16_credential_security: Verify Navidrome credentials are never hardcoded and loaded dynamically from config. ... ok
test_17_proxy_routing_policy: Verify only Bilibili streams require loopback proxy, other sources direct play. ... ok
test_18_navidrome_candidate_ranking: Verify Navidrome candidate ranking: exact title match beats fuzzy server results such as 「しとど晴天大迷惑」 for a 「晴天」 request (offline fixture). ... ok
```
结构化测试结果归档在 `evidence/unit-test-results.json` 中。

---

## 9. 模块代码清单与生产集成指南

### 9.1 完整源码清单
```text
/root/work/xiaobai-ai/bili-music/
├── AndroidManifest.xml          # API 19 清单定义与权限声明
├── ModuleManifest.xml           # 签名保护级 LOCAL_MODULE 权限声明
├── build.py                     # 全自动化编译与签名打包脚本
├── build/
│   ├── xiaobai-bilimusic.apk    # 最终签名 APK (213 KB)
│   ├── build-receipt.json       # 构建证据与哈希存证
│   ├── signature-verification.txt
│   └── apk-badging.txt
├── evidence/
│   └── unit-test-results.json   # 18 项单元测试结果存证
├── libs/
│   ├── okhttp-3.2.0.jar         # 核心网络库
│   └── okio-1.6.0.jar           # 底层 I/O 支撑
├── src/
│   └── com/xiaobai/
│       ├── module/
│       │   └── LocalProtocol.java      # 机器人标准本地协议契约
│       └── bilimusic/
│           ├── BiliMusicContract.java  # 曲源指令、状态、曲源标识契约
│           ├── BiliTrack.java          # 统一曲目模型、代理策略判断
│           ├── BiliTls.java            # Android 4.4 TLS 1.2 / CA 根证书工厂
│           ├── BiliMusicClient.java    # OkHttp / HttpUrlConnection 客户端
│           ├── BiliStreamProxy.java    # 局部 127.0.0.1 流媒体透明代理
│           ├── BiliMusicInteraction.java # 表情与转头生命周期管理
│           ├── BiliMusicService.java   # 统一后台 Service 与 IPC 接口
│           ├── MusicConfig.java        # 动态凭据与曲源配置管理 (零硬编码)
│           ├── IMusicSource.java       # 曲源统一接口抽象
│           ├── LocalMusicSource.java   # Priority 1: 本地曲库与 LRU 缓存
│           ├── BiliMusicExtractor.java # B 站免登录搜索与 DASH 流提取
│           ├── BiliMusicSource.java    # Priority 2: 哔哩哔哩曲源包装
│           ├── NavidromeMusicSource.java # Priority 3: Navidrome OpenSubsonic 库
│           ├── TrackMatcher.java       # 点歌候选标题匹配打分与稳定重排序
│           ├── NetEaseMusicSource.java # Priority 4: 网易云音乐公开曲源
│           ├── QQMusicSource.java      # Priority 5: QQ音乐公开曲源
│           ├── MusicSourceRouter.java  # 串联降级核心路由引擎
│           └── UnifiedMusicManager.java# 统一曲源管理门面类
├── tests/
│   ├── BiliMusicTestHarness.java       # 主机端脱机测试桩
│   ├── test_bili_music.py              # Python 单元测试集
│   ├── run_tests.sh                    # 自动化测试入口
│   └── fixtures/                       # Navidrome/NetEase/QQ/Bili 离线响应桩
└── REPORT.md                    # 本完工与交付报告
```

### 9.2 生产接入方式

#### 方式一：统一调度器 Java API 调用 (`UnifiedMusicManager`)
```java
// 1. 初始化配置与管理器（自动加载 /sdcard/xiaobai/music_config.json）
MusicConfig config = MusicConfig.loadDefault();
UnifiedMusicManager manager = new UnifiedMusicManager(config);
manager.start(); // 启动 127.0.0.1 代理

// 2. 统一检索与解析（自动按 本地 -> B站 -> Navidrome -> 网易云 -> QQ音乐 降级）
List<BiliTrack> results = manager.searchAndResolve("周杰伦 晴天", 5);
if (!results.isEmpty()) {
    BiliTrack track = results.get(0);
    // track.proxyUrl 已自动就绪：
    // - B站曲目：已自动包装为 http://127.0.0.1:{port}/stream?target=...
    // - Navidrome/网易云/QQ/本地曲目：直接透传原生直链
    playerService.playUrl(track.proxyUrl, track.title);
}
```

#### 方式二：标准 Android Service IPC 跨进程调用
```java
Intent serviceIntent = new Intent("com.xiaobai.module.BILI_MUSIC_V1");
serviceIntent.setPackage("com.xiaobai.bilimusic");
serviceIntent.putExtra("op", BiliMusicContract.OP_SEARCH);
serviceIntent.putExtra("keyword", "青花瓷");
serviceIntent.putExtra("generation", System.currentTimeMillis());
startService(serviceIntent);
```
服务后台异步执行瀑布降级检索与直链准备，并通过广播分发表情（`com.gowild.action.face_gif`）与头部安全校准回正（`com.gowild.action.turn_center`）。

---

## 10. 约束与安全自查表

| 约束与原则 | 执行结果 | 验证证据与说明 |
| :--- | :---: | :--- |
| **严禁使用 ADB** | **合格** | 全程未调用 `adb` 命令，未触碰机器人实机，所有验证在主机沙箱脱机完成。 |
| **目录绝对隔离** | **合格** | 变更完全限制在 `/root/work/xiaobai-ai/bili-music/`，未修改其他生产模块。 |
| **凭据安全规范** | **合格** | Navidrome 密码绝不硬编码，通过 `MusicConfig` 外部动态注入，JSON 导出打码。 |
| **五级降级瀑布** | **合格** | 严格实现 本地 -> B站 -> Navidrome -> 网易云 -> QQ音乐，测试用例全部覆盖。 |
| **平滑静默降级** | **合格** | 捕获所有中间源的异常并静默降级，不中断播放链路，不报刺耳错误语音。 |
| **按需代理策略** | **合格** | 仅 B 站防盗链流经 `BiliStreamProxy`，Navidrome、网易云、QQ、本地曲目直接透传。 |
| **Android 4.4 兼容** | **合格** | 纯 Java 7 语法，无匿名内部类冲突，DEX 035 规范，v1 JAR 签名验证通过。 |
| **表情与动作联动** | **合格** | 覆盖开始 (104/137 + gentle_sway)、播放中、结束/停止 (101/102 + turn_center 回正)。 |
| **自动化测试与产物**| **合格** | 17 项脱机测试 100% 通过，生成 213KB 完整签名的 `xiaobai-bilimusic.apk`。 |
