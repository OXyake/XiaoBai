# 任务：公子小白机器人 全量功能达成审计（主机只读）

你是独立审计进程（进程2）。全程**主机只读**：可以用 web/文件/git/本机命令，但**禁止 ADB、禁止改任何源码、禁止碰设备**。设备动作由进程1 独占。

## 背景
- 项目目录：/root/work/xiaobai-ai（机器人 G02，Android 4.4，通过 adb 192.168.124.47:5555 管理；你不要连它）
- 本轮（2026-11-11，task 4182→4293）目标：互动表情+转头、B站恢复、物理音量、8080 面板、服务看门狗
- 已部署版本（以 releases/functional-interaction-20261111/ 的 build-receipt 与 deployment.json 为准）：
  - core 7c18bcd0、hardware 884c8d44、player 478f07f1（含 resume seekTo 重锚）、bilimusic 6a302a85（删 turn_interactive 漂移）
  - 8080 CGI 已加物理音量(8766 桥读回)+status.mixer；watchdog v1 部署 /data/local/xiaobai-watchdog/watchdog.sh（自守护、单实例、冷却、PAUSE 抑制），boot 钩子在 /system/etc/install-recovery.sh
- 设备证据（只读这些文件，不要重新上机）：
  - releases/functional-interaction-20261111/acceptance-results.json（19 项矩阵：18 PASS，bili 短暂停 resume delta 471ms FAIL；turn_left/right/center 在最后一次矩阵里 PASS；volume_physical PASS 读回）
  - releases/functional-interaction-20261111/deployment.json、panel-deployment.json、acceptance-restoration.json
  - device/watchdog/watchdog.sh + test_watchdog.py（8 项主机测试全过）
  - module-api/tests、bili-music/tests、offline-core/tests 的报告（可重跑纯主机测试）

## 审计要求（逐项给结论，不要整体打包）
按"已达成(设备证据) / 仅主机证据 / 待现场 / 未达成"四档输出：
1. 语音链路：本地 ASR、讯飞 SNI、远场唤醒（标注哪些是合成文件验证、哪些无人工验证）
2. 本地内容：两首歌、五个故事、320 条 QA、时间/电量
3. 在线曲源：B站(短暂停/长暂停分开)、网易云、Navi、在线故事
4. 天气：上海默认、缓存
5. 表情+转头互动：路由、硬件 cue 白名单、串口写帧证据、物理到位（标注需目测项）
6. 物理音量：8766 桥、8080 面板读回、master 回零怪象的处理
7. 服务看门狗：监控范围、恢复动作、原厂锁定项是否被误解锁、boot 持久性
8. 原厂/隐私边界：pm disable 列表、ListenNetState/TestReceiver 组件禁用、电机保护、无原始 face_gif/turn 广播
9. 遗留风险：bili 短暂停 resume、真人听感/唤醒、断电重启验证、brain.py 8765 宿主机残留

输出：每个维度一行"状态+证据路径+缺口"，最后给一张总表。审计自身新增任何文件必须放在 /root/work/xiaobai-ai/releases/audit-4293/ 目录内。
