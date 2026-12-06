# 从零构建与运行

## 0. 环境

- macOS / Linux，JDK 17
- Android SDK（platform 36.1、build-tools 36.1）
- Android NDK r27（`27.2.12479018`，与 `android/app/build.gradle.kts` 一致）
- cmake ≥ 3.18、git、curl
- 一台 arm64 Android 手机（小米/Redmi），开启 USB 调试

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
export ANDROID_NDK=$ANDROID_HOME/ndk/27.2.12479018
echo "sdk.dir=$ANDROID_HOME" > android/local.properties
```

## 1. 编译 MNN 原生库（约 5–10 分钟）

```bash
scripts/setup_native.sh
```

脚本会拉取固定版本的 MNN（`6b44e23`），用 NDK 编译出
`libMNN.so / libllm.so / libMNN_Express.so`，并拷到
`android/app/src/main/jniLibs/arm64-v8a/`。构建时传入
`-Wl,-z,max-page-size=16384`，并检查所有 MNN ELF `LOAD` 段至少按 16 KB 对齐；
应用自己的 `libmnn_jni.so` 也由 CMake 使用同一链接参数构建。

## 2. 下载模型（约 1 GB）

```bash
scripts/fetch_models.sh            # Qwen2.5-1.5B-MNN + SenseVoice
scripts/fetch_models.sh --with-litert   # 额外下载 MiniCPM5-1B（回退用）
```

## 3. 编译 APK

```bash
cd android && ./gradlew assembleDebug
```

产物：`android/app/build/outputs/apk/debug/app-debug.apk`

## 4. 安装并推送模型

```bash
scripts/install_to_device.sh
```

它会：安装 APK → 授予「所有文件访问」→ 把 LLM/ASR 模型推进应用私有目录。
模型较大，USB 传输约 1–2 分钟。

## 5. 使用

打开 App → 列表来自 `MIUI/sound_recorder/call_rec/` → 点某条右侧「✨」单条分析（不自动全量分析）。
流式转写过程中会实时显示文字和「初步判断：…」，可随时停止或删除。

## 常见问题

| 现象 | 处理 |
|---|---|
| 列表为空且提示无权限 | 设置里给「所有文件访问」，或 `adb shell appops set com.zeerd.callrecai MANAGE_EXTERNAL_STORAGE allow` |
| 提示缺少 MNN 模型 | 重新执行 `scripts/install_to_device.sh` |
| 分析很慢 | 查看设置页「芯片架构与运行方案」，确认线程数/后端；低端机建议只用规则模式 |
| Gradle 拉不到依赖 | 在 `android/settings.gradle.kts` 里换用可达的 Maven 镜像 |
