# LocalQa：有界只读百科索引（host-only）

> 后续父代理已增加QaKnowledge适配、BundleContent/路由接入并构建独立候选；本文件描述索引子任务范围，不是整个工程的当前状态。详见[主机接入与候选](local-qa-integration-host.md)。仍未上机。

## 本次范围

新增生产类 `offline-core/src/com/xiaobai/core/LocalQa.java`，只接收已解析的百科值对象、构造只读索引并返回匹配的数据。运行时仅依赖 `java.lang` / `java.util`，无 Android、JSON 库、文件读写、网络、日志、线程创建、播放器或硬件调用。

现有 `LocalRouter`、`Decision`、`BundleContent`、服务、采集、ASR、资源清单与构建脚本保持原样。此交付是独立索引及其主机契约验证，尚未接入会话门控、意图优先级、APK assets 或动态 TTS；不代表当前设备已具备百科问答。

## 接口

```java
LocalQa.Entry sun = new LocalQa.Entry(
        "太阳为什么会发光",
        new String[] {"太阳为什么发光", "太阳的光和热从哪儿来"},
        "太阳内部的核聚变会释放能量。", 136);
LocalQa qa = new LocalQa(new LocalQa.Entry[] {sun});
LocalQa.Entry hit = qa.lookup(" 太阳为什么发光？ ");
if (hit != null) {
    // hit.question / hit.answer / hit.face 仅为数据，由调用者决定如何使用。
}
```

- `Entry(question, keywords, answer, face)`：标准问题自动入索引；`keywords` 是完整问法而非关键词 token。空数组可用，null 数组及 null 元素为错误。`face` 是不解释、不执行的整型元数据，硬件枚举校验仍归未来调用者。
- `new LocalQa(Entry[])`：空目录有效；输入错误、超限、跨条目同键冲突抛 `IllegalArgumentException`，不截断、不跳过错误行，也不返回部分索引。
- `lookup(String)`：命中返回不可变 `Entry`；未知、空值、无效字符、超长查询返回 null。查询不缓存、不增长索引，不保留原始查询。
- `size()` / `keyCount()` / `totalChars()`：条目数、归一化去重键数、输入文本 UTF-16 总单元数。
- 类和字段均为 final；入口数组及 `keywords()` 返回值有防御性复制；内部 `TreeMap` 以只读包装发布，支持共享并发读取。构造期间入口数组应由调用者稳定持有。

## 有界契约

所有字符上限以 Java `String.length()`，即 UTF-16 code unit 计量，既不是 UTF-8 字节数，也不是堆大小承诺。

| 项 | 上限 | 判定时点 |
|---|---:|---|
| 条目数 | 512 | 复制条目数组前 |
| 每条额外问法数 | 16 | 复制问法数组前；重复问法也计数 |
| 单条标准问题 / 问法原文 | 128 | 归一化前 |
| 原始查询 | 256 | 字符扫描及归一化前 |
| 归一化查询键 | 128 | 查询索引前 |
| 单条答案原文 | 512 | 构造条目时；答案保持原文 |
| 唯一索引键 | 4096 | 插入新键前 |
| 全目录文本 | 262144 | 建索引前逐行累加并校验 |

全目录文本包括每行标准问题、答案、所有问法，重复输入也计入。归一化键不长于对应输入；索引节点数有独立限制。每行最大文本量 2688，累计每行即检查，整型累加处于上限附近而非整数溢出区间。目录索引采用平衡树，避免依赖哈希碰撞的平均复杂度；每次查询工作量为 `O(Q + K * log N)`，Q≤256、K≤128、N≤4096。纯索引边界不涵盖调用者已持有的原始 JSON、外部解析器或任意数量的未入索引 `Entry`。

## 保守匹配与冲突

1. 只裁剪首尾空白及末尾 `? ! ？ ！ 。`；允许全角空格、NBSP。保留内部空格、标点、引号、ASCII 小数点、大小写、语气词、否定和整句结构。
2. 不做子串、模糊、同义词扩展、问句语法重写或唤醒词剥离；额外问法须显式列出。
3. 控制字符（含换行、制表符）、Unicode format 字符、行/段分隔符及孤立代理项在目录中报错，在查询中返回 null；合法成对代理项可用。纯标点、符号或空白不形成键。
4. 同一条目中归一化后的重复问题合并；不同条目共享归一化键时，整个构造报错，即使答案相同也不按先后顺序选取。
5. `他说…`、`别回答…`、`播放…`、引用及复合命令中的百科问题不会因内含问法而命中。这是整句匹配的效果，不是通用意图分类器；调用者仍负责目录内容审核、唤醒状态与优先级。

## 窄主机回归

```sh
cd /root/work/xiaobai-ai
python -B offline-core/tests/test_local_qa.py
```

最终记录：**13 tests / OK，零跳过，2.443 秒**。只编译生产 `LocalQa.java` 和 `LocalQaHarness.java`；隔离 classpath/sourcepath，不自动拉入其他生产源码。使用 JDK 21 的 `javac --release 8 -Xlint:all,-options -Werror`；关闭 JDK 21 针对旧编译目标的 options 警告，其余 lint 警告仍作错误。每个 JVM 使用 `-Xmx64m` 及 15 秒进程超时。生成 fixture/classes 置于自动清理的主机临时目录。

覆盖：

- 空目录、标准问题/别名、答案和 face 保真；Unicode、边缘标点、大小写/locale 隔离。
- 未知、超长、控制/格式字符、孤立代理项；原始查询 256 上限在裁剪前生效。
- 条目、问法、字段、4096 唯一键、262144 总文本的恰好上限与超一边界。
- 重复合并、跨条目冲突、顺序无关、失败构造隔离。
- 入口/出口数组复制、只读内部映射、反复查询不增加索引、8 个主机线程各 10000 次读取。
- 主机只读 `device/data/xiaobai-qa.json`，Python 标准库负责测试适配，不为生产类引入 JSON 依赖。验证 **320 条、679 个问法、679 个唯一键、23258 UTF-16 单元**；320 个标准问题、679 个问法逐一检查原答案和 face，每个问法还测边缘标点及 6 类嵌入负例。
- 测试前后全部现有核心 Java 源码、测试输入及百科文件 SHA-256 一致。

证据：

- [原始主机测试日志](../releases/local-qa-host/host-tests.log)
- [命令、测试清单、源码/数据指纹及结果](../releases/local-qa-host/results.json)

本轮未扩跑其他主机套件；无 APK/DEX 构建、签名、安装或设备连接/操作。`--release 8` 验证 Java 8 编译目标，不替代 Android API19 构建或实机验证。后续集成还需独立落实有界资源读取、目录装载、会话与路由优先级、取消和语音输出回归。
