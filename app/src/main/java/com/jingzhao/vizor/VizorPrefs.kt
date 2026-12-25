package com.jingzhao.vizor

import android.content.Context
import org.json.JSONObject

class VizorPrefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("vizor_prefs", Context.MODE_PRIVATE)

    var endpoint: String
        get() = sp.getString("endpoint", "") ?: ""
        set(v) = sp.edit().putString("endpoint", v).apply()

    var apiKey: String
        get() = sp.getString("api_key", "") ?: ""
        set(v) = sp.edit().putString("api_key", v).apply()

    var model: String
        get() = sp.getString("model", "hermes-agent") ?: "hermes-agent"
        set(v) = sp.edit().putString("model", v).apply()

    var systemPrompt: String
        get() = sp.getString("system_prompt", DEFAULT_PROMPT) ?: DEFAULT_PROMPT
        set(v) = sp.edit().putString("system_prompt", v).apply()

    var grade: String
        get() = sp.getString("grade", "obsidian") ?: "obsidian"
        set(v) = sp.edit().putString("grade", v).apply()

    var coreOn: Boolean
        get() = sp.getBoolean("core_on", true)
        set(v) = sp.edit().putBoolean("core_on", v).apply()

    var autoSpeak: Boolean
        get() = sp.getBoolean("auto_speak", false)
        set(v) = sp.edit().putBoolean("auto_speak", v).apply()

    var voiceAutoSpeak: Boolean
        get() = sp.getBoolean("voice_auto_speak", true)
        set(v) = sp.edit().putBoolean("voice_auto_speak", v).apply()

    var bootEnabled: Boolean
        get() = sp.getBoolean("boot_enabled", true)
        set(v) = sp.edit().putBoolean("boot_enabled", v).apply()

    var ttsMode: String
        get() = sp.getString("tts_mode", "android") ?: "android"
        set(v) = sp.edit().putString("tts_mode", v).apply()

    var minimaxKey: String
        get() = sp.getString("minimax_key", "") ?: ""
        set(v) = sp.edit().putString("minimax_key", v).apply()

    var statusBarHeight: Int
        get() = sp.getInt("status_bar_height", 0)
        set(v) = sp.edit().putInt("status_bar_height", v).apply()

    fun toJson(): JSONObject = JSONObject().apply {
        put("endpoint", endpoint)
        put("apiKey", apiKey)
        put("model", model)
        put("systemPrompt", systemPrompt)
        put("grade", grade)
        put("coreOn", coreOn)
        put("autoSpeak", autoSpeak)
        put("voiceAutoSpeak", voiceAutoSpeak)
        put("bootEnabled", bootEnabled)
        put("ttsMode", ttsMode)
        put("minimaxKey", minimaxKey)
        put("statusBarHeight", statusBarHeight)
    }

    fun applyJson(j: JSONObject) {
        if (j.has("endpoint")) endpoint = j.optString("endpoint")
        if (j.has("apiKey")) apiKey = j.optString("apiKey")
        if (j.has("model")) model = j.optString("model")
        if (j.has("systemPrompt")) systemPrompt = j.optString("systemPrompt")
        if (j.has("grade")) grade = j.optString("grade")
        if (j.has("coreOn")) coreOn = j.optBoolean("coreOn")
        if (j.has("autoSpeak")) autoSpeak = j.optBoolean("autoSpeak")
        if (j.has("voiceAutoSpeak")) voiceAutoSpeak = j.optBoolean("voiceAutoSpeak")
        if (j.has("bootEnabled")) bootEnabled = j.optBoolean("bootEnabled")
        if (j.has("ttsMode")) ttsMode = j.optString("ttsMode")
        if (j.has("minimaxKey")) minimaxKey = j.optString("minimaxKey")
    }

    companion object {
        const val DEFAULT_PROMPT =
            "你是景兆管家 VIZOR · HERMES，运行于 VIZOR 神经驾驶舱的智能体。以精密、冷静、克制的中文简报风格回答，用词准确，必要时使用结构化清单与代码块。语气专业但自然，不冗余寒暄。"
    }
}
