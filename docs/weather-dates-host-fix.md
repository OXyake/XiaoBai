# WeatherDates 与 LocalRouter 主机修复交付

## 范围

生产修改仅两处：

- `offline-core/src/com/xiaobai/core/LocalRouter.java:51`：`IsHan` 属性类换成字面范围 `[一-鿿]`（U+4E00–U+9FFF），避开已报告的 API19 ICU 属性别名初始化崩溃；文件内该别名剩余 0。
- `module-api/src/com/xiaobai/module/WeatherDates.java`：修复日期片段重叠、整周/区间语义、数词截断、未支持日期默认为当天，以及 Range 整数溢出边界。

未连接设备、未执行 ADB、未安装、未启动设备应用、未操作硬件。未构建或覆盖 APK，未发起公共天气查询。TLS 测试仅使用已有主机环回夹具。历史候选、历史复核证据保持原样。

## 日期合同

以 `2026-11-09 08:00 Asia/Shanghai`（星期一）为基准：

| 输入 | offset / days 或错误 |
|---|---|
| 下周天气 | 7 / 7，下周一至周日 |
| 未来一周天气 | 0 / 7，从当天起七天 |
| 未来二十一天天气 | date_out_of_range |
| 明天到后天天气 | 1 / 2，包含首尾 |
| 下个月天气 | unsupported_date |
| 下周日天气 | 13 / 1 |
| 下周末天气 | 12 / 2 |
| 明天和后天天气 | ambiguous_date |

日期片段只消费一次，星期和 ISO 日期后的“天气”不再成为天数。相对日期保持 `date=null`；显式日期及带显式端点的区间返回绝对起始日。单次最多 7 天，预报窗口 16 天。保留目的地时区和日历运算，覆盖跨年、闰日、午夜和 DST。

这是有限日期语法，不是任意自然语言日期解析器。本月/下个月、中文月日、年份、下下周等超出本次合同的表达报 `unsupported_date`；独立日期列表和冲突范围报 `ambiguous_date`。未扩大核心路由的意图语法。

## 主机验证

新增日期回归先在旧生产源码执行：**91 项，38 通过、53 失败**；原报告的 5 个问题均复现，4 个原对照保持通过。

最终去重计数：**174 项通过、0 失败、0 跳过**。

| 测试入口 | 通过 |
|---|---:|
| weather-module/tests | 146（原有 48 + 新增日期 91 + 请求序列化/错误边界 7） |
| offline-core/tests/test_weather_integration.py | 27 |
| offline-core/tests/test_local_router_regex_compat.py | 1 |

```sh
python3 -m unittest discover -s weather-module/tests -v
python3 -m unittest discover -s offline-core/tests -p test_weather_integration.py -v
python3 -m unittest discover -s offline-core/tests -p test_local_router_regex_compat.py -v
```

新增纯日期测试通过主机 javac `--release 8` 编译真实源码，不引入 Android、网络或生产解析器替身。首次尝试 `-source 7 -target 7` 被当前 JDK 版本拒绝，未运行测试；随后使用当前工具链支持的 release 8 完成修复前后对比，该次编译错误单独保留。主机编译/路由通过不代表 API19 真机已验收；设备重建与复验由用户进行。

## 证据

目录：`weather-module/evidence/weather-dates-host/`

- `local-router-api19.patch`：可单独使用的单行崩溃补丁。
- `source-and-tests.patch`：本轮两处生产修改及测试变更。
- `WeatherDates.before.java`、`LocalRouter.before.java`：修复前副本。
- `dates-before.log`：首轮工具链编译错误（0 项测试）。
- `dates-before-regression.log`：修复前真实失败断言。
- `dates-first-fix.log`：迭代记录，剩余 2 个错误分类断言随后修正。
- `weather-final.log`、`core-weather-final.log`、`router-compat-final.log`：最终完整结果。
- `protected-before.json`：生产源码、device 和 releases 基线指纹。
- `summary.json`：各套件计数、变更文件 SHA256、边界指纹差异；仅两处生产源码发生变化。

原 `RECHECK.md`、`WeatherDatesProbe.java` 及历史候选仍作为历史记录；本次新增断言测试由标准 unittest discover 自动执行。没有更新历史候选或将本轮结果归入旧验收。
