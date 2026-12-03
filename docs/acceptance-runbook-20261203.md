# 真人验收脚本（2026-12-03，等 owner 站到机器人旁边执行）

设备：`192.168.124.47:5555`（公子小白 G02，Android 4.4.2），面板 `http://192.168.124.47:8080/cgi-bin/api?action=status`（头 `X-Xiaobai-Panel: v2`）。

## 0. 我这边先做的准备（不需要你在场）

- 宿主机：`test_steward`、`test_navi_music`、硬闸门 44/8 全绿；`guard.py check` 无回归。
- 新 core 包**已构建好但不安装**：`releases/steward-compound-20261203/core/xiaobai-offline-core.apk`（versionCode **95** / versionName `1.05-stewardguard`，43536092 字节，sha256 `4373f69e600f10ed…`，apksigner 验签通过，min_api 19，armeabi-v7a，dex 035 内含 `COMPOUND` 连词表；设备现装 94，本次 95 可区分新旧），receipt 在旁。等你到机器人旁边再说"装"。
- 旧包与回滚点：`.fixloop/snap/steward-compound-fix`（124 文件）+ 当前设备 apk 备份。

## 1. 部署（你说"装"我才动）

1. `adb install -r releases/steward-compound-20261203/core/xiaobai-offline-core.apk`（versionCode 95，设备当前 94 → 正常升级）
2. 重启 core：`am force-stop com.xiaobai.core` → 语音"公子小哥"唤醒测试，或 `am startservice`
3. 健康检查：面板 `action=status` → `ok:true`、`pid` 更新；`dumpsys package com.xiaobai.core | grep versionCode` → 95 / `1.05-stewardguard`
4. 失败即回滚：`adb install -r <旧apk>`，`guard.py restore steward-compound-fix`

## 2. 语音脚本（按顺序念，每句之间等它说完）

**A. 基础链（确认没被新包打破）**
1. "公子小哥" → 应声 + 表情 + 转头看你
2. "现在几点" → 报时（0ms 本地）
3. "电量多少" → 报电量
4. "讲个笑话" → 讲一句

**B. 音乐（owner 已拍板：不提曲名就随机）**
5. "公子小哥，播放音乐" → 直接随机播放，屏幕黑胶 + 频谱
6. "停" → 立即停

**C. 管家闹钟（本次改动重点）**
7. "公子小哥，明天早上七点叫我起床" → "已保存1号闹钟，明天早上7点0分。"
8. "闹钟" → "1号，明天早上7点0分，待响铃。"
9. **"公子小哥，设置明天七点闹钟然后删除所有闹钟"** → 期望：**"请说完整的管家指令。"**（旧版会建闹钟并念"已保存1号闹钟，然后删除所有闹钟"）
10. "闹钟" → 仍是 **1 条**（证明第 9 句没有偷偷建）
11. "公子小哥，取消第一号闹钟" → "已删除1号闹钟。"
12. "闹钟" → "目前没有闹钟。"
13. "公子小哥，明天七点提醒我吃药" → 期望：正常建（吃药），不要被拦
14. "公子小哥，十分钟后提醒我喝水" → 期望：相对提醒正常

**D. pcm_vad 专项（本次只计划、不改产品，先量现状）**
15. 距机器人 1m / 2m / 3m，各说 5 次单音节："停"、"好"、"下一个"
16. 说一句长话，中间故意停 1 秒："公子小哥……（停1秒）……今天天气怎么样"
17. 放音乐时说话："公子小哥，声音小一点"

## 3. 证据采集（我来执行，你不用管）

```bash
adb shell logcat -c
# 每段脚本念完
adb shell "logcat -d | /system/xbin/busybox grep -E 'ROUTE|STEWARD|VAD|segments|alarm'" > ~/.hermes/cache/scratch/acc-<段>.txt
curl -s -H 'X-Xiaobai-Panel: v2' 'http://192.168.124.47:8080/cgi-bin/api?action=status' > ~/.hermes/cache/scratch/acc-status-<段>.json
```

判定口径：

- 第 9 句必须**句数不变 + 回复为"请说完整的管家指令。"**，否则改动失败。
- 第 15 项：3 个距离各 5 次，记录"进/没进"，这是 pcm_vad 改造前后的对照数据。
- 第 16 项：不能被 1 秒停顿截成两段。
- 任何一句答非所问，记下原句与机器人原话，我按句子回查 `ROUTE` 日志。

## 4. 结束后

- 全过：`next.py finish steward-compound done`，更新 `docs/fixloop-plan.md`，`guard.py baseline`（把新 src 哈希记为基线）。
- 有失败：先 `restore`，把失败句与日志贴进 `docs/fixloop-plan.md`，按 `blocked` 记证据。
