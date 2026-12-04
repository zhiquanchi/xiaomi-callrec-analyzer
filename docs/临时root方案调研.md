# Mi 10 Ultra（cas）临时 root 可行性调研

探测时间：2026-12-04　设备：Xiaomi M2007J1SC（cas），HyperOS 1.0.4.0.TJJCNXM / Android 13 / SDK 33
内核：4.19.157-perf-g19050d39787c（2024-06-05 构建，安全补丁 2024-03-01）

## 设备安全状态

| 项 | 值 |
| --- | --- |
| Bootloader | 锁定（`fastboot getvar unlocked` → no，`ro.boot.flash.locked=1`，verifiedboot green） |
| SELinux | Enforcing |
| su | 不存在（`/system/bin/su`、`/system/xbin/su` 均无） |
| adb shell | uid 2000，仅 sdcard_rw/sdcard_r 等组 |
| 内核配置 | `CONFIG_USER_NS` 未开启，`CONFIG_MODULES=y`、`MODULE_SIG_FORCE` 未开、KASLR 开启 |

## 免解锁临时 root 的三条主流路线，逐条实测

### 1. 小米 mqsas 服务提权（`miui.mqsas.IMQSNative`）

- `service list` 中存在该服务，`mqsasd` 以 root 运行。
- `service call miui.mqsas.IMQSNative 21 ...` 返回 `Service ... does not exist`。
- logcat 给出原因：`E mqsasd : calling_uid == 2000` —— 服务端显式拒绝 shell(uid 2000) 调用，
  这条 2026 年最常用的小米免 BL 提权链在本 ROM 上已被封堵（即便 SELinux permissive 也无效）。

### 2. Qualcomm ABL cmdline 注入（`fastboot oem set-gpu-preemption ...`）

- `fastboot oem set-gpu-preemption 0 androidboot.selinux=permissive` → `FAILED (remote: 'unknown command')`
- `fastboot oem set-hw-fence-value ...` → 同样 `unknown command`
- 该机 ABL 为 2020 年版本，根本没有这两个 OEM 命令，无法注入 `androidboot.selinux=permissive`。

### 3. 2026 年通用内核漏洞（GhostLock / DirtyFrag）

- GhostLock（CVE-2026-43499）：根因在 `rt_mutex_start_proxy_lock()` 的 proxy-lock 回滚路径，
  proxy execution 是 6.16+ 才进入主线的代码，4.19 不存在该路径，不受影响。
- DirtyFrag（CVE-2026-43284）：依赖 `MSG_SPLICE_PAGES`（6.5+）经 UDP/ESP 写入 page cache，
  4.19 的 UDP/ESP 发送路径没有该 splice 能力。
- 其余 2026 年公开链（CVE-2026-98260 等）均要求 5.7+ 内核，4.19 不适用。

结论：这台机器没有可直接使用的公开临时 root 方案。

## 可行替代路线

| 路线 | 代价 | 风险 | 说明 |
| --- | --- | --- | --- |
| 官方 Mi Unlock + Magisk | 清空数据，需小米账号绑定 168h | 中 | 出厂 MIUI 后升级澎湃的机器常见「卡 144」，成功率不确定 |
| 9008 免授权深刷解锁 | 清空数据（或按工具而定） | 中高（可救砖） | 865 属于「888 及以前」，社区资料称支持免授权 9008；需 Windows 工具或 bkerler/edl + cas firehose |
| 维持现状 | 无 | 无 | 通话录音目录 shell 可读，已备份 181 条 / 75 MB 到 `data/raw/call_rec_cas/` |

## 已做的备份

`adb pull /storage/emulated/0/MIUI/sound_recorder/call_rec` → `data/raw/call_rec_cas/`（181 个 mp3，75 MB）。