#!/usr/bin/env bash
# 安装 APK 并把模型推进应用私有目录
# 前置：手机已开 USB 调试并 adb devices 可见；已执行 fetch_models.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PKG="com.zeerd.callrecai"
APK="$ROOT/android/app/build/outputs/apk/debug/app-debug.apk"
MODELS="$ROOT/models"

[ -f "$APK" ] || { echo "缺少 APK，请先 cd android && ./gradlew assembleDebug"; exit 1; }
[ -d "$MODELS" ] || { echo "缺少模型，请先执行 scripts/fetch_models.sh"; exit 1; }

echo "==> 安装 APK"
adb install -r "$APK"

echo "==> 授予「所有文件访问」权限"
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow

echo "==> 推送 LLM（Qwen2.5-1.5B MNN）"
adb shell "run-as $PKG mkdir -p /data/data/$PKG/files/models/mnn-qwen"
for f in config.json llm_config.json llm.mnn llm.mnn.weight tokenizer.mtok; do
  echo "  -> $f"
  adb shell "run-as $PKG sh -c 'cat > /data/data/$PKG/files/models/mnn-qwen/$f'" < "$MODELS/mnn-qwen/$f"
done

echo "==> 推送 ASR（SenseVoice）"
SRC=$(find "$MODELS/sensevoice" -maxdepth 2 -name "model.int8.onnx" | head -1)
if [ -n "$SRC" ]; then
  DIR=$(dirname "$SRC")
  adb shell "run-as $PKG mkdir -p /data/data/$PKG/files/models/SenseVoiceSmall"
  adb shell "run-as $PKG sh -c 'cat > /data/data/$PKG/files/models/SenseVoiceSmall/model.int8.onnx'" < "$DIR/model.int8.onnx"
  adb shell "run-as $PKG sh -c 'cat > /data/data/$PKG/files/models/SenseVoiceSmall/tokens.txt'" < "$DIR/tokens.txt"
else
  echo "  ! 没找到 model.int8.onnx，跳过 ASR"
fi

if [ -d "$MODELS/litert-minicpm" ]; then
  echo "==> 推送 LiteRT 回退模型"
  adb shell "run-as $PKG mkdir -p /data/data/$PKG/files/models/llm-minicpm5-1b"
  adb shell "run-as $PKG sh -c 'cat > /data/data/$PKG/files/models/llm-minicpm5-1b/minicpm_wi4b32_wi8_afp32_gpu_opt.litertlm'" \
    < "$MODELS/litert-minicpm/minicpm_wi4b32_wi8_afp32_gpu_opt.litertlm"
fi

echo "==> 校验"
adb shell "run-as $PKG ls -l /data/data/$PKG/files/models/mnn-qwen /data/data/$PKG/files/models/SenseVoiceSmall"
echo "完成。启动 App 即可看到通话录音列表。"
