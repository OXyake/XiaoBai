# 装机

## 前提

- 开发机有 `adb`（平台工具 1.0.36+ 即可）与 `busybox`（主机侧管道也要用它）。
- 机器人已开无线调试：`adb connect 192.168.124.47:5555`（端口 5555 常开）。
- 设备 `/data` 至少留 **150 MB**；一个 core 包就 41.5 MiB，装完立刻删。

## 校验

```bash
cd packages && sha256sum -c SHA256SUMS
```

## 安装顺序

依赖方向是 `input/voice → hardware → player → core`，反向装也能起来，但会多一次自愈重启。

```bash
set -e
R=/data/local/tmp
for f in \
  input/com.xiaobai.input-0.1-local-input.apk \
  voice/com.xiaobai.voice-1.3-stream-reclaim.apk \
  hardware/com.xiaobai.hardware-0.18-stream-sync.apk \
  player/com.xiaobai.player-6.17-duck.apk \
  core/com.xiaobai.core-1.04-volmotion.apk ; do
  n=$(basename "$f")
  adb push "packages/$f" "$R/$n" >/dev/null
  adb shell "pm install -r $R/$n" | tail -1
  adb shell "su 0 busybox rm -f $R/$n"        # 必须删，否则下次装报空间不足
done
adb shell am force-stop com.xiaobai.core
adb shell am force-stop com.xiaobai.player
sleep 25                                        # 等看门狗把 core/player 拉回来
```

## 装完自检

```bash
adb shell 'dumpsys package com.xiaobai.core | busybox grep -m1 versionName'   # 1.04-volmotion
adb forward tcp:18080 tcp:8080
curl -s 'http://127.0.0.1:18080/cgi-bin/api?action=status'                    # 200 + JSON
adb shell 'su 0 sh /data/local/xiaobai-watchdog/watchdog.sh status'           # rc=0
adb shell 'ps | busybox grep -c xiaobai'                                      # 8
```

## 常见失败

| 现象 | 原因 | 处理 |
|---|---|---|
| `INSTALL_FAILED_INSUFFICIENT_STORAGE` | `/data/local/tmp` 堆了旧包 | `su 0 busybox rm -f /data/local/tmp/*.apk` |
| `INSTALL_PARSE_FAILED_NO_CERTIFICATES` / `INSTALL_FAILED_OLDER_SDK` | 包是 v2/v3 签名或 API>19 | 用仓库里的 v1 签名包，别自签 |
| 装完行为没变 | 旧进程仍在跑旧 dex | `am force-stop` 两个包，等 25 秒 |
| `versionName` 变了但功能是旧的 | 同上；确认 `dumpsys` 的 versionCode | 同上 |
| 面板 403 | 缺头 | POST 必须带 `Origin: http://127.0.0.1:18080` 与 `X-Xiaobai-Panel: v2` |
| 声音很小 | 音量落在下限或被静音 | 说「取消静音」，或面板设 7（lineout 14） |

## 回滚

五个包相互独立，回滚只需重装对应包；core 回滚后同样要 `force-stop`。
旧版本不在此仓库，开发机的 `releases/<日期>/` 目录按批次保留。
