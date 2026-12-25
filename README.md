# 景兆 HERMES 管家 App 2.8

原生 Java Android 工程（`com.zhaofan.hermes`），VIZOR 玻璃莫比乌斯核心与原生 HUD、内置离线中文语音、全控无障碍、导航、音乐、记忆与智能体对话。

核心 UI 与语音方案基于原作者资产：[vizor-hermes-suite](https://github.com/sjq148632-ai/vizor-hermes-suite)（MIT，见 `app/assets/VIZOR-LICENSE.txt`）。

## 构建

```bash
# 方式一（推荐）：Gradle，自动下载 sherpa-onnx AAR 与 kotlin-stdlib
export ANDROID_HOME=/path/to/android-sdk   # 需 platform 34 / build-tools 34.0.0
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk

# 方式二：原手工构建脚本，已去除个人机器硬编码路径
export ANDROID_HOME=/path/to/android-sdk
bash app/build.sh
# 产物：app/out/Hermes-Jingzhao-2.8.apk
```

`sherpa-onnx-1.12.34.aar` 约 46 MB，构建时自动从官方 Release 下载到 `app/build/libs/`，不入库。仅打包 `arm64-v8a` 与 `armeabi-v7a` 原生库。模型与 `bbpe`/`fst` 资产以 `noCompress` 方式打包，首次运行复制到内部存储后常驻。

## 内置中文语音（无需 key、无需联网）

| 链路 | 已内置资产 | 说明 |
| :--- | :--- | :--- |
| 离线 TTS | `app/assets/tts/zh_CN-chaowen-medium.onnx` + 词表/正则（约 20 MB） | Piper 中文男声 int8，22.05 kHz，首块流式合成，默认发声 |
| 离线 ASR | `app/assets/asr-zh/model.int8.onnx` + `tokens.txt` + `bbpe.model`（约 26 MB） | sherpa-onnx 流式 Zipformer2-CTC int8，16 kHz 实时出字 |
| 热词纠错 | `app/assets/hotwords.json` | 原作者 `jingzhao-voice` 的 `exact` 词表（景兆 / Hermes / VIZOR / MiniMax 等） |
| 云音色预设 | `speech-2.8-turbo` · `male-qn-jingying` · speed 1.12 · pitch 0 | 与原套件 `hermes-voice.example.yaml` 一致；设置里填 MiniMax key 即优先流式播放 |

本机若放入更高精度的 `vits-zh-hf-fanchen-C.onnx` 或 transducer 三件套（`encoder/decoder/joiner.int8.onnx`），代码自动优先使用，无需改配置。可选音效与音乐放 `app/assets/sfx/`、`app/assets/music/`（缺失时静音降级）；中文正文字体可放 `app/assets/fonts/NotoSansSC.ttf`。

## 1:1 还原与修复

- 真实 Java 源码接入 Gradle 源集（`app/src`、`app/res`、`app/assets`、`app/AndroidManifest.xml`）。
- 核心默认色阶修正为 **OBSIDIAN**，接入 OBSIDIAN / PAPER / DIM 三档切换；无 WebGL 降级时仍响应色阶协议。
- 目标套件 `OPERATION HERMES` 开机战术简报（`assets/boot.html`，透明覆盖层与核心共用单个 WebGL 上下文）、菜单「休眠时钟」接入核心 `dormant` 协议。
- 双侧 8 组实时遥测仪表台（01 CORE MATRIX / 02 NEURAL WAVEFORM / 03 QUANTUM HELIX / 04 SUBSYSTEM / 05 ATTITUDE / 06 ALLOCATION / 07 UPLINK NODE / 08 KERNEL LOG）、任务灵动岛（状态/10 秒琥珀超时预警/时间轴）、回复系绳、划词探针、长按核心唤出的径向轮盘、休眠时钟。
- 大模型 `tool_calls` 解析与白名单本机工具执行，聊天区显示竖向工具语义链并回传结果继续生成。
- 导航 `nav.html` 流畅度优化：标签刷新由 260–650ms 改为与手势同帧（拖动 60fps）、`translate3d` GPU 合成层、轻量描边替代 8 层阴影、预排序标签布局与缓存 DOM 写入、放宽自适应降级避免重建闪烁。
- 修复流式对话线程可见性、HTTP 连接/Reader 泄漏，补齐流式 `usage.total_tokens` 统计，修复 `app/build.sh` 个人路径硬编码。

## 仓库精简（2.8）

仅保留 Android 工程本体，已移除与本 App 运行无关的原项目遗留：

- 根目录 Web 后端 / 前端 / 原型 / 文档：`backend/`、`frontend/`、`core-proto-A/B/C.html`、`core-spec.md`、`deploy-altare.md`、`.env.example`、`run.sh`、`test_api.py`
- 未被引用的资产：`app/assets/classifier/`、`app/assets/vizor-mark-light.svg`
- 未调用的死代码：`MainActivity.speechLevel` / `chipRow` / `sideL` / `sideR`、`Cards.enter`、`Agent.cancelSilenceWatch`

## 智能体接入

应用内「设置」填任意 OpenAI 兼容 `/v1/chat/completions` 地址、API key 与模型名即可；留空或开本地模式则走本地管家内核。
