# 景兆 HERMES 管家 App 2.8

原生 Java Android 工程（`com.zhaofan.hermes`），VIZOR 玻璃莫比乌斯核心与原生 HUD、离线语音、全控无障碍、导航、音乐、记忆与智能体对话。

核心 UI 基于原作者资产：[vizor-hermes-suite](https://github.com/sjq148632-ai/vizor-hermes-suite)（MIT，见 `app/assets/VIZOR-LICENSE.txt`）。

## 构建

```bash
# 方式一（推荐）：Gradle，自动下载 sherpa-onnx AAR 与 kotlin-stdlib
export ANDROID_HOME=/path/to/android-sdk   # 需 platform 34 / build-tools 34.0.0
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk

# 方式二：保留的原手工构建脚本，已去除个人机器硬编码路径
export ANDROID_HOME=/path/to/android-sdk
bash app/build.sh
# 产物：app/out/Hermes-Jingzhao-2.8.apk
```

`sherpa-onnx-1.12.34.aar` 约 46 MB，构建时自动从官方 Release 下载到 `app/build/libs/`，不入库。仅打包 `arm64-v8a` 与 `armeabi-v7a` 原生库。

## 资产说明

大模型与音效/音乐资产按 `.gitignore` 由本机放置，不入库：

| 本地目录 | 用途 |
| :--- | :--- |
| `app/assets/asr-zh/` | sherpa-onnx 离线中文识别模型（`encoder.int8.onnx` 等） |
| `app/assets/tts/` | sherpa-onnx 离线中文语音模型（`vits-zh-hf-fanchen-C.onnx`） |
| `app/assets/sfx/` | 粒子/开机等提示音（缺失时自动静音降级） |
| `app/assets/music/` | 本地音乐 |
| `app/assets/fonts/NotoSansSC.ttf` | 中文正文字体（缺失时降级为系统默认；`Orbitron.ttf` 已随库提供） |

未放置模型时，语音识别与播报自动降级到系统识别 / 系统 TTS / 云接口，应用仍可正常安装使用。

## 本次修复

- 真实 Java 源码接入 Gradle 源集（`app/src`、`app/res`、`app/assets`、`app/AndroidManifest.xml`），此前游离于构建之外。
- 核心默认色阶修正为 **OBSIDIAN**（与原套件一致），接入 OBSIDIAN / PAPER / DIM 三档切换（菜单「核心色阶」），无 WebGL 降级时仍响应色阶协议。
- 修复流式对话线程可见性（`volatile gen/coreReady/streamConn`）与 HTTP 连接/Reader 泄漏，补齐流式 `usage.total_tokens` 统计。
- 修复 `app/build.sh` 的个人路径硬编码，补齐 `Orbitron.ttf` HUD 字体与 `.gitignore`。

## 智能体接入

应用内「设置」填任意 OpenAI 兼容 `/v1/chat/completions` 地址、API key 与模型名即可；留空或开本地模式则走本地管家内核。可选 MiniMax Speech 云音色与 sherpa-onnx 离线中文语音。
