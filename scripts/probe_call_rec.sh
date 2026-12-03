#!/usr/bin/env bash
# 探测手机端通话录音位置与可访问性（只读）
set -uo pipefail
ADB=${ADB:-adb}
echo "== 设备"; $ADB devices -l
echo; echo "== 系统"; $ADB shell 'getprop ro.product.marketname; getprop ro.build.version.release; getprop ro.mi.os.version.name'
echo; echo "== shell 身份"; $ADB shell id
echo; echo "== 候选目录"
for d in /storage/emulated/0/MIUI/sound_recorder /storage/emulated/0/MIUI/sound_recorder/call_rec \
         /storage/emulated/0/Recordings /storage/emulated/0/CallRecord; do
  printf '%-55s ' "$d"
  $ADB shell "[ -d '$d' ] && echo 存在 || echo 不存在"
done
echo; echo "== 通话录音统计"
$ADB shell "ls /storage/emulated/0/MIUI/sound_recorder/call_rec | wc -l; du -sh /storage/emulated/0/MIUI/sound_recorder/call_rec"
echo; echo "== 文件名样本"
$ADB shell "ls /storage/emulated/0/MIUI/sound_recorder/call_rec | head -3"
