# 离线口语唤醒与媒体控制路由交付

## 改动

- `offline-core/src/com/xiaobai/core/LocalRouter.java`：句首/句末唤醒称呼支持语气词与重复呼叫；纯呼叫仅输出一次缓存提示；保留同句指令及“哈喽”的完整字符。
- 扩展“来首歌／帮我播放／我想听一个故事”等口语表达，未知故事走故事缺失反馈，不再落入歌曲请求。
- 支持“暂停音乐／音乐暂停／停止播放故事／故事接着讲”等完整控制表达；保持待机门控：媒体状态允许无唤醒停止、暂停，继续、切换与音量仍需会话或显式唤醒。
- 歌名精确匹配优先于尾部语气词解析；共同前缀优先最长已登记标题，故事同名优先级保留。
- `CoreController.java`：解析 next 后保留原指令 wake 标记，空歌库反馈后仍可跟进对话。点名选择后的媒体游标与类型保持有回归测试覆盖。
- `test_packaging.py`：天气断言按缓存输入验证全部事实，去除历史固定气温/湿度依赖。
- 工作区合入的 `build.py` 使用 `javac -parameters`，适配 JDK21 与 D8 8.2 的内部构造器参数元数据；新增构建回归覆盖。

## TDD 与验证证据

1. `evidence/spoken-routing-red.txt`：先新增9个路由/控制器场景，运行结果6失败、3通过。点播后游标测试在运行时已因工作区并行修改而通过，保留为回归覆盖。
2. `evidence/spoken-routing-payload-red.txt`：补充标题与哈喽边界后10个场景中1失败，随后修正。
3. `evidence/spoken-routing-offline-green.txt`：第一次完整构建验证仍有3项构建错误，记录保留；文件名的 green 表示预期阶段，并非成功结果。
4. `evidence/spoken-routing-build-red.txt`：新增 JDK21 内部构造器用例实际通过；运行时工作区已经合入构建参数修复，不计作失败证据。
5. `evidence/spoken-routing-final-green.txt`：最终离线模块 **35 tests / OK**，真实 APK 构建开关已打开，无跳过。
6. `evidence/spoken-routing-module-final-green.txt`：模块接口及 provider 构建 **9 tests / OK**，无跳过。
7. `evidence/spoken-routing-build.txt`：留存 APK 构建命令与成功回执。
8. `evidence/spoken-routing-delivery-check.json`：APK 哈希复核、28项源码/构建输入与编译快照相符。

## 复验

```sh
cd /root/work/xiaobai-ai
XIAOBAI_TEST_APK=1 python -m unittest discover -s offline-core/tests -p 'test*.py' -v
XIAOBAI_TEST_APK=1 python -m unittest discover -s module-api/tests -p 'test*.py' -v
```

## 产物

- APK：`releases/spoken-routing-20261109-204713-candidate/xiaobai-offline-core.apk`
- 编译源码：同目录 `input-snapshot/`
- SHA-256：`d32153027931a9879ae885fa823864c78823eadda3016f3a6b80c121993069da`
- 大小：33,671,654 bytes；包名 `com.xiaobai.core`；API19；ARMv7；DEX035；v1签名验证通过。
- 原有音频/硬件模块接口保持兼容。APK未安装；本次是主机文本路由、控制器与构建验证，真实麦克风声学识别、端侧声音效果待实机验证。
