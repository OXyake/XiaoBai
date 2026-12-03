# 天气核心接线交付（源码冻结）

## 交付范围

本次修改生产文件：
- `offline-core/src/com/xiaobai/core/Decision.java`
- `offline-core/src/com/xiaobai/core/LocalRouter.java`
- `offline-core/src/com/xiaobai/core/CoreController.java`
- `offline-core/src/com/xiaobai/core/CoreService.java`

新增主机测试：
- `offline-core/tests/test_weather_integration.py`
- `offline-core/tests/WeatherIntegrationHarness.java`

天气 provider、WeatherClient、音频/硬件实现、生命周期夹具及 DeviceAcceptance 的并行变更保留。核心通过现有独立 WEATHER_V1 Binder 契约请求，网络仍仅由天气模块持有，核心未增加网络权限。

## 最小完整链路

`Decoded / text → LocalRouter(weather_query) → CoreController generation → CoreService.queryWeather → WeatherClient → WeatherEvents → controller.weatherResult → SPEAK → STARTED / COMPLETED`。

- CoreService 启用天气路由；独立 LocalRouter 使用者默认继续原有缓存模式。
- 首次查询按需绑定，连接完成后仅发送最新等待请求。绑定期限5秒，查询期限30秒。
- 等待不占用 outputPending、不伪装 media，不持续屏蔽麦克风。等待期间会话门控单独放行，20秒后无唤醒“停止”和新指令仍生效。
- 停止、新场景、休眠、监听关闭、音频断连及销毁取消天气；旧 callback 在客户端和控制器两层过滤。
- 成功 speech 完整分段，每段至多512个 UTF-16 字符，优先句号断句、保留代理对；每段新 generation，重复终止事件不推进队列。
- 天气业务错误和连接失败有天气专用播报；音频失败仍走现有单次声音错误提示，不循环。
- `播播放` 仅作为音乐动作前缀分支兼容；天气语法层仅处理日期紧邻天气名词时多出的一个“天”。原标题不做全局替换，不引入歌名硬映射。

## 真机状态断言（required statuses）

Log tag 为 `XiaobaiCore`，每条经 `status()` 输出 `STATE=`；Observer 同样接收状态，但后续音频状态会覆盖 UI，所以事实检查宜读取完整日志序列。

成功唯一事实前缀：

```
STATE=天气结果 source=network dates=2026-11-10,2026-11-11 stale=false generation=12 speech=...
```

字段顺序固定：
- `source`: `network` / `cache` / `stale_cache`
- `dates`: provider 实际返回的所有日期，逗号分隔，`YYYY-MM-DD`
- `stale`: `true` / `false`，与 stale_cache 一致
- `generation`: 本次查询 generation；第二段起音频 generation 会递增
- `speech`: 完整返回播报，包含天气事实和 provider 缓存说明

其他状态：

```
STATE=天气查询 generation=<n> city=<城市> request=<JSON>
STATE=天气失败 generation=<n> reason=<原因码>
STATE=天气取消 generation=<旧请求n>
STATE=天气播报 <完整播报文本>
```

`天气播报` 也用于失败解释，不单独证明预报成功。`播放完成` 只证明音频终止，应结合成功事实行检查城市、温度、实际日期及 source；被取消 generation 后不应出现对应天气结果。

## 位置配置与输入

输入示例：`上海明天天气`、`北京下周一天气`、`上海未来七天天气怎么样`、`上海明天起未来三天天气`。

省略城市时使用应用私有 `core` SharedPreferences：
- `weather_city`：字符串，必须明确设置；空值播报“请告诉我城市，例如上海明天天气。”
- `weather_timezone`：字符串，默认 `Asia/Shanghai`
- `weather_latitude` / `weather_longitude`：可选、成对的十进制字符串；校验范围和有限值

显式城市覆盖配置地点，不沿用配置坐标。显式中文城市日期解析使用 Asia/Shanghai；跨时区地点请由部署配置准确坐标/时区。无自动定位、无电脑 IP 定位、无历史缓存地点冒充设备位置。裸句“未来七天天天气怎么样”真机验收前需设置明确 weather_city；否则正确结果是询问城市。

## 主机验证

新增天气接入 **27项**，真实生产 CoreService、CoreController、LocalRouter、WeatherClient 执行；Android/AIDL 与音频边界为可控 doubles。覆盖：日期/地点、真实 JNI 文本、标题负控、绑定/查询超时、断连、替换/停止/销毁、迟到回调、错误反馈、stale 与七天完整分段。

最后全套含 APK 开关运行：

```
python tools/run_host_regression.py --output releases/weather-integration-host-final --suites main offline-core module-api weather --apk
```

四个 unittest 子进程均退出0，无跳过：main 286、offline-core 64、module-api 9、weather 48，合计407。源码指纹前后一致。

**汇总器标记差异**：`results.json` 的 `all_passed=false`，原因是 main.log 的 `test_real_busybox_httpd_serves_only_limited_json_cgi` 输出中插入 ResourceWarning，`ok` 在下一行，行内正则漏记1项。原始日志83–85行保留成功结果，main inventory 为285，实际 unittest `Ran 286 / OK`。不覆盖原始回执；交由主代理修正汇总器后重跑或复核。

前一轮主套件缺少 Python websocket；当前执行环境已安装 `websocket-client==1.9.2` 后复验通过。开发过程中保存了第一次天气负控失败（过量重复“天”），修复后全套通过。

本次未执行设备安装/启动/麦克风实测。核心源码现已冻结，由主代理构建最终 APK 并衔接 DeviceAcceptance；主机 doubles 不替代设备 Binder、JNI、真实音频和网络验收。
