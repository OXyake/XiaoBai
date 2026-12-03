# 在线儿童故事与指定曲源搜索修复

## 修复范围

实际生产链路为 `LocalRouter -> CoreController -> MusicClient (V1 Binder) -> BiliMusicService -> MusicSourceRouter -> owned player`。未改动旧主机 `brain.py`，未新增第二套语音路由器。

- 本地故事保持原文件映射及轮播；新增“儿童故事”“本地/离线故事”等表达。
- 新增 `story_query`：未知故事保留故事名并附加“儿童故事”检索语境，不再误入歌曲或仅提示本地缺失。显式“在线/网上/联网”跳过本地；普通泛故事请求仍本地优先。
- 指定 Navi/Navidrome、Bili/B站/哔哩哔哩、网易云/网易云音乐/NetEase 时，只查指定源；无结果、禁用、异常、解析为空都不悄悄换源。
- “在线”可与指定在线曲源组合；相互冲突的曲源/本地在线限定返回澄清提示。
- 只在命令边界识别曲源，保留标题大小写，避免破坏 `Navi主题曲`、`Never Gonna Give You Up`、`童话镇`、`神话情话`。
- 未指定曲源仍维持 Local -> Bili -> Navidrome -> NetEase -> QQ 瀑布。
- `searchSource` 补上可用性和首项播放地址校验；复制结果列表后再替换，支持不可变结果列表。
- 实现此前仅声明的 `OP_SEARCH_SOURCE`，使用 `source` extra。
- 在线故事复用已有异步请求 generation、取消及播放器 STARTED 确认，不将搜索成功当作播放成功。

## V1 兼容传输

Binder 方法签名不变，keyword 支持已知前缀：

- `navidrome:晴天`、`bilibili:晴天`、`netease:晴天`：指定源。
- `online:儿童故事`：排除 Local 后执行原在线瀑布。
- 无前缀：原默认搜索。

`MusicClient` 长度上限从 64 调整到 96，容纳曲源前缀和故事检索后缀。核心与曲源 APK 需配套更新；旧 provider 不会理解新前缀。

## 验证矩阵

| 指令 | 预期 |
| --- | --- |
| 讲个儿童故事 | 本地故事轮播 |
| 播放本地小红帽 | 本地 `story_xiaohongmao.mp3` |
| 讲个在线儿童故事 | `story_query`，在线检索 `儿童故事` |
| 我想听网上的小红帽故事 | 跳过本地，检索 `小红帽 儿童故事` |
| 我想听白雪公主的故事 | 未知故事在线检索，保留儿童故事语境 |
| 用Navi搜晴天 | 仅 Navidrome，关键词 `晴天` |
| B站放晴天 | 仅 Bili；播放地址为回环代理 |
| 用网易云音乐搜晴天 | 仅网易云；播放地址直接透传 |
| 用网易云播放在线儿童故事 | 仅网易云检索 `儿童故事` |
| 停止后收到旧故事结果 | 不播放、不朗读旧结果 |

新增用例直接执行生产 LocalRouter/CoreController、MusicClient/CoreService 和 BiliMusicService；网络曲源使用离线桩。覆盖本地/在线故事、源别名、无结果/禁用/异常/空播放地址、不可变列表、默认瀑布、Bili代理及 Navi/网易云直链、待机门控、否定/闲聊边界和旧回调隔离。

## 测试结果

- `offline-core/tests`：286 项，282 通过、4 项 opt-in 构建测试跳过。
- `bili-music/tests`：19 项全部通过，含真实 APK 构建与签名校验。
- `module-api/tests`：58 项，56 通过、2 项 opt-in 构建测试跳过。
- 核心 APK 另行真实构建成功；API19 / ARMv7 / DEX035 / v1 签名，构建快照与本次相关源码哈希一致。
- 曲源 APK 真实构建成功；API19 / DEX035 / v1、v2 签名。
- TDD 初始新增路由测试 6/6 失败，修复后全部通过；日志保留。
- 修改前仓库顶层 `tests` 基线为 365 项，1 failure、10 errors；不将该旧基线计作本次全部通过。最终验证集中于上述三个受影响模块。

复验命令：

```sh
python3 -m unittest discover -s offline-core/tests -v
python3 -m unittest discover -s bili-music/tests -v
python3 -m unittest discover -s module-api/tests -v
```

## 交付物

目录：`releases/story-source-routing-20261110-232401/`

- `core/xiaobai-offline-core.apk`
  - SHA-256: `b802bcff8a0e9aa65528b8f77e39e3177780b8a21323701c16f7c25fc3e0728f`
- `bili/xiaobai-bilimusic.apk`
  - SHA-256: `ac3a93909912e79670317a4d00871374d9af8aa3ad754e1910ec94cc8c4da430`
- `changed-inputs/`：相关源码及测试副本。
- `evidence/summary.json`：测试数量、产物哈希和源码哈希。
- `evidence/*-final.log`、`module-api.log`、`routing-red.log`：验证证据。

本次为主机侧路由、服务链路与构建验收；未安装到设备，未进行在线接口可用性、实机音频播放及麦克风识别实测。
