# 多天天气模块交接（父代理部署入口）

## 2026-11-09 21:50 专项复核更新

最新事实、取消边界修复、48 项回归、8 场景真实 HTTPS 原始证据见 [RECHECK.md](RECHECK.md)。新增模块候选 `releases/weather-20261109-recheck-candidate-3/xiaobai-weather.apk`，SHA256 `58ec9700b7027e90fc4f4c8acad4434299eb0af203e2f956b51cd7ad45157061`，未安装；以下 candidate-2 记录作为历史交接保留。核心及 module-api 本轮原样保留；WeatherDates 已发现“未来一周天气”等误解析，详见复核报告，归主代理处理。candidate-3 尚含该日期解析缺陷，模块查询成功与核心自然语言接线验收分开报告。

## 原最终产物（candidate-2 历史记录）

仓库根目录：`/root/work/xiaobai-ai`。

- **天气最终候选**：`releases/weather-20261109-candidate-2/xiaobai-weather.apk`
  - 包名 `com.xiaobai.weather`，versionCode 1，33109 bytes。
  - SHA256 `bbd21e67f3cecce82785ee3460e4bcdcaec4f864ff3db0637a5397b398437eac`。
  - min/target API19，DEX035，v1/v2 签名；API19 v1 和 zipalign 已实跑验证。
  - signer SHA256 `3c187cc8da61c1f93022864b83bb4bd42f9d4cd57ae1d18b72290cd88c48b539`。
  - 该候选替代 weather candidate-1。
- **核心客户端编译证明**：`releases/weather-core-20261109-candidate-1/xiaobai-offline-core.apk`
  - SHA256 `8260544643b57036b7e80ced780ba99c415e7752be23db49e1d687f7623e16a6`。
  - 33671654 bytes，API19/DEX035/v1 验证通过，核心无 INTERNET 权限。
  - 包含 `WeatherClient`，尚未自动接入核心路由。父代理完成调用点后重新构建核心，勿把本产物当已接线版本。
- 两个产物目录内均有 `build-receipt.json`、`signature-verification.txt`、`apk-badging.txt`、精确输入 `input-snapshot/`。

## 本任务代码边界

新增：`weather-module/`；`module-api/aidl/com/xiaobai/module/IWeather{Module,Events}.aidl`；`module-api/src/com/xiaobai/module/Weather{Contract,Dates}.java`；`offline-core/src/com/xiaobai/core/WeatherClient.java`。

本任务未编辑 CoreService / LocalRouter / 现有模块实现 / 原有构建脚本。
**并行工作区提醒**：CoreService 与 LocalRouter 的任务前后 hash 有变化，见 `evidence/protected-before.json`、`protected-after.json`。本任务保留其他并行工作的变更，核心构建采用 receipt 中的捕获版本；不声称这两个文件全程字节相同。

## 功能与边界

- 独立签名保护 Binder 服务，action `com.xiaobai.module.WEATHER_V1`。
- 已有 `com.xiaobai.permission.LOCAL_MODULE` 由音频模块声明；先确保同签名音频模块已安装并拥有该 signature 权限，再安装天气和核心。天气模块声明 INTERNET，无麦克风/音频/电机/启动接收器。
- 预报窗口16天，单次1–7天；今/明/后/大后天、未来N天、周几、下周几、周末、ISO日期。
- 按地点时区与实际日期取逐日数组；最低/最高温、WMO描述、降水概率、中文 speech、face。
- 默认30分钟新鲜缓存；刷新失败且未满24小时且覆盖所需日期时返回明确标记 `stale_cache`；24小时、时钟回退、缺数据均不伪装为新数据。强制刷新支持；空概率保留未知。
- 私有目录 `files/weather-v1`，SHA256键名，原子替换，32条上限；地理编码缓存14天。
- 固定 Open-Meteo HTTPS 端点；启用 TLS1.2+，保留证书链/主机名验证；不跟随跳转；响应128KiB上限。
- 单网络工作线程、最多8个请求、29秒服务期限、30秒客户端期限；取消、Binder死亡、重复ID、UID隔离、旧回调过滤。
- 定位只接收明确城市或核心配置坐标；不读取电脑IP、不自动定位机器人。

## CoreService 接入 API

所有 WeatherClient 方法和监听回调归主线程；使用已有 `main` Handler。

```java
// CoreService 字段；由父代理添加。
private WeatherClient weather;

// onCreate 或模块初始化时；connect 是异步，不要立即假定 ready。
weather = new WeatherClient(this, main, new WeatherEvents(this));
weather.connect();

// 已确认天气意图、已选中会话 generation 且 connected/ready 后：
org.json.JSONObject q = WeatherClient.request(
    "上海", Double.valueOf(31.23), Double.valueOf(121.47),
    "Asia/Shanghai", "明天起未来三天天气", System.currentTimeMillis(), false);
weather.query(q, state.generation());

// 仅城市查询，模块负责地理编码（解析周几时传目的地时区）：
org.json.JSONObject q2 = WeatherClient.request(
    "北京", null, null, "Asia/Shanghai", "后天天气", System.currentTimeMillis(), false);

// 插话、取消、休眠/新场景时：
weather.cancel();
// onDestroy，在清空主线程回调前：
weather.close();
```

建议采用命名静态监听类，兼容当前 JDK/旧 D8 构建链：

