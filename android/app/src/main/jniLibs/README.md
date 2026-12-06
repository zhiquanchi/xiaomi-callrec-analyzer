# MNN 原生库

MNN 原生库体积较大，不提交到 Git；使用 `scripts/setup_native.sh` 编译并放到
`android/app/src/main/jniLibs/arm64-v8a/`。脚本固定到已验证的 MNN commit，并使用
`-Wl,-z,max-page-size=16384` 编译以下库：

```text
libMNN.so
libMNN_Express.so
libllm.so
```

应用的 `libmnn_jni.so` 由 Android CMake 构建，同样启用 16 KB ELF LOAD 对齐。
脚本会检查 MNN 库的每个 LOAD 段；构建 APK 后还应验证所有打包库与 APK ZIP 对齐：

```bash
$ANDROID_NDK/toolchains/llvm/prebuilt/*/bin/llvm-readelf -l path/to/library.so
$ANDROID_HOME/build-tools/36.1.0/zipalign -c -P 16 -v 4 android/app/build/outputs/apk/debug/app-debug.apk
```

模型同样不随仓库提交：MNN 使用 ModelScope/HF 的 `taobao-mnn/Qwen2.5-1.5B-Instruct-MNN`，
放到应用私有目录 `files/models/mnn-qwen/`；LiteRT 回退模型为 `litert-community/MiniCPM5-1B`。
