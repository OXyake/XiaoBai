#!/usr/bin/env python3
"""Gowild G02 MCU 串口帧编码器 / 解码器（由原厂 APK 只读反编译还原）。

证据来源（未改动设备，未触碰头部）：
  /tmp/gifx/out/com/ijaves/data/SystemPort$AirClean.smali
      set_on() / set_off() / set_mark(I) / calibration(I)
  /tmp/gifx/out/com/gowild/gif/DeviceTurnReceiver.smali
      convertCount()  角度 -> 档位
  /tmp/gifx/out/com/gowild/gif/MainApp.smali
      SerialApi.open("/dev/ttyS3", 0x1c200, 0x400) 即 /dev/ttyS3 @115200
  /root/fw/device_backup/现系统基线与根因.md
      记录线上实测帧形如 55 AA 00 03 OP P XOR 0D

帧结构（8 字节定长，全部经通道 3 发出）：
    55 AA 00 03 CMD VALUE CS 0D
     0  1  2  3   4     5   6  7
  - 0..1  帧头 55 AA
  - 2..3  固定 00 03（原文硬编码，恒为 0003）
  - 4     命令码：0x01=开关 0x02=标记/档位 0x03=校准
  - 5     参数值
  - 6     校验：set_mark/calibration 用 b[2]^b[3]^b[4]^b[5]；
          set_on/set_off 为硬编码常量（0x03 / 0x01），并非 XOR
  - 7     帧尾 0D

开关与居中（原文逐字节硬编码，故此处直接给出而非计算）：
  set_on()  = 55 AA 00 03 01 01 03 0D
  set_off() = 55 AA 00 03 01 03 01 0D
  set_mark(2) 设备版居中 / set_mark(4) 固件版居中（经 XOR 计算）

角度 -> 档位 convertCount() 原厂映射（角度 0..359）：
  45..135 -> 2   10..44 -> 3   0..9 / 350..359 -> 4
  315..349 -> 5  225..314 -> 6  135..224 -> 7
"""
import sys

HEAD = bytes((0x55, 0xAA, 0x00, 0x03))
TAIL = 0x0D
CMD_ONOFF, CMD_MARK, CMD_CAL = 0x01, 0x02, 0x04

HARD_CS = {"set_on": 0x03, "set_off": 0x01}


def frame(cmd: int, value: int, hard_cs=None) -> bytes:
    """构造帧。hard_cs 给定时用该常量做校验字节，否则按原厂做 XOR。"""
    b = bytearray(8)
    b[0:4] = HEAD
    b[4] = cmd & 0xFF
    b[5] = value & 0xFF
    b[6] = (hard_cs if hard_cs is not None
            else b[2] ^ b[3] ^ b[4] ^ b[5])
    b[7] = TAIL
    return bytes(b)


def set_on() -> bytes:
    return frame(CMD_ONOFF, 0x01, HARD_CS["set_on"])


def set_off() -> bytes:
    return frame(CMD_ONOFF, 0x03, HARD_CS["set_off"])


def decode(fr: bytes) -> dict:
    if len(fr) != 8:
        return {"valid": False, "why": f"len={len(fr)} != 8"}
    if fr[0:2] != HEAD[0:2]:
        return {"valid": False, "why": "bad header"}
    if fr[7] != TAIL:
        return {"valid": False, "why": "bad tail"}
    xor = fr[2] ^ fr[3] ^ fr[4] ^ fr[5]
    return {"cmd": fr[4], "value": fr[5], "xor_ok": fr[6] == xor,
            "valid": fr[6] == xor,
            "why": "" if fr[6] == xor else f"cs={fr[6]:02x} xor={xor:02x}"}


def level_for_angle(deg: int) -> int:
    d = deg % 360
    if 45 <= d <= 135:
        return 2
    if 10 <= d <= 44:
        return 3
    if d <= 9 or d >= 350:
        return 4
    if 315 <= d <= 349:
        return 5
    if 225 <= d <= 314:
        return 6
    return 7


def _selftest() -> int:
    # 期望值直接抄自 smali 逐字节硬编码，不是手推
    cases = [
        ("set_on()", set_on(), "55 AA 00 03 01 01 03 0D"),
        ("set_off()", set_off(), "55 AA 00 03 01 03 01 0D"),
        ("set_mark(2) device-center", frame(CMD_MARK, 2),
         "55 AA 00 03 02 02 03 0D"),
        ("set_mark(4) stock-center", frame(CMD_MARK, 4),
         "55 AA 00 03 02 04 05 0D"),
        ("calibration(3)", frame(CMD_CAL, 3), "55 AA 00 03 04 03 04 0D"),
    ]
    bad = 0
    for name, got, want in cases:
        g = got.hex(" ").upper()
        ok = g == want
        bad += not ok
        print(f"{'OK  ' if ok else 'FAIL'} {name:<26} {g}"
              + ("" if ok else f"   expected {want}"))
    print("\nangle->level:",
          {d: level_for_angle(d)
           for d in (0, 9, 10, 44, 45, 90, 135, 180, 224, 225, 314,
                     315, 349, 350, 359)})
    print("xor self-check:",
          all(decode(frame(CMD_MARK, v))["valid"] for v in range(256)))
    return 1 if bad else 0


def main() -> int:
    a = sys.argv[1:]
    if a and a[0] == "--self-test":
        return _selftest()
    if len(a) > 1:
        print(frame(int(a[0], 0), int(a[1], 0)).hex(" ").upper())
    elif a:
        for d in a[0].replace(",", " ").split():
            print(f"{int(d):>3} deg -> level {level_for_angle(int(d))} -> "
                  f"{frame(CMD_MARK, level_for_angle(int(d))).hex(' ').upper()}")
    else:
        print(__doc__)
    return 0


if __name__ == "__main__":
    sys.exit(main())
