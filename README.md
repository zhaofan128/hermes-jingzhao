# 景兆管家 App · VIZOR 2.8（Android）

基于 [vizor-hermes-suite](https://github.com/sjq148632-ai/vizor-hermes-suite) 1:1 移植的安卓端 VIZOR 神经驾驶舱，包含原生 Kotlin 外壳、完整 WebGL2 莫比乌斯玻璃核心、三档光学色阶、01–08 实时遥测仪表台、任务灵动岛、全双工语音与流式智能体对话。

- 应用名称：景兆管家 App
- 当前版本：2.8（versionCode 28）
- 包名：`com.jingzhao.vizor`
- 最低系统：Android 7.0（API 24），推荐 Android 10+ 以获得完整 WebGL2 与语音体验

## 已复刻模块

| 桌面版模块 | Android 实现 |
| :--- | :--- |
| `vizor-neural` 3D WebGL2 莫比乌斯玻璃核心 | 直接复用原引擎 `core.html?embed=1`，通过 `vizor-silk` 协议驱动状态/形态/色阶/工具信号/光带脉冲；触控拖拽、点击变形、长按充能、双击反转；无 WebGL 时自动降级 2D 光学核心 |
| PAPER / DIM / OBSIDIAN 三档色阶 | 顶栏一键循环，核心与全部 HUD 同步 |
| 01–08 双侧实时遥测台 | 竖屏可展开双列，横屏自动双侧常驻；突触矩阵、谐波示波器、量子双螺旋、姿态陀螺仪、上下文/工具统计、网关铭牌、内核日志 |
| Dynamic Mission Island | 顶部灵动岛、双环扫描、工具语义摘要、10 秒琥珀预警、展开 KPI 与步骤时间轴 |
| 工具语义链与任务轨迹 | 终端 `⌘` / 文件 `≡` / 联网 `◎` / 代码 `⟨⟩` / 节点 `◈` 彩色竖向神经链 |
| 划词探针 / 命令面板 / 径向轮盘 / 休眠时钟 | 复制、引用、追问、解释；`⌘K` 命令面板；长按或 `Alt+Q` 轮盘；建筑数字时钟屏保 |
| `vizor-boot-screen` 开机简报 | 独立 `BootActivity`，3D 核心 + 逐词点亮字幕 + 跳过按钮，可在设置中关闭 |
| `jingzhao-voice` 全双工语音 | 中文语音识别（实时增量字幕）+ Barge-in 打断 + Android 本地 TTS 或 MiniMax Speech 2.8 Turbo 32 kHz 流式 PCM；热词表 `hotwords.json` 已内置 |
| 智能体对话 | 可配置 Hermes / OpenAI 兼容 SSE 流式端点，支持文本 delta、tool_calls 与 Hermes 原生事件流；未配置端点时内置演示内核，开箱即可体验全部交互 |

## 构建

需要 JDK 17+、Android SDK Platform 34 与 Build-Tools 34.0.0：

```bash
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

## 接入真实智能体

打开应用 → 顶栏 `⌘K` →「打开网关设置」，填写：

- **HERMES / OpenAI 兼容端点**：例如 `http://192.168.1.10:8642/v1/chat/completions`
- **API KEY**（可选）：将以 `Bearer` 方式发送
- **模型名称**、**系统提示词**、TTS 引擎与 MiniMax Key

留空端点即使用内置演示内核；会话历史保存在应用私有目录，支持一键清除。

## 目录结构

```text
app/src/main/
├── java/com/jingzhao/vizor/
│   ├── BootActivity.kt     开机战术简报
│   ├── MainActivity.kt     沉浸式全屏 WebView 宿主
│   ├── VizorBridge.kt      JS ↔ 原生桥
│   ├── AgentEngine.kt      SSE 流式对话 / 演示内核 / 会话持久化
│   ├── VoiceManager.kt     语音识别 / TTS / MiniMax 流式播报 / Barge-in
│   └── VizorPrefs.kt       设置持久化
└── assets/vizor/
    ├── index.html / vizor.css / vizor.js   VIZOR 驾驶舱 UI
    ├── core.html           原版 WebGL2 莫比乌斯核心引擎
    ├── boot.html           开机简报
    ├── hotwords.json       中英混排与拼音纠错词表
    └── fonts/              Bourgeois / JetBrains Mono
```
