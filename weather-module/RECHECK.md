# 多天天气专项复核与交付（2026-11-09 21:50 CST）

## 结论与范围

- 核对了独立 `weather-module`，沿用 Java 生产实现，没有开发 Python 天气替代服务。Python 新脚本仅负责编译 Java 和保存测试证据。
- 修改生产文件仅 `weather-module/src/com/xiaobai/weather/WeatherEngine.java`；补齐取消检查。
- 当前模块定向回归 **48 项全部通过，0 跳过**：23 引擎、8 新增边界、11 服务/客户端边界、6 TLS/API19。耗时 27.001 秒。
- 最终可复用命令执行 **8 个真实数据场景全部通过、4 次真实 HTTPS**。保留请求 URL、原始提供者响应、逐场景请求/结果、起止时间、输入 SHA256。
- 新模块候选已构建，未安装。核心路由接线、机器人 Binder/TLS/发声仍归主代理验收。
- 核心及 module-api 的 24 个被记录 Java/AIDL 文件前后 SHA256 一致。本轮没有 ADB、安装、启动应用或硬件操作。旧 weather.py 原样保留。

## 核对路径

```text
主代理负责：LocalRouter → CoreController/CoreService → WeatherClient
现有端口：WeatherClient → IWeatherModule/IWeatherEvents（签名权限保护）
本轮核验：WeatherService → WeatherEngine → WeatherHttp/WeatherTls
                                      ↘ WeatherCache（私有磁盘）
结果：location + 连续日期 days + speech/face + source/stale/fetched_at_ms
```

`WeatherDates` 属于 module-api，本轮只读探测。主机引擎成功不表示核心自然语言入口已经接通。

## 修复与失败前证据

新增 `WeatherEdgeHarness.java` / `test_weather_edges.py` 共 8 项；修复前实跑 **5 通过、3 失败**，原始失败保留于 `evidence/recheck-20261109-2140/edges-before.json`。

三个失败：

1. 线程已取消，新鲜缓存路径仍返回 `ok=true`。
2. 城市请求开始前已取消，地理编码仍执行 I/O 并写缓存。
3. 地理编码返回时已取消，响应仍提交到地理缓存。

修复：查询入口、地点处理后、新鲜缓存返回前及地理编码 I/O 前后检查中断；缓存提交前检查中断；地点层中断统一返回 `error=cancelled`。未清除调用线程的中断标记。

其余新增对照：预报在途取消、缓存日期覆盖不足触发刷新、返回时区不匹配、地理缓存 14 天精确到期、磁盘读写失败仍返回有效网络预报。最终 8 项全部通过，已计入 48 项，不重复累加。

这是协作式取消检查；网络/DNS 阻塞及任意指令间取消竞态仍取决于平台。原有服务/客户端期限与旧回调过滤继续保留。

## 真实 HTTPS 查询

最终命令运行于 **2026-11-09 21:48:50–21:49:02 Asia/Shanghai**；所有天气来自生产 `WeatherHttp`，没有替换提供者响应。

| 场景 | 日期 | 来源 | HTTP 次数 |
|---|---|---|---:|
| 上海七天首查 | 11-09 至 11-15 | network | 1 |
| 相同七天复查 | 11-09 至 11-15 | cache | 0 |
| 明日起三天 | 11-10 至 11-12 | cache | 0 |
| ISO 日期起两天 | 11-11 至 11-12 | cache | 0 |
| 新引擎重开同一磁盘缓存 | 11-09 至 11-15 | cache | 0 |
| 强制刷新三天 | 11-09 至 11-11 | network | 1 |
| 北京仅城市查询，明日起三天 | 11-10 至 11-12 | network | 2（地理编码+预报） |
| 北京复查 | 11-10 至 11-12 | cache | 0 |

最终上海结构化预报摘录（未取播报整数值）：

| 日期 | 天气 | 最低°C | 最高°C | 降水概率 |
|---|---|---:|---:|---:|
| 2026-11-09 | 毛毛雨 | 8.0 | 14.9 | 79% |
| 2026-11-10 | 阴 | 7.5 | 14.7 | 0% |
| 2026-11-11 | 阴 | 8.6 | 18.2 | 0% |
| 2026-11-12 | 毛毛雨 | 12.3 | 22.1 | 22% |
| 2026-11-13 | 毛毛雨 | 15.5 | 21.3 | 54% |
| 2026-11-14 | 雷雨 | 16.9 | 23.2 | 75% |
| 2026-11-15 | 毛毛雨 | 15.1 | 20.1 | 37% |