```java
private static final class WeatherEvents implements WeatherClient.Listener {
    final CoreService owner;
    WeatherEvents(CoreService owner) { this.owner = owner; }
    public void connected() { owner.status("天气模块已连接"); }
    public void unavailable(String reason) { owner.status("天气模块：" + reason); }
    public void failed(long token, String reason) {
        if (!owner.destroyed && owner.state.current(token)) {
            owner.status("天气查询：" + reason);
            owner.failed(token);
        }
    }
    public void result(long token, org.json.JSONObject value) {
        if (owner.destroyed || !owner.state.current(token)) return;
        if (!value.optBoolean("ok", false)) {
            failed(token, value.optString("error", "weather_error"));
            return;
        }
        String speech = value.optString("speech", "");
        owner.selectedFace = value.optInt("face", 104);
        // 现有音频 text 协议上限512字符。长播报应由父代理分句排队，
        // 当前最小接入允许选择前3天；不要对7天文本无检查直接发送。
        if (speech.length() <= 512) owner.synthesize(speech, token);
        else failed(token, "speech_requires_chunking");
    }
}
```

上面是接线示例，未写入 CoreService。调用前先按现有状态机选定天气输出 generation；在查询阶段父代理应决定等待提示、超时反馈和媒体打断策略。`query()` 返回表示已排队，不代表预报成功；`result` 的 `ok=false` 是业务失败，`failed` 是连接/协议/超时失败。provider_missing 可在安装完成后再次 connect，close 后新建客户端。

### 原始 AIDL JSON

```json
{"version":1,"city":"上海","latitude":31.23,"longitude":121.47,"timezone":"Asia/Shanghai","offset":1,"days":3,"force_refresh":false}
```

可用 `date:"2026-11-10"` 指定绝对日期。没有坐标时传 city，省略 latitude/longitude/timezone。
成功结果：`version,ok,location,days,speech,face,source,stale,fetched_at_ms,reason,provider`；days 为连续绝对日期及 `min_c,max_c,weather_code,description,precipitation_probability`。source 为 `network/cache/stale_cache`。

## 本轮真实测试证据

- `evidence/weather-tests.json`：40 tests，全部通过。23项引擎/JVM/磁盘测试、11项服务/客户端生命周期 doubles、6项真实TLS负控与SDK19编译/DEX测试。
- `evidence/module-tests.json`：9 tests，7通过、2个opt-in APK构建测试跳过。
- `evidence/core-tests.json`：35 tests，31通过、4跳过；共享工作区当时的核心回归。
- `evidence/live-host.json`：最终代码主机真实 HTTPS，上海2026-11-09至11-15七天预报；第一轮 source=network，第二轮 source=cache；退出码0。
- `evidence/weather-build.json`：最终天气 APK 构建进程、输入hash和校验结果。
- 本任务没有安装/推送/启动设备应用。最初只列出连接设备；收到“无ADB操作”指示后无 ADB 调用。

## 已保留的缺口 / 父代理真机验收

1. API19 SDK编译和主机TLS通过，不等于机器人TLS密码套件/SNI/系统时钟或真实跨进程Binder通过；父代理推送后验证。
2. 天气模块可安装，核心路由仍待父代理接线；核心样本 APK 只是客户端编译证明。
3. 权限所有者及签名必须匹配；若移除旧音频权限所有者，先规划新签名权限归属，避免孤立天气模块。
4. 显式城市地理编码取首个匹配，暂未实现同名城市消歧、自动定位；目的地坐标/时区配置最可靠。
5. 未实现任意自然语言日期理解（例如农历、节日、任意“下个月”）；解析器供已分类天气意图使用，未知措辞需路由层先澄清。
6. 7天长播报可能超过现有512字符音频限制，父代理分句或先接3天；模块返回的完整结构化数据仍保留。
7. DNS/connect阻塞与线程interrupt的即时生效依赖平台；客户端/服务逻辑期限会结束请求，但网络工作线程可能延后释放。
8. Open-Meteo 公共服务的额度、商业用途条款与可用性需部署方确认；展示/管理页保留 Open-Meteo 来源标识。
9. 业务回归不含机器人实机发声、播报分段或替换旧应用后的启动验收。

## 重建

```sh
python3 weather-module/build.py --output releases/weather-next
python3 -m unittest discover -s weather-module/tests -v
python3 weather-module/tests/live_host.py

python3 offline-core/build.py \
  --model-dir releases/local-modules-20261109-201749-candidate-2/core/assets/models \
  --native-library /root/.hermes/cache/scratch/xiaobai-offline-core-api19-20261109-143323/native-api19/lib/libxiaobai_asr.so \
  --output releases/core-weather-integrated-next
```

构建输出要求新目录；默认沿用现有本地开发签名。主机测试JSON依赖 `tests/lib/android-json-0.0.20131108.vaadin1.jar` 仅在测试classpath使用，不进入APK；来自 Maven Central `com.vaadin.external.google:android-json:0.0.20131108.vaadin1`，SHA256 `dfb7bae2f404cfe0b72b4d23944698cb716b7665171812a0a4d0f5926c0fac79`（Android JSON，Apache-2.0）。天气TLS代码由已有 VerifiedTls 复制为独立包，核心与播放器无需链接天气实现。
