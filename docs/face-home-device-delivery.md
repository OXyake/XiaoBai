# 面部待机首页：已安装与设备验证

## 结果

已安装核心 `2e2e5dcd99eff2d0ae5b5f95419d5c02970b6bebe162bfcea24f08e1f7dd41b3`、硬件 `1cb16afd931f51be570a9b9ac22a5f5ccacf07582a356192353d1dd7bad7d03f`。五个生产包最终安装文件hash再次核对，其余音频/输入/天气保持原版。最新设备清单：`releases/face-home-20261110/device-delivery-current.json`。

首页截图已实际视觉检查：800×480黑底、青色闭眼弧线和微笑，无输入框/文字/按钮/状态栏。最后截图final.png与已检查after.png完全同hash。它是轻量静态面部，不声称原厂动态动画或所有表情完成。

## 改动与交互

1. CoreActivity默认显示静态面部，不创建开发文本面板。轻触面部调用既有physicalStop；长按进入本地设置，保留监听开关、停止、本地文字发送和新增返回面部按钮。
2. 返回键回面部；管理页被其他Activity覆盖时退回面部，以免表情结束后暴露文本框。状态回调只更新显式打开的管理页，不把首页替换成文本。
3. Hardware SceneActivity长按finish返回原调用页面，不引用核心包/实现或启动其他包。若其下是首页，再长按首页进入设置。实体输入桥不变。
4. 面部可见时keepScreenOn；无周期绘制timer。首页是核心入口轻量备用静态展示，交互表情仍由独立硬件模块绘制；首页不直接发硬件/音量/播放命令。
5. CoreBootReceiver保持enabled=true才启动的原策略，同时启动同一面部首页；不改变监听偏好，不播开机提示。只测试定向接收器入口，真实断电/冷启动与原厂窗口竞争仍待验。

## 发布隔离

此次明确不合入尚未部署的AsrDiagnostics。核心从已安装dc46e5版本input-snapshot冻结，只覆盖CoreActivity、CoreBootReceiver；CoreService、MicCapture、PcmVad、native库和全部资源完全一致。硬件从原786ab3快照冻结，只覆盖SceneActivity，保留原协议版本和其他业务源码。两个输出的receipt与旧receipt逐文件对照通过。

工作区CoreService仍包含先前诊断分支，因此后续直接从工作区全量构建会额外包含未部署诊断。请从本次冻结输入选取UI变化或独立审核诊断，勿把工作区等同当前设备。

## 测试与回滚

- 新增 `tests/test_face_home.py`：实际CoreActivity/CoreBootReceiver/SceneActivity配Android UI与服务边界替身，10/10覆盖绘制、默认页面、设置、返回、停止、断连、后台、状态、销毁、开机偏好及硬件返回。
- 实际API19 javac、DEX035、签名、对齐、资源完整性构建通过；部署脚本42/42主机测试通过。不同范围不当功能完成率。
- 7/7设备条目：默认面部、长按设置、返回按钮、返回键、硬件面部长按返回、定向输入唤醒/停止、定向开机入口。UI通过uiautomator层级及屏幕截图核对。
- 输入测试产生一次缓存唤醒STARTED/COMPLETED，随后第二次输入终止仍活跃的交互并显示face102。它不是真人实体按键，也不是播放中停声延迟实测。
- 最终核心PID3199前台，原enabled=true，音频采集位置4763648→5016576。临时截图/XML已移除，主机证据保留。
- 两包旧APK、静止私有状态双端备份，安装读回与暂存清理由 `releases/face-home-20261110/backup-20261110-100924-a7921cd66792/journal.json`记录。
- 为满足保守空间预算，仅清理两份较早core APK归档（045856/054308）；主机保留完整hash副本、最近081510回滚未删。详见archive-cleanup-preflight/result.json，未删音乐/故事/模型或用户设置。

## 尚未完成

语音速度问题仍在；本轮无模型、采集、识别或阈值调整。真人触摸/唤醒、实际冷启动和长稳分别待验。未操作运动、系统分区或天气probe。
