# 项目环境（探测于 2026-12-03）

## 主机
- macOS，Apple M5，16 GB 统一内存，磁盘可用 ~138 GB
- 默认 shell: fish；工作目录即本仓库

## 工具链
- adb 1.0.41 (platform-tools 37.0.1)，路径 /opt/homebrew/bin/adb
- ffmpeg/ffprobe 已安装（/opt/homebrew/bin）
- uv 管理 Python：`.venv` 为 Python 3.12，依赖见 pyproject.toml（mlx-vlm / mlx-whisper / mlx-lm）
- HuggingFace 缓存已有：mlx-community/whisper-large-v3-turbo、whisper-tiny、Systran/faster-whisper-small

## 手机（adb 已授权）
- Xiaomi 17 Pro Max（2509FPN0BC / popsicle），HyperOS 4.0（V816），Android 17 / SDK 37
- SoC SM8850（骁龙 8 Elite Gen 5）：8 核（6×3.63G + 2×4.61G），15.4 GB RAM，Adreno 840（OpenCL 3.0）
- 本机本地模型上限约 4–5 GB：1B int4 轻松、2B int4 推荐、4B int4 吃紧、8B 不建议（详见 docs/手机硬件与模型选型.md）
- serial: fbe12573，USB 连接，`adb shell` 身份为 shell(uid 2000)，属 sdcard_rw/sdcard_r 组

## 录音位置（实测）
- 通话录音：`/storage/emulated/0/MIUI/sound_recorder/call_rec/`
- 应用录音：`/storage/emulated/0/MIUI/sound_recorder/app_rec/`（7.6 GB）
- 收音机录音：`/storage/emulated/0/MIUI/sound_recorder/fm_rec/`
- 目录属主 uid 10260 = com.android.providers.media.module，权限 2770
- 文件名：`<联系人/号码>(<号码>)_<yyyyMMddHHmmss>.mp3`，mp3 320 kbps
- MediaStore `audio/media` 不索引该目录，`files` 表可查到（relative_path=MIUI/sound_recorder/call_rec/）
