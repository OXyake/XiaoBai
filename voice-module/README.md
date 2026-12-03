# 讯飞 ASR 模块

Android API19 签名服务：`com.xiaobai.voice/.VoiceService`，action `com.xiaobai.module.VOICE_V1`，签名权限 `com.xiaobai.permission.LOCAL_MODULE`。

- ABI：`String transcribe(in byte[] pcm, int count)`；count 是**字节数**，输入为 PCM16 LE / 16kHz / mono，无 WAV header。网络不可用、忙、失败冷却、无配置、非法输入均返回空串。
- 私有配置：`getFilesDir()/config.json`；文件由正确 app UID 持有，权限 0600。支持 `xfyun_appid/xfyun_api_key/xfyun_api_secret`，或嵌套 `xfyun:{appid,api_key,api_secret}`；兼容旧扁平字段。私有文件不存在才回退 `/data/local/tmp/xiaobai-config.json`。
- 网络权限仅 voice 服务持有。ConnectivityManager 无连接快速跳过；失败冷却 10 秒；每次独立会话。3 秒 connect / 5 秒 read 和 final timeout；按 40ms/1280字节发送。
- 动态修正、final-only 结果；证书/hostname 校验保持开启。无密钥、签名 URL 或转写全文日志。

```sh
python3 -m unittest discover -s voice-module/tests -p 'test_*.py' -v
python3 voice-module/build.py --output /tmp/voice-build
```

交付证据、部署边界、哈希和复现：`releases/voice-asr-fix/README.md`。测试使用生产 Java 与真实 loopback WebSocket；Android 服务为主机 fixture，不能代替 DeviceAcceptance 的 Binder/ASR→action 验收。
