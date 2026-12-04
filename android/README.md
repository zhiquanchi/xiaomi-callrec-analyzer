# 通话录音分析（Android）

在手机上离线分析系统录音机产生的通话录音：**VAD 切段 → 本地 ASR 转写 → 本地 LLM 出意图/大纲**，不上传云端。

## 来源

基于开源项目 [zeerd/Real-timeTranscription](https://github.com/zeerd/Real-timeTranscription)（MIT）改造，
保留其 VAD / sherpa-onnx ASR / LiteRT-LM 推理链路与模型管理，新增「通话录音文件批量分析」能力。

新增代码集中在 `app/src/main/java/com/zeerd/real_timetranscriptionapp/callrec/`：

| 文件 | 作用 |
|---|---|
| `CallRecord.kt` | 通话录音与分析结果的数据模型 |
| `CallRecordScanner.kt` | 扫描 `MIUI/sound_recorder/call_rec`，解析「联系人(号码)_时间.mp3」 |
| `AudioFileDecoder.kt` | MediaCodec 流式解码 mp3 → 16kHz 单声道 float PCM（边解码边重采样，避免 OOM） |
| `CallTranscriber.kt` | 512 采样一帧喂 Silero VAD，切段后逐段 ASR |
| `CallAnalyzer.kt` | 组装提示词调用本地 LLM，解析 JSON；LLM 不可用时用关键词规则兜底 |
| `CallRecordStore.kt` | 分析结果持久化到应用私有目录 |
| `CallRecController.kt` | 扫描 / 批量分析队列 / 进度 / CSV 导出 |
| `CallRecScreen.kt` | 列表页、详情页、权限引导 |

同时对上游 `LocalLlmManager` 增加了通用的 `analyzeCall(systemPrompt, prompt)` 入口。

滑动多选使用现成组件库 [Mironlive/swipe-select-compose](https://github.com/Mironlive/swipe-select-compose)（JitPack，
`com.github.Mironlive:swipe-select-compose:0.1.0`），没有自己造手势逻辑。

## 使用方式（不做全量自动分析）

- 列表只展示扫描结果，**不会自动分析任何录音**；
- 每条未分析的录音右侧有「分析这一条」按钮，点它只处理这一条；
- 点进详情页也可以「开始分析 / 重新分析」，同样只处理当前这一条；
- **滑动多选**：长按任意一条并向下/向上拖动，手指扫过的录音会连续选中（自动滚动到屏幕边缘）；
  也可点顶部「选择」图标进入选择模式后逐条勾选；勾选后可批量**删除**录音（带二次确认，文件永久删除）；
- 分析结果自动保存在应用私有目录，可一键导出 CSV。

## 推理框架选型

对比了三个后端（同机同提示词）：

| 后端 | 模型 | 总耗时 | JSON 成功率 |
|---|---|---|---|
| LiteRT-LM（GPU） | MiniCPM5-1B | 22–36 s | 不稳定 |
| llama.cpp（CPU） | MiniCPM5-1B GGUF | 69.8 s | 差 |
| **MNN-LLM（CPU）** | **Qwen2.5-1.5B** | **23.4 s** | **稳定** |

最终选择 **MNN-LLM 作为默认后端**（更快、JSON 稳定），LiteRT-LM 保留为回退；
异构协同（CPU/GPU/NPU）的调研与实测见 `docs/推理框架对比基准.md` 末尾。
App 内置 `ChipProbe`：启动时探测 SoC/CPU 簇/GPU/NPU/内存，自动给出「模型规模 + 后端 + 线程数」方案，
设置页展示探测结果；实测 4 线程（仅性能核）优于 8 线程。

## 内存与模型推荐

参考主流端侧框架（PocketPal / Google AI Edge Gallery / Off Grid AI）的做法，按设备实际可用内存推荐模型规模：

- `ModelMemoryAdvisor` 读取 `ActivityManager.MemoryInfo`（totalMem / availMem / lowMemory / isLowRamDevice）；
- 预算 = min(可用内存 × 65%, 总内存 × 45%)，据此给出 0.5B / 1B / 2B / 3–4B 的推荐；
- 设置页顶部显示「设备内存与模型建议」，当前模型超出预算时给出警告；
- 引擎闲置 2 分钟自动 `Engine.close()`，系统 `onTrimMemory` 时立即释放。

## 边转写边判意图

- 转写过程中每 +60 字、间隔 ≥1.2s，用同一个本地 LLM 跑一次「意图短语」推理（输出限 48 token）；
- 结果实时显示为「初步判断：…」，列表行也会跟着变；
- 只是猜测，最终分析完成会以完整 JSON 结果覆盖；删除/停止会同时取消该增量任务。
- 说明：单模型同时做 ASR+意图（Qwen2.5-Omni / MiniCPM-o 等）体积 3B+，8GB 手机上不现实，
  当前用「流式 ASR + 增量小推理」达到同样体验。

## 流式转写与中途取消

- ASR 每识别完一段就把累计文本推给 UI：详情页实时显示「正在转写（实时）」+ 已识别字数，列表行显示「转写中：…」；
- 分析中底部按钮变为「停止」；「删除录音」在分析中也可用，确认后先取消任务再删文件；
- 取消后不会再调用 LLM、也不会落库结果；已识别的部分文本随记录一起消失。

## 提示词与意图表

- 提示词只给 **JSON 字段定义**，不含任何示例输出（few-shot 会让 1B 模型整段照抄，
  之前把「阿里云回访」识别成「通知快递已放到驿站」就是这么来的）；
- `intent` 由模型自主判断，不受固定枚举限制；
- App 维护一张自学习 **意图表**（`files/callrec/intents.json`）：每次分析后按措辞归并计数，
  下次分析把常用意图作为「可复用词汇」放进提示词，模型可复用也可新增，措辞会逐渐收敛；
- 分类做同义词归一（电信服务→运营商、金融→银行金融…），未知分类保留原值。

## 权限

通话录音目录属主是 MediaProvider，普通应用要用 **「所有文件访问」**（`MANAGE_EXTERNAL_STORAGE`）
才能用 File API 直读。首次进入会引导跳转系统授权页；也可用 adb 授权：

```bash
adb shell appops set com.zeerd.callrecai MANAGE_EXTERNAL_STORAGE allow
```

## 模型（不随 APK 打包）

| 模型 | 用途 | 大小 | 来源 |
|---|---|---|---|
| SenseVoice Small int8 | 中文语音识别 | ~230 MB | sherpa-onnx asr-models |
| MiniCPM5-1B (LiteRT) | 意图/大纲 | ~1.0 GB | litert-community/MiniCPM5-1B |
| silero_vad.onnx | 语音活动检测 | ~2 MB | 已打包在 assets |

可在应用「设置」页下载，或把模型推到应用私有目录：

```bash
adb push <模型> /sdcard/Download/
adb shell run-as com.zeerd.callrecai cp /sdcard/Download/<模型> files/models/<模型目录>/
```

## 界面

- 主色 #4F63FF（通话蓝）+ #00A6A9（青绿）渐变，圆角卡片（18–22dp），支持浅色/深色；
- **拇指区优先**：主要操作全部下沉到底部（搜索/筛选/选择/转写导航栏），详情页底部固定「播放 / 分析 / 删除」，
  顶部只保留导出与设置；触控目标 ≥48dp，列表行高 ≥76dp，筛选改为底部弹层；
- 顶部统计卡展示总条数、已分析数量和进度条；
- 列表卡片带头像首字母、分类彩色徽标、时长/号码、意图预览，未分析条目右侧一键「分析这一条」；
- 详情页：渐变意图卡 + 摘要/大纲/待办/转写分卡展示，底部播放、重新分析、删除；
- 应用图标改为 AI 主题：渐变底 + Material Symbols `auto_awesome`（星芒/智能），Apache-2.0。

## 构建

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
