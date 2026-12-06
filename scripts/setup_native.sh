#!/usr/bin/env bash
# 编译 MNN-LLM 原生库并放到 Android 工程里
# 依赖：git、cmake(>=3.18)、Android NDK r27（与 app/build.gradle.kts 的 ndkVersion 一致）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MNN_COMMIT="6b44e230d3aef190f4a68b62199217c275a05b3a"   # 验证过的版本，避免 master 漂移
WORK="${WORK:-$ROOT/.build/mnn}"
OUT="$ROOT/android/app/src/main/jniLibs/arm64-v8a"

: "${ANDROID_NDK:?请先 export ANDROID_NDK=/path/to/ndk/27.x}"
CMAKE_BIN="${CMAKE_BIN:-cmake}"

echo "==> 1/4 获取 MNN 源码 ($MNN_COMMIT)"
mkdir -p "$WORK"
if [ ! -d "$WORK/.git" ]; then
  git clone https://github.com/alibaba/MNN.git "$WORK"
fi
git -C "$WORK" fetch --depth 1 origin "$MNN_COMMIT"
git -C "$WORK" checkout -q "$MNN_COMMIT"

echo "==> 2/4 配置 CMake（arm64-v8a, LLM, 16 KB ELF 对齐）"
"$CMAKE_BIN" -S "$WORK" -B "$WORK/build-android" \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384 \
  -DMNN_BUILD_SHARED_LIBS=ON -DMNN_SEP_BUILD=ON -DMNN_BUILD_LLM=ON \
  -DMNN_LOW_MEMORY=ON -DMNN_ARM82=ON -DMNN_SUPPORT_TRANSFORMER_FUSE=ON \
  -DMNN_BUILD_TOOLS=OFF -DMNN_BUILD_TEST=OFF -DMNN_BUILD_DEMO=OFF \
  -DMNN_BUILD_BENCHMARK=OFF -DMNN_BUILD_CONVERTER=OFF -DMNN_BUILD_OPENCV=OFF

echo "==> 3/4 编译 MNN + Express + llm"
"$CMAKE_BIN" --build "$WORK/build-android" --target MNN MNN_Express llm -j"$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)"

echo "==> 4/4 拷贝并检查 16 KB ELF LOAD 对齐：$OUT"
mkdir -p "$OUT"
cp "$WORK/build-android/OFF/arm64-v8a/libMNN.so" "$OUT/"
cp "$WORK/build-android/OFF/arm64-v8a/libllm.so" "$OUT/"
cp "$WORK/build-android/express/OFF/arm64-v8a/libMNN_Express.so" "$OUT/"

READELF_BIN="${READELF_BIN:-$(find "$ANDROID_NDK/toolchains/llvm/prebuilt" -path '*/bin/llvm-readelf' -type f -print -quit)}"
if [ -x "$READELF_BIN" ]; then
  for lib in "$OUT"/libMNN.so "$OUT"/libMNN_Express.so "$OUT"/libllm.so; do
    alignments=$("$READELF_BIN" -l "$lib" | awk '$1 == "LOAD" { print $NF }')
    while IFS= read -r alignment; do
      [ -n "$alignment" ] || continue
      value=$(printf '%d' "$alignment")
      if [ "$value" -lt 16384 ]; then
        echo "错误：$lib 含有未按 16 KB 对齐的 LOAD 段 ($alignment)" >&2
        exit 1
      fi
    done <<< "$alignments"
  done
else
  echo "警告：找不到 llvm-readelf，跳过 ELF 对齐检查" >&2
fi
ls -lh "$OUT"
echo "完成。现在可以 cd android && ./gradlew assembleDebug"
