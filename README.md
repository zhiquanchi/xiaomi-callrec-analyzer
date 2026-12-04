# 小米通话录音分析（Android）

在手机上分析小米/Redmi 系统录音机产生的**通话录音**：流式转写 → 意图 → 大纲。默认全程离线；也可以按需接入 OpenAI 兼容的远程大模型。

> 当前实现基于 [zeerd/Real-timeTranscription](https://github.com/zeerd/Real-timeTranscription)（MIT）改造，
> 保留其 VAD / sherpa-onnx / LiteRT 链路，新增「通话录音扫描 + 本地/远程 LLM 分析」模块。

## 功能

- 扫描 `MIUI/sound_recorder/call_rec/`（需「所有文件访问」权限），不自动分析，由用户逐条选择
- 本地推理：ASR 用 **sherpa-onnx SenseVoice**，意图/大纲用 **MNN-LLM（Qwen2.5-1.5B）**，LiteRT 作为回退
- **远程大模型（可选）**：设置页填 OpenAI 兼容的 Base URL / API Key / 模型名（DeepSeek、OpenAI、通义、局域网 Ollama 等），最终分析走远程并跳过本地 LLM 加载；转写仍在手机本地完成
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

## 快速开始（3 条命令）

原生库和模型约 1 GB，不随仓库提交，脚本会自动搞定：

```bash
export ANDROID_HOME=/path/to/android-sdk
export ANDROID_NDK=$ANDROID_HOME/ndk/27.2.12479018
export JAVA_HOME=/path/to/jdk17

scripts/setup_native.sh          # 1. 拉取固定版本的 MNN 并编译原生库
scripts/fetch_models.sh          # 2. 下载 Qwen2.5-1.5B-MNN + SenseVoice
cd android && ./gradlew assembleDebug && cd ..
scripts/install_to_device.sh     # 3. 装 APK + 推模型 + 授权
```

详细步骤与排错见 [docs/BUILD.md](docs/BUILD.md)。

## 模型

| 用途 | 模型 | 大小 |
|---|---|---|
| ASR | SenseVoice Small int8（sherpa-onnx） | 239 MB |
| LLM（默认） | Qwen2.5-1.5B-Instruct-MNN | 786 MB |
| LLM（回退） | MiniCPM5-1B（LiteRT） | 793 MB |
| VAD | silero_vad.onnx（打包在 APK） | 2 MB |

## 远程大模型（可选）

设置 → **远程大模型**：

1. 打开「使用远程模型」，填 **Base URL**、**API Key**、**模型名**，点「测试连接」验证；
2. 预置了 DeepSeek / OpenAI / 局域网 Ollama 三个快捷项，也可以填任意 OpenAI 兼容端点
   （通义、Moonshot、vLLM、LM Studio……）；
3. 开启后最终分析走远程，不再加载本地 0.8 GB LLM；ASR 仍在手机本地完成。

需要注意：

- 转写文本会发送到所填地址；API Key 只保存在本机 SharedPreferences
- 支持 `http://` 局域网端点（如 `http://192.168.1.10:11434/v1`），公网服务请用 `https`
- 远程失败时该条自动回退到规则分析，结果卡片的来源标签会显示「远程模型 / 本地模型 / 规则」
- 「边转写边猜意图」始终用本地模型，避免每 1.2 秒请求一次远程 API

实现使用开源的 [openai-kotlin](https://github.com/Aallam/openai-kotlin)（MIT）+ OkHttp 引擎。

## 实测（Mi 10 Ultra / 骁龙 865 / 8 GB）

- 单条 2 分钟通话：ASR 约 5 s，LLM 约 11 s（4 线程）
- 对比：LiteRT+MiniCPM5-1B 约 36 s 且 JSON 不稳定；llama.cpp CPU 约 70 s
- 详见 [docs/推理框架对比基准.md](docs/推理框架对比基准.md)

## 权限说明

读取通话录音需要「所有文件访问」（`MANAGE_EXTERNAL_STORAGE`）；录音机自带的转写结果受签名校验保护，
第三方 App 无法直接读取（调研见 [docs/系统转写调研.md](docs/系统转写调研.md)）。

## License

MIT，见 [android/LICENSE](android/LICENSE)（原项目版权归 Charles Chan）。
