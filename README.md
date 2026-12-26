# 景兆 HERMES 管家 App 2.9.0

原生 Java Android 工程（`com.zhaofan.hermes`），VIZOR 玻璃莫比乌斯核心与原生 HUD、内置离线中文语音、全控无障碍、导航、记忆与智能体对话。

核心 UI 与语音方案基于原作者资产：[vizor-hermes-suite](https://github.com/sjq148632-ai/vizor-hermes-suite)（MIT，见 `app/assets/VIZOR-LICENSE.txt`）。

## 版本

- 当前：**2.9.0**（`versionCode 29`）
- 2.8 是项目基线版本（原仓库初始提交），之后 18 个修复/还原提交都累计在 2.9.0 中：UI 重写、语音模型内置与云通道（Fish Audio 免费 / MiniMax）、地图学校建筑补充、导航横屏伸缩 UI 与极简导航 HUD、导航加速、道路独立提亮等。
- 从 2.9.0 起每次对外交付的 APK 都会同步递增 `versionName` / `versionCode`（见 `app/build.gradle.kts` 与 `app/build.sh`）。

## 构建

```bash
# 方式一（推荐）：Gradle，自动下载 sherpa-onnx AAR 与 kotlin-stdlib
export ANDROID_HOME=/path/to/android-sdk   # 需 platform 34 / build-tools 34.0.0
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk

# 方式二：原手工构建脚本，已去除个人机器硬编码路径
export ANDROID_HOME=/path/to/android-sdk
bash app/build.sh
# 产物：app/out/Hermes-Jingzhao-2.9.0.apk
```

`sherpa-onnx-1.12.34.aar` 约 46 MB，构建时自动从官方 Release 下载到 `app/build/libs/`，不入库。仅打包 `arm64-v8a` 与 `armeabi-v7a` 原生库。模型与 `bbpe`/`fst` 资产以 `noCompress` 方式打包，首次运行复制到内部存储后常驻。

## 内置中文语音（无需 key、无需联网）

| 链路 | 已内置资产 | 说明 |
| :--- | :--- | :--- |
| 离线 TTS | `app/assets/tts/zh_CN-chaowen-medium.onnx` + 词表/正则（约 20 MB） | Piper 中文男声 int8，22.05 kHz，首块流式合成，默认发声 |
| 离线 ASR | `app/assets/asr-zh/model.int8.onnx` + `tokens.txt` + `bbpe.model`（约 26 MB） | sherpa-onnx 流式 Zipformer2-CTC int8，16 kHz 实时出字 |
| 热词纠错 | `app/assets/hotwords.json` | 原作者 `jingzhao-voice` 的 `exact` 词表（景兆 / Hermes / VIZOR / MiniMax 等） |
| 云音色 · Fish Audio（免费） | `s3-pro-free` · `https://api.fish.audio/v1/tts` · PCM 24 kHz | 免费模型（公平使用，免信用卡领 Key），自然度最高；设置里「一键填 Fish Audio（免费模型）」后填 Key |
| 云音色 · MiniMax（原项目同声） | `speech-2.8-turbo` · `male-qn-jingying` · speed 1.12 · pitch 0 | 与原套件 `hermes-voice.example.yaml` 一致，按量付费；设置里「一键填 MiniMax 语音合成」 |

本机若放入更高精度的 `vits-zh-hf-fanchen-C.onnx` 或 transducer 三件套（`encoder/decoder/joiner.int8.onnx`），代码自动优先使用，无需改配置。中文正文字体可放 `app/assets/fonts/NotoSansSC.ttf`。

## Fish Audio 免费云音色（本轮）

- 新增 Fish Audio 通道：`POST https://api.fish.audio` + `/v1/tts`，`Authorization: Bearer <key>`，`model: s3-pro-free`（官方免费档，$0/百万字节、公平使用，等同 S3 Pro 质量、免信用卡注册领 Key）。
- 请求体 `{text, reference_id?, format: pcm|mp3, sample_rate: 24000, prosody:{speed}}`；PCM 16-bit 单声道 24 kHz 边下边播，失败自动退 mp3 整句；复用现有云流式队列/打断/兜底链（失败时切回离线并提示，不动云配置）。
- 设置页 VOICE 卡片：「一键填 Fish Audio（免费模型）」写入 `https://api.fish.audio` 与 `s3-pro-free`；「云音色 voice_id」可留空用 Fish 默认声音，或填 fish.ai 声音库的声音 ID；旧配置残留的 `male-qn-jingying`/`onyx` 不会被误当成 Fish 声音 ID。
- 诊断与错误：云通道显示 `Fish Audio`；HTTP 402 明确提示检查模型是否为 `s3-pro-free`；对话中失败会回报原因并回落本地语音。

## 1:1 还原与修复

- 真实 Java 源码接入 Gradle 源集（`app/src`、`app/res`、`app/assets`、`app/AndroidManifest.xml`）。
- 核心默认色阶修正为 **OBSIDIAN**，接入 OBSIDIAN / PAPER / DIM 三档切换；无 WebGL 降级时仍响应色阶协议。
- 目标套件 `OPERATION HERMES` 开机战术简报（`assets/boot.html`，透明覆盖层与核心共用单个 WebGL 上下文）、菜单「休眠时钟」接入核心 `dormant` 协议。
- 双侧 8 组实时遥测仪表台（01 CORE MATRIX / 02 NEURAL WAVEFORM / 03 QUANTUM HELIX / 04 SUBSYSTEM / 05 ATTITUDE / 06 ALLOCATION / 07 UPLINK NODE / 08 KERNEL LOG）、任务灵动岛（状态/10 秒琥珀超时预警/时间轴）、回复系绳、划词探针、长按核心唤出的径向轮盘、休眠时钟。
- 大模型 `tool_calls` 解析与白名单本机工具执行，聊天区显示竖向工具语义链并回传结果继续生成。
- 导航 `nav.html` 流畅度优化：标签刷新由 260–650ms 改为与手势同帧（拖动 60fps）、`translate3d` GPU 合成层、轻量描边替代 8 层阴影、预排序标签布局与缓存 DOM 写入、放宽自适应降级避免重建闪烁。
- 修复流式对话线程可见性、HTTP 连接/Reader 泄漏，补齐流式 `usage.total_tokens` 统计，修复 `app/build.sh` 个人路径硬编码。

## 地图道路提亮（2026-12-26）

- 道路粒子从 `clouds.map` 拆出为独立 `clouds.road`，着色器新增按层增益 `uGain`：常态建筑层 0.78 / 道路层 1.72，导航中建筑 0.62 / 道路 2.10——道路亮度相对建筑提升约 2.2–3.4 倍，整体提亮不再把房屋顶过曝。
- 道路样式整体加粗提亮（`ROAD_STYLE` 颜色更偏橙红、点径 +0.3~0.5、alpha +0.06~0.13）；夜间亮度下限由 0.43 提到 0.58（仍保持夜晚压暗），路网在夜间/日光下都更清楚。

## 横屏适配 / 全息交互 / 地图加速 / 云语音诊断（2026-12-26）

- **地图横屏（nav.html）**：横屏默认收起全部控件，**地图全屏**，只保留左上角 ☰ 圆钮；点 ☰ 展开搜索/模式/导航/亮度/缩放面板（再次点 ☰ 或点地图收起）；**导航中**只保留极简 HUD：左上「前方 XX 米 + 转向」卡片（含剩余距离/预计时间/目的地），右上「结束导航」按钮，其余控件全部隐藏；开启导航时自动收起面板，结束导航回到全屏收起态。竖屏保持原布局不变。已在 640×360 / 667×375 / 800×360 / 873×393 / 915×412 验证无溢出与重叠。
- **弹窗横屏（MainActivity）**：`showVizorSheet` 横屏时面板最大宽 640dp 居中、上下内边距收紧、高度按可用高度计算；`hudShow` 传统列表弹窗横屏限宽 620dp；设置页编辑框支持软键盘 `adjustResize` 滚动。
- **全息模式可用**：底部新增悬浮工具条（语音 / 输入 / 菜单），右上保留「退出全息」；全息中可语音对话、弹出输入框发送、打开主菜单/设置/导航/色阶等全部功能；状态提示同步更新。
- **地图加速**：首屏两阶段加载（先只查道路/水系/绿地快速出图，再后台补建筑/学校/POI）；`Nav` 查询减重（POI/建筑/relation 仅全量阶段）、前两个镜像并发竞速谁先返回用谁、超时收紧到 5-7s 连接 / 12-26s 读取；建筑未补全时自动重试。
- **Fish 云语音**：失败后 60 秒内直接走本地语音（不再每句干等超时）；网络类超时/连接失败/DNS 失败立即回落不重试；设置页新增「测试云语音连通性（不耗额度）」（只做 DNS+TCP 探测并报告原因），保存设置即重置退避并复探云通道。

## 本轮修复（界面拥挤 / 语音失败 / 地图数据）

- **界面减法**：双侧 8 组遥测台改为默认关闭（主菜单「遥测台」可开）；宿主下发 `hud:false, micro:false` 隐藏核心内微排印与悬停 HUD，原生 HUD 独占；灵动岛移到右上角并只在思考/播报等活动状态显示；底栏压缩（状态单行、聊天区 54dp、波形 22dp、更小边距）；遥测台文字按列宽截断。
- **离线语音修复**：Piper 22.05k 输出重采样为 48k 再写入 `AudioTrack`（避开小采样率单声道在部分机型初始化失败），Builder 与旧构造三级缓冲回退，不再依赖 `setPlaybackRate`（降调折进重采样步长），失败原因带采样率与异常写入诊断。
- **地图数据增强**：Overpass 查询扩充到绿地/水域/`amenity`/`shop`/`tourism`/行道树/地名节点/学校与建筑 relation；`nav.html` 支持学校（way/node/relation）以「学」区域标签与校园绿地呈现、医院商场等 POI 图标；建筑加载不再因移动网络禁用、半径放宽到 1800m、建筑上限提升（近档 1400 / 中档 2200）、观察范围 1.6×；缓存键升级 `ovq_` 使旧数据（无学校/绿地）自动失效；新增两个 Overpass 备用镜像。

## UI 重写（2.8）

一级菜单、全部二级菜单、设置页与说明面板统一为 VIZOR 玻璃控制台风格（原生代码实现，无新增依赖）：

- 统一面板 `showVizorSheet`：TOPBOTTOM 暗红玻璃 + 1px 红描边圆角、红色竖条 header（`VIZOR // KICKER` + 中文大标题 + ✕）、渐变分隔线、stagger 入场动画、点击外部/✕/返回关闭。
- 分组菜单 `showVizorMenu`：`01/02…` 编号 + 竖线 + 主标题/副标题 + 状态徽标（开/关、OBSIDIAN 等）+ `›`；按 CORE / TOOLS / VOICE / DISPLAY / SYSTEM 分组；点击自动关闭旧面板再执行。
- 重写范围：主菜单（COMMAND DECK，19 项 5 组）、智能体全控（AGENT CONTROL，11 项 3 组）、娱乐（ENTERTAINMENT，16 项 2 组）、智能增强（INTELLIGENCE，5 项）、地图导航（NAVIGATION，4 项）、功能卡片墙（CARDS）、使用指南、API 说明、欢迎页、灵动岛时间轴。
- 设置页（CONFIGURATION）改为 4 张分组卡片：MODEL（预设/地址/Key/模型）、VOICE（开关/试听/发音人/音调语速滑块/云音色/识别接口/诊断）、BEHAVIOR（主动关心/本地兜底/省电）、ABOUT（用量与版本），底部固定「取消 / 保存设置」。
- 关于 MiniMax 的两条产品线：原套件只用它的**语音合成 Speech**（`speech-2.8-turbo`，`/v1/t2a_v2`）做 TTS 播报；其**文本大模型 M2 系列**（`MiniMax-M2.7` / `M3`，`/v1/chat/completions`，OpenAI 兼容）用于对话/智能体。MODEL 卡片已提供「一键填 MiniMax 大模型」预设，VOICE 卡片文案已明确标注「TTS 只负责播报，不是对话模型」。
- 旧 `hudAdapter` 列表弹窗同步换为新行样式（编号 + 标题 + `›`），`hudBg` 弹窗背景同步为新玻璃面板；`staggerList` 等旧 UI 代码已移除。

## 功能精简（2.8）

按使用频率移除了平常用不上的功能及其入口（主菜单、功能卡片墙、使用指南、系统提示词均已同步清理）：

- 移除模块：生活管家（`Lane1.java`：天气/记账/购物清单/日程/闹钟）、学习助手（`Lane2.java`：拍照识字 OCR/词典/计算/换算）、手机管家（`Lane4.java`：使用时长/清缓存/勿扰/亮度/截屏/状态）、音乐电台（`Music.java`：SomaFM 电台/本地歌曲/音乐卡片）
- 保留迁移：安静口令（我睡了/上课了/在吃饭/可以说话了）迁入 `MainActivity.quietCmd`；出门简报天气工具（`getJson`/`wmo`）迁入 `Agent`
- 移除空转功能：环境音效（依赖缺失的 `assets/sfx/ambient.wav`，点击必报错）、开机提示音 `playSfx`（`sfx/` 缺失从未生效）、无用权限 `READ_MEDIA_AUDIO`
- 清理死代码：`MainActivity.speechLevel` / `chipRow` / `sideL` / `sideR`、`Cards.enter`、`Agent.cancelSilenceWatch`
- 保留功能：功能卡片、智能体全控、地图导航、娱乐（系统音乐控制/游戏/壁纸）、智能增强、行程规划、生活推荐、任务入口、生成文档、连续对话、唤醒词、主动关心、全息模式、核心色阶、休眠时钟、遥测台、设置、使用指南

## 智能体接入

应用内「设置」填任意 OpenAI 兼容 `/v1/chat/completions` 地址、API key 与模型名即可；留空或开本地模式则走本地管家内核。