上海请求使用显式坐标 `31.23,121.47`；北京地理编码实际返回 `39.9075,116.39723`；均 `Asia/Shanghai`。上海七天 speech 为 257 字符；只证明这一响应未超 512，不代表所有 7 天播报长度及设备 TTS 已验收。

`verification-summary.json` 逐场景核对日期数量、HTTP 次数，并将结果中的最低/最高温、WMO code、降水概率逐日与原始 daily 数组比对，全部一致；北京地点与原始地理编码响应一致。缓存命中保持原 `fetched_at_ms`。数据是 Open-Meteo 查询时的预报，不是现场天气观测。

另保留第一次单场景联网记录 `baseline-live.json` 和首次八场景 `live-evidence.json`；不把重复运行计为新增 8 项场景。

## WeatherDates 待主代理处理（未修改）

只读探针：`tests/WeatherDatesProbe.java`。证据：`evidence/recheck-20261109-2140/date-probe.json`。基准为 `2026-11-09 08:00 Asia/Shanghai`（星期一）。

| 输入 | 实际 offset/days | 建议合同 |
|---|---|---|
| 下周天气 | 13 / 1 | 下周整体语义 7 / 7，或明确提示选星期；避免默认为周日 |
| 未来一周天气 | 6 / 7 | 0 / 7 |
| 未来二十一天天气 | 0 / 1 | 超单次 7 天，显式范围错误 |
| 明天到后天天气 | 2 / 1 | 1 / 2，或明确提示区间暂未支持 |
| 下个月天气 | 0 / 1 | 明确提示超当前解析/预报范围 |

4 个通过对照：`未来17天天气`、`未来100天天气` 为范围错误；`下周日天气` 为 13/1；`下周末天气` 为 12/2。

定位：WeatherDates 第 61 行星期正则将 `周天气` 的“天”识别为星期日，覆盖既有 offset；天数正则仅取单个中文数词导致“二十一天”后缀成为“一天”；多个相对日期由 contains 优先级决定；未知日期词默认当天。上述探针是已知问题记录，不属于 48 项通过测试，也没有将这些缺陷标为通过。

**candidate-3 仍包含上述未修复 WeatherDates。核心接线时应先落实日期合同，避免直接透传任意天气自然语言。**

## 候选产物

初始 candidate-2 的 12 个构建输入与复核开始的源码完全一致；APK SHA256 与原交接一致。修复后保留旧包，并新建：

- 路径：`releases/weather-20261109-recheck-candidate-3/xiaobai-weather.apk`
- SHA256：`58ec9700b7027e90fc4f4c8acad4434299eb0af203e2f956b51cd7ad45157061`
- 大小 33109 bytes；包名 `com.xiaobai.weather`；versionCode 1。
- min API19、DEX035；v1 签名和 zipalign 实跑通过；保留相同签名。
- `build-receipt.json`、`signature-verification.txt`、`apk-badging.txt`、`input-snapshot/` 位于候选目录。
- 精确输入与最终源码一致；安装状态 `false`。不是核心集成包，未覆盖任何旧 APK。

## 证据入口

统一目录：`weather-module/evidence/recheck-20261109-2140/`。

- `candidate-2-check.json`：原候选哈希、12 个输入逐项对照。
- `before/`、`before-hashes.json`、`source-diff.patch`：修复前副本与生产差异。
- `edges-before.json`：3 项修复前失败。
- `weather-tests-final.json`：48 项逐测试名、命令、起止时间、退出码。
- `live-cli/run.json`：最终真实查询命令、Java 进程输出、输入哈希和未变更校验。
- `live-cli/live/http-01..04-{url.txt,response.json,timing.txt}`：4 次真实 HTTPS 原始材料。
- `live-cli/live/01..08-*.json`：8 场景请求、结果和 HTTP 计数。
- `date-probe.json`：9 个只读日期探针。
- `weather-build-final.json`：新候选构建退出码及回执。
- `protected-before.json` / `protected-after.json`：24 文件边界指纹。
- `verification-summary.json`：计数、原始数据比对和候选一致性汇总。

## 复跑

在仓库根目录执行；输出目录必须不存在：

```sh
python3 -m unittest discover -s weather-module/tests -v
python3 weather-module/tests/live_evidence.py --output weather-module/evidence/next-live-run
python3 weather-module/build.py --output releases/weather-next-candidate
```

原 `tests/live_host.py` 保留；它会覆盖历史固定 `evidence/live-host.json`，建议使用新命令分目录保存证据。

最终仍待验：主代理核心接线、WeatherDates 修复、同名城市消歧、全范围播报长度/分句策略、机器人系统时钟/TLS/真实跨进程 Binder/扬声器。本轮无机器人成功声明。
