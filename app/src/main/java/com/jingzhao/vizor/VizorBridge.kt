package com.jingzhao.vizor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.webkit.JavascriptInterface
import org.json.JSONObject

interface BridgeHost {
    fun evaluate(js: String)
    fun ensureMicPermission(onGranted: () -> Unit)
    fun statusBarHeight(): Int
}

class VizorBridge(
    private val ctx: Context,
    private val prefs: VizorPrefs,
    private val agent: AgentEngine,
    private val voice: VoiceManager,
    private val host: BridgeHost
) {
    private val main = Handler(Looper.getMainLooper())
    private var streaming = false

    private fun push(json: JSONObject) {
        main.post { host.evaluate("window.VizorNative && window.VizorNative.onEvent(${json.toString()});") }
    }

    @JavascriptInterface
    fun sendPrompt(prompt: String) {
        if (prompt.isBlank() || streaming) return
        streaming = true
        push(JSONObject().apply { put("type", "turn_start") })
        agent.send(
            prompt,
            onEvent = { ev -> push(ev) },
            onDone = {
                streaming = false
                push(JSONObject().apply { put("type", "turn_end") })
            },
            onError = { msg ->
                streaming = false
                push(JSONObject().apply { put("type", "error"); put("message", msg) })
            }
        )
    }

    @JavascriptInterface
    fun abortTurn() {
        agent.clearHistory()
        streaming = false
        push(JSONObject().apply { put("type", "aborted") })
    }

    @JavascriptInterface
    fun getSettings(): String = prefs.toJson().toString()

    @JavascriptInterface
    fun saveSettings(json: String) {
        try {
            prefs.applyJson(JSONObject(json))
            push(JSONObject().apply { put("type", "settings_saved"); put("settings", prefs.toJson()) })
        } catch (_: Exception) {
            push(JSONObject().apply { put("type", "error"); put("message", "设置格式无效") })
        }
    }

    @JavascriptInterface
    fun getHistory(): String {
        val arr = org.json.JSONArray()
        agent.history().forEach {
            arr.put(JSONObject().apply { put("role", it.role); put("content", it.content); put("tool", it.tool ?: "") })
        }
        return arr.toString()
    }

    @JavascriptInterface
    fun clearHistory() {
        agent.clearHistory()
        push(JSONObject().apply { put("type", "history_cleared") })
    }

    @JavascriptInterface
    fun startVoice() {
        host.ensureMicPermission {
            voice.setVoiceMode(true)
            push(JSONObject().apply { put("type", "voice_state"); put("state", "listening") })
        }
    }

    @JavascriptInterface
    fun stopVoice() {
        voice.setVoiceMode(false)
        push(JSONObject().apply { put("type", "voice_state"); put("state", "idle") })
    }

    @JavascriptInterface
    fun startListening() {
        host.ensureMicPermission { voice.startListening() }
    }

    @JavascriptInterface
    fun speak(text: String) {
        voice.speak(text)
    }

    @JavascriptInterface
    fun stopSpeak() {
        voice.stopSpeak()
    }

    @JavascriptInterface
    fun voiceState(): String = if (voice.isVoiceMode()) "listening" else "idle"

    @JavascriptInterface
    fun coreSignal(json: String) {
        try {
            val j = JSONObject(json)
            if (j.has("grade")) prefs.grade = j.optString("grade")
            if (j.has("coreOn")) prefs.coreOn = j.optBoolean("coreOn")
        } catch (_: Exception) {
        }
    }

    @JavascriptInterface
    fun readHotwords(): String {
        return try {
            ctx.assets.open("vizor/hotwords.json").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            "{}"
        }
    }

    @JavascriptInterface
    fun toast(message: String) {
        main.post {
            android.widget.Toast.makeText(ctx, message, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    @JavascriptInterface
    fun haptic(ms: Int) {
        main.post {
            val vib = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return@post
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(ms.toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(ms.toLong())
            }
        }
    }

    @JavascriptInterface
    fun copyText(text: String) {
        main.post {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("VIZOR", text))
            android.widget.Toast.makeText(ctx, "已复制 / COPIED", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    @JavascriptInterface
    fun shareText(text: String) {
        main.post {
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            ctx.startActivity(Intent.createChooser(i, "VIZOR SHARE"))
        }
    }

    @JavascriptInterface
    fun getStatusBarHeight(): Int {
        val h = host.statusBarHeight()
        if (h > 0) prefs.statusBarHeight = h
        return if (h > 0) h else prefs.statusBarHeight
    }

    @JavascriptInterface
    fun finishApp() {
        main.post { (ctx as? MainActivity)?.finish() }
    }

    @JavascriptInterface
    fun appVersion(): String = "2.8.0 · VIZOR v20.0.0"
}
