# 部署存储预检与部分失败处理（主机源码）

## 范围与验证

本次修改当前入口 `device/tests/release_modules.py`，新增 `tests/test_release_modules.py`。
历史固定批次脚本 `device/tests/deploy_modules.py` 保持原样；本次结论只覆盖当前入口。
未运行 ADB、设备命令、APK 构建或安装，未修改 Java、启动脚本、设备配置或历史发布产物。

主机定向回归：部署专项 **42 项通过**；既有 runner fail-fast **3 项通过**；
既有 instrumentation 主机 Java 夹具清理测试 **8 项通过**，共 **53 项**。
这不是全项目回归或实机验收。

```sh
python -m unittest discover -s tests -p 'test_release_modules.py' -q
python -m unittest discover -s tests -p 'test_acceptance_runner_failfast.py' -v
python -m unittest discover -s tests -p 'test_device_acceptance_cleanup.py' -v
```

部署专项在导入时禁止外部进程，并在所有部署执行路径用进程内夹具替换
`subprocess.run`；实际读写仅限主机临时目录。夹具验证命令顺序、退出码、路径引用、
日志与文件权限，不启动 ADB 或 Android 工具。第三组测试只运行主机 javac/java。

## 存储门槛

- 候选包必须存在、包名属于所选范围、无重复包、具有 API19 v1 签名且同签名。
- 先只读盘点旧 APK 大小与私有目录 `du -sk`，再计算备份、暂存与安装峰值预算。
- 主机预算：旧 APK 总量 + 私有状态归档预算 + 64 MiB 余量。
- 私有状态归档预算：每包 `2 × du 字节数 + 1 MiB`，不以乐观压缩率估算。
- 设备预算：旧 APK 副本 + 私有状态归档 + 候选暂存 + 安装预算。
  安装预算为各候选 `APK 大小 + 2 × ZIP 条目解压大小`，覆盖安装复制、解压和优化的估计开销。
- 分别查询备份路径、暂存路径和 `/data`；尚未创建的路径查询最近已有父目录。
  同文件系统合并需求，取较小的观测可用量，每个文件系统预留 64 MiB。
- 使用 `df -Pk` 的固定 KiB 单位；未知格式、错误或缺失数字立即中止，绝不当成无限容量。
- 初次容量检查在远端 mkdir/cp/push、主机 pull 和 force-stop 之前；暂存后、安装前再次检查。
  后续检查仅计剩余写入需求，已占用的副本已反映在可用空间中。

这是保守估算，不是磁盘空间预留。并发写入、稀疏文件、异常数量的小文件、系统安装器
额外开销或自定义 `/data/app` 挂载仍需实机盘点。传输及归档的实际失败也按失败路径处理。

## 隔离暂存与备份

- 每次运行使用时间戳加随机后缀，避免同秒覆盖历史备份或固定暂存文件。
- 主机备份目录 0700；日志、已拉取 APK 和私有状态文件 0600。
- 远端回滚材料保留在本轮私有备份目录（0700），文件 0600。
- APK 暂存独立放在 `/data/local/tmp/xb-stage-<本轮标识>/`，目录 0755、APK 0644，
  让 PackageManager 读取候选而不暴露私有状态归档。
- SHA-256 按独立字段精确匹配；远端旧 APK 副本同样校验，不只记录 hash 命令成功。
- 先完成所有暂存与静止状态备份，再按 provider 在前、core 在后的顺序安装。
- 无候选时仍是 `live-provisional` 备份，不 force-stop，不暂存，不安装。
  显式 `--packages` 继续限制盘点、备份与静止范围。

## 部分失败与恢复依据

`backup-<本轮标识>/journal.json` 使用 0600 临时文件、flush/fsync 和原子替换。
关键命令执行前先记录意图，异常、超时及 Ctrl-C 保留失败阶段和异常类型。
每包安装状态分为：

- `attempted`：已准备发出安装，结果未知；含超时后设备可能已发生变化的情况。
- `command-succeeded`：PackageManager 回报成功，但后续路径/hash 仍未验证。
- `verified`：路径和已安装 APK hash 已读回一致，才进入 `installed` 列表。

失败后停止后续安装。清理只逐个删除本轮已尝试 push 的暂存文件，再用 rmdir 删除
确认由本轮创建的空暂存目录；保留全部 APK、状态备份和失败记录。清理逐项尽力完成，
失败单独记录，不覆盖原始异常；安装全部成功但清理失败仍以非成功退出。
目录创建超时等归属未确认情况只列出待检查路径，不递归删除。

`recovery` 记录可能已停止的包、每个安装尝试及其备份、无旧备份的新包、残留暂存路径。
父代理复核补充：顶层 `activation_required` 在任何 force-stop 尝试后为 true，成功安装也保留。
`status=complete` 只代表备份、安装读回和暂存清理完成，不代表服务运行或监听已恢复。
初次预检失败、纯在线备份等没有停止尝试的路径为 false；false 也不是设备运行状态证明。
后续人工处理顺序：

1. 先读取 `failure`、`quiesce_attempted`、`install_attempts` 和 `recovery`，不要只看 `installed`。
2. 核对所有已尝试包的当前版本和 hash；将未读回/超时标记视为结果未知。
3. 对旧包核对 `apk_verified`、`state_verified`、本地/远端路径及 hash；备份中为 false 的项目
   保持未验证，不当成完整恢复点。新增包明确没有旧 APK/状态备份。
4. 结合版本降级限制、签名、私有数据迁移和 UID/GID 制定恢复顺序；不盲目覆盖私有数据。
5. 完成核对后再决定恢复服务或重新部署。脚本不自动卸载、降级、启动 Activity/Service 或重启。

`state_consistency=partially-quiesced` 标记停止过程中断；`quiesced` 只说明 force-stop
批次完成，归档完整性仍以各行的 `state_verified` 为准。
SIGKILL、主机断电或持续日志磁盘故障可能仅留下命令前的意图记录；应以未知结果处理。
自动原地回滚、重启后自动续跑、跨主机部署互斥及设备恢复验收不在此次实现中。

## 回归覆盖

空间不足（主机、设备、暂存路径）、同/不同文件系统预算、两次复检、df/du/路径/hash
异常格式、重复候选、范围限制、签名迁移、备份副本与归档 hash、pull/push 失败、
部分静止、第二包安装失败、安装实际变更后超时、安装成功但读回失败、Ctrl-C、
进程启动失败、清理失败、日志原子替换失败、记录异常时再次遇到磁盘错误、首次安装无旧备份、
暂存可读权限及私有备份隔离，均有主机断言。
