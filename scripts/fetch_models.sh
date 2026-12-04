#!/usr/bin/env bash
# 下载运行所需模型（默认约 1 GB）
#   models/mnn-qwen/          Qwen2.5-1.5B-Instruct-MNN（默认 LLM）
#   models/sensevoice/        SenseVoice Small int8（ASR）
#   models/litert-minicpm/    MiniCPM5-1B LiteRT（可选回退，--with-litert）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MODELS="$ROOT/models"
WITH_LITERT=0
[ "${1:-}" = "--with-litert" ] && WITH_LITERT=1

mkdir -p "$MODELS"

echo "==> Qwen2.5-1.5B-Instruct-MNN (~786 MB)"
mkdir -p "$MODELS/mnn-qwen"
for f in config.json llm_config.json llm.mnn llm.mnn.weight tokenizer.mtok; do
  [ -s "$MODELS/mnn-qwen/$f" ] || {
    echo "  -> $f"
    curl -fL --retry 3 -o "$MODELS/mnn-qwen/$f" \
      "https://huggingface.co/taobao-mnn/Qwen2.5-1.5B-Instruct-MNN/resolve/main/$f"
  }
done

echo "==> SenseVoice Small int8 (~155 MB 压缩包)"
if [ ! -d "$MODELS/sensevoice" ]; then
  curl -fL --retry 3 -o "$MODELS/sensevoice.tar.bz2" \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2"
  mkdir -p "$MODELS/sensevoice"
  tar -xjf "$MODELS/sensevoice.tar.bz2" -C "$MODELS/sensevoice" --strip-components=1
fi

if [ "$WITH_LITERT" = "1" ]; then
  echo "==> MiniCPM5-1B LiteRT (~793 MB，可选)"
  mkdir -p "$MODELS/litert-minicpm"
  [ -s "$MODELS/litert-minicpm/minicpm_wi4b32_wi8_afp32_gpu_opt.litertlm" ] || \
    curl -fL --retry 3 -o "$MODELS/litert-minicpm/minicpm_wi4b32_wi8_afp32_gpu_opt.litertlm" \
      "https://huggingface.co/litert-community/MiniCPM5-1B/resolve/main/minicpm_wi4b32_wi8_afp32_gpu_opt.litertlm"
fi

du -sh "$MODELS"/* 2>/dev/null
echo "完成。接着：scripts/install_to_device.sh"
