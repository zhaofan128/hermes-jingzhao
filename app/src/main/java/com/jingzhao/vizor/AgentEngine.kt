package com.jingzhao.vizor

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class ChatMsg(val role: String, val content: String, val tool: String? = null)

class AgentEngine(private val ctx: Context, private val prefs: VizorPrefs) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private val historyFile: File get() = File(ctx.filesDir, "vizor_sessions.json")
    private var activeJob: Job? = null

    fun history(): MutableList<ChatMsg> {
        if (!historyFile.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(historyFile.readText())
            val out = mutableListOf<ChatMsg>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(ChatMsg(o.optString("role"), o.optString("content"), o.optString("tool", null)))
            }
            out.takeLast(80).toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveHistory(msgs: List<ChatMsg>) {
        try {
            val arr = JSONArray()
            msgs.takeLast(80).forEach {
                arr.put(JSONObject().apply {
                    put("role", it.role)
                    put("content", it.content)
                    if (it.tool != null) put("tool", it.tool)
                })
            }
            historyFile.writeText(arr.toString())
        } catch (_: Exception) {
        }
    }

    fun clearHistory() {
        activeJob?.cancel()
        if (historyFile.exists()) historyFile.delete()
    }

    fun send(text: String, onEvent: (JSONObject) -> Unit, onDone: () -> Unit, onError: (String) -> Unit) {
        activeJob?.cancel()
        val history = history()
        history.add(ChatMsg("user", text))
        saveHistory(history)
        activeJob = scope.launch {
            if (prefs.endpoint.isBlank()) {
                demoStream(text, onEvent, onDone)
            } else {
                try {
                    remoteStream(history, onEvent, onDone)
                } catch (e: Exception) {
                    val msg = e.message ?: "连接失败"
                    onEvent(JSONObject().apply {
                        put("type", "error")
                        put("message", "网关连接失败：$msg · 已切换至本地演示内核")
                    })
                    demoStream(text, onEvent, onDone)
                }
            }
        }
    }

    private fun emit(onEvent: (JSONObject) -> Unit, block: JSONObject.() -> Unit) {
        onEvent(JSONObject().apply(block))
    }

    private fun remoteStream(history: List<ChatMsg>, onEvent: (JSONObject) -> Unit, onDone: () -> Unit) {
        val messages = JSONArray()
        messages.put(JSONObject().apply { put("role", "system"); put("content", prefs.systemPrompt) })
        history.forEach {
            messages.put(JSONObject().apply { put("role", it.role); put("content", it.content) })
        }
        val body = JSONObject().apply {
            put("model", prefs.model)
            put("messages", messages)
            put("stream", true)
            put("temperature", 0.7)
        }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())

        val req = Request.Builder()
            .url(prefs.endpoint)
            .header("Content-Type", "application/json")
            .apply {
                val key = prefs.apiKey
                if (key.isNotBlank()) header("Authorization", "Bearer $key")
            }
            .post(body)
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            val source = resp.body?.source() ?: throw IllegalStateException("空响应")
            val toolNames = HashMap<Int, String>()
            val toolIds = HashMap<Int, String>()
            var firstToken = true
            var chars = 0
            val t0 = System.currentTimeMillis()

            while (true) {
                val line = source.readUtf8Line() ?: break
                if (line.isBlank() || !line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                try {
                    val j = JSONObject(data)
                    // 兼容 Hermes 原生事件流：{type:"token", text:"..."} / {type:"tool_call", ...}
                    val evtType = j.optString("type", "")
                    if (evtType == "token" || evtType == "delta" || evtType == "text") {
                        val piece = j.optString("text", j.optString("delta", ""))
                        if (piece.isNotEmpty()) {
                            emit(onEvent) {
                                put("type", "token"); put("text", piece)
                                put("ttft", System.currentTimeMillis() - t0)
                            }
                            chars += piece.length
                        }
                        continue
                    }
                    if (evtType == "tool_call" || evtType == "tool_start") {
                        emit(onEvent) {
                            put("type", "tool_start")
                            put("id", j.optString("id", "tool_$chars"))
                            put("name", j.optString("name", "node.exec"))
                            put("args", j.optString("arguments", ""))
                        }
                        continue
                    }
                    if (evtType == "tool_end" || evtType == "tool_result") {
                        emit(onEvent) {
                            put("type", "tool_end")
                            put("id", j.optString("id", "tool_$chars"))
                            put("ok", j.optBoolean("ok", true))
                        }
                        continue
                    }

                    val choices = j.optJSONArray("choices") ?: continue
                    if (choices.length() == 0) continue
                    val delta = choices.getJSONObject(0).optJSONObject("delta") ?: continue
                    val piece = delta.optString("content", "")
                    if (piece.isNotEmpty()) {
                        if (firstToken) {
                            firstToken = false
                            emit(onEvent) { put("type", "ttft"); put("ms", System.currentTimeMillis() - t0) }
                        }
                        emit(onEvent) { put("type", "token"); put("text", piece) }
                        chars += piece.length
                    }
                    val tcs = delta.optJSONArray("tool_calls")
                    if (tcs != null) {
                        for (k in 0 until tcs.length()) {
                            val tc = tcs.getJSONObject(k)
                            val idx = tc.optInt("index", k)
                            val id = tc.optString("id", "")
                            if (id.isNotEmpty()) toolIds[idx] = id
                            val fn = tc.optJSONObject("function") ?: continue
                            val nm = fn.optString("name", "")
                            if (nm.isNotEmpty()) {
                                toolNames[idx] = nm
                                emit(onEvent) {
                                    put("type", "tool_start")
                                    put("id", toolIds[idx] ?: "tool_$idx")
                                    put("name", nm)
                                    put("args", fn.optString("arguments", ""))
                                }
                            } else if (fn.has("arguments")) {
                                emit(onEvent) {
                                    put("type", "tool_args")
                                    put("id", toolIds[idx] ?: "tool_$idx")
                                    put("args", fn.optString("arguments", ""))
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
            val dur = ((System.currentTimeMillis() - t0).coerceAtLeast(1)) / 1000.0
            emit(onEvent) {
                put("type", "meta")
                put("tps", (chars / dur).toInt())
                put("tokens", chars)
                put("ms", (dur * 1000).toInt())
            }
            if (toolNames.isNotEmpty()) {
                toolNames.forEach { (_, nm) ->
                    emit(onEvent) { put("type", "tool_end"); put("id", "done_$nm"); put("name", nm); put("ok", true) }
                }
            }
            onDone()
        }
    }

    /** 内置演示内核：未配置 Hermes 网关时，仍可完整体验 3D 核心、灵动岛、工具链与流式对话 */
    private fun demoStream(prompt: String, onEvent: (JSONObject) -> Unit, onDone: () -> Unit) {
        val p = prompt.lowercase()
        val tools = when {
            "代码" in p || "bug" in p || "修复" in p || "code" in p ->
                listOf("code.inspect" to "扫描工程结构与构建日志", "file.read" to "定位异常堆栈", "code.patch" to "生成补丁方案")
            "搜索" in p || "查" in p || "资料" in p || "web" in p ->
                listOf("web.search" to "检索实时信息源", "node.fetch" to "聚合多源摘要")
            "语音" in p || "说话" in p || "voice" in p ->
                listOf("voice.sensevoice" to "本地 SenseVoice int8 转写", "voice.minimax" to "Speech 2.8 Turbo 流式合成")
            else ->
                listOf("core.matrix" to "同步神经核心信号", "node.route" to "选择最优推理链路")
        }
        tools.forEachIndexed { i, (name, desc) ->
            emit(onEvent) {
                put("type", "tool_start"); put("id", "demo_$i"); put("name", name); put("args", desc)
            }
            Thread.sleep((340 + (i % 2) * 180).toLong())
        }
        tools.forEachIndexed { i, (name, _) ->
            emit(onEvent) {
                put("type", "tool_end"); put("id", "demo_$i"); put("name", name); put("ok", true)
            }
        }
        emit(onEvent) { put("type", "ttft"); put("ms", 420) }

        val reply = demoReply(prompt)
        var chars = 0
        val t0 = System.currentTimeMillis()
        var i = 0
        while (i < reply.length) {
            val step = 2 + (reply.length % 3)
            val chunk = reply.substring(i, minOf(i + step, reply.length))
            i += chunk.length
            chars += chunk.length
            emit(onEvent) { put("type", "token"); put("text", chunk) }
            Thread.sleep(18)
        }
        val dur = ((System.currentTimeMillis() - t0).coerceAtLeast(1)) / 1000.0
        emit(onEvent) {
            put("type", "meta")
            put("tps", (chars / dur).toInt())
            put("tokens", chars)
            put("ms", (dur * 1000).toInt())
        }
        onDone()
    }

    private fun demoReply(prompt: String): String = when {
        "语音" in prompt || "说话" in prompt -> """
            **全双工语音链路 · 状态 NOMINAL**

            已按 VIZOR × 景兆架构挂载三段式语音管线：

            1. `SenseVoice int8` 常驻 CPU 转写（~80 ms 延迟，支持 `hotwords.json` 中英混排与拼音热更新）
            2. 中文标点 `。！？；` 流式断句 + Markdown / 路径口语化清洗
            3. `MiniMax Speech 2.8 Turbo` 32 kHz PCM 流式播报，支持开口打断（Barge-in）

            点击底部 **语音对话** 即可启用自动朗读；挂断后自动恢复文字静默模式。
        """.trimIndent()
        "代码" in prompt || "bug" in prompt || "修复" in prompt -> """
            **诊断简报 · VIZOR CORE**

            已完成三段扫描：

            - `code.inspect`：校验 Gradle 与原生桥接契约
            - `file.read`：核对 WebGL2 核心消息协议 `vizor-silk`
            - `code.patch`：确认三档色阶令牌与 `postMessage` 状态同步

            当前工程基于目标桌面套件完整移植：莫比乌斯核心引擎、双侧 01–08 遥测台、任务灵动岛、划词探针与全双工语音桥均已就位。

            > 在「设置 → 网关」中填入 Hermes 端点后，即可切换为真实智能体推理。
        """.trimIndent()
        "设计" in prompt || "复刻" in prompt || "ui" in prompt.lowercase() -> """
            **VIZOR 视觉规格 · 1:1 映射**

            | 模块 | 桌面源 | 移动端还原 |
            | :--- | :--- | :--- |
            | 核心 | WebGL2 莫比乌斯玻璃带 | 原引擎 `core.html?embed=1` 直载 |
            | 色阶 | PAPER / DIM / OBSIDIAN | 三档一键循环，核心与 HUD 同步 |
            | 仪表台 | 01–08 双侧模块 | 竖屏折叠 / 横屏双侧全展开 |
            | 交互 | 灵动岛 / 径向轮盘 / 命令面板 | 全部保留并适配触控 |

            默认 **OBSIDIAN 暗室黑红**，与主机主预览一致。
        """.trimIndent()
        else -> """
            **景兆管家 VIZOR · 在线**

            已接收指令：「${prompt.replace("\n", " ")}」

            神经核心已同步本次任务信号，工具执行链与实时遥测投屏已就位。当前运行在**本地演示内核**；接入你的 Hermes 网关后，这里将直接呈现真实智能体的流式推理、工具调用与回执。

            可以试试：
            - 「分析当前工程 bug」
            - 「介绍 VIZOR 语音架构」
            - 「复刻设计还原度如何」
            - 或直接点击底部 **开始语音对话**
        """.trimIndent()
    }
}
