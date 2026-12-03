# 无声故障现场（关机前快照）

时间：2026-11-12 20:00:16 CST
uptime：34998s（约 9.7 小时，未重启过）

## 已确认正常（软件层）
- master=42 / lineout=20，Audio Spk Switch=On，Audio speaker out=On
- STREAM_MUSIC 未静音（Mute count 0），音量 10
- mode=NORMAL 非通话模式
- 播放确实在跑：AudioFlinger 有活跃 track（SRate 48000，-10dB），嘴巴动画同步

## 已确认异常（硬件/驱动层）
- `tinyplay` 对 D0/D1/D2/D3 全部报 `cannot set hw params: Invalid argument`
- 参数合法：card0 支持 16bit / 8k-192k / 1-2ch，试过 44.1k 立体声、48k 单声道，均失败
- AudioFlinger `Out sample rate: 16000`（codec 期望 48000）
- dmesg：34597s 成功 open pa，34970s `I2S_STREAM_PLAYBACK STOP` + `sun6i_pcm_hw_free close pa`，
  之后每次 hw_params 失败且**内核无新日志** → 打开在驱动层被拒
- pamute=0、mute_debug=1（已恢复原值）

## 结论
I2S 播放通道被关死后驱动不肯重开，软件层动不了，需硬重启。

## 重启后待查
1. `tinymix 34` Speaker Function 是否 headset
2. 是否有残留进程占 pcmC*D*p
3. lineout 是否被 codec 重写成 31
4. 开机后 lineout/master 是否被 install-recovery 写回
