# 小米通话录音分析（Android）

在手机上离线分析小米/Redmi 系统录音机产生的**通话录音**：流式转写 → 意图 → 大纲，全程不联网。

> 当前实现基于 [zeerd/Real-timeTranscription](https://github.com/zeerd/Real-timeTranscription)（MIT）改造，
> 保留其 VAD / sherpa-onnx / LiteRT 链路，新增「通话录音扫描 + 本地 LLM 分析」模块。

## 功能

- 扫描 `MIUI/sound_recorder/call_rec/`（需「所有文件访问」权限），不自动分析，由用户逐条选择
- 本地推理：ASR 用 **sherpa-onnx SenseVoice**，意图/大纲用 **MNN-LLM（Qwen2.5-1.5B）**，LiteRT 作为回退
- **流式转写**：边转写边显示文字，并实时给出「初步判断：…」
- 分析中可随时**停止**或**删除**（删除会同时中止 ASR 与后续意图分析）
- 自学习**意图表**：模型自主决定意图措辞，常用意图可复用，措辞逐渐收敛
- 提示词只给 JSON 字段定义、无示例（避免 1B 级模型照抄示例）
- **芯片探测**：读取 SoC/CPU 簇/GPU/NPU/内存，自动决定模型规模、后端与线程数
- 拇指区优先的 UI（底部导航、卡片列表、骨架屏）、滑动多选、批量删除

## 目录

```
android/                 Android 工程（Kotlin + Compose）
  app/src/main/java/.../callrec/   核心：扫描/解码/转写/分析/意图表/芯片探测
scripts/probe_call_rec.sh          adb 探测录音位置
docs/                              录音位置、硬件与模型选型、推理框架基准
```

## 构建

```bash
cd android
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug
```

原生库（MNN）与模型文件不随仓库提交，见 [android/app/src/main/jniLibs/README.md](android/app/src/main/jniLibs/README.md)。

## 模型

| 用途 | 模型 | 大小 |
|---|---|---|
| ASR | SenseVoice Small int8（sherpa-onnx） | 239 MB |
| LLM（默认） | Qwen2.5-1.5B-Instruct-MNN | 786 MB |
| LLM（回退） | MiniCPM5-1B（LiteRT） | 793 MB |
| VAD | silero_vad.onnx（打包在 APK） | 2 MB |

## 实测（Mi 10 Ultra / 骁龙 865 / 8 GB）

- 单条 2 分钟通话：ASR 约 5 s，LLM 约 11 s（4 线程）
- 对比：LiteRT+MiniCPM5-1B 约 36 s 且 JSON 不稳定；llama.cpp CPU 约 70 s
- 详见 [docs/推理框架对比基准.md](docs/推理框架对比基准.md)

## 权限说明

读取通话录音需要「所有文件访问」（`MANAGE_EXTERNAL_STORAGE`）；录音机自带的转写结果受签名校验保护，
第三方 App 无法直接读取（调研见 [docs/系统转写调研.md](docs/系统转写调研.md)）。

## License

MIT，见 [android/LICENSE](android/LICENSE)（原项目版权归 Charles Chan）。
