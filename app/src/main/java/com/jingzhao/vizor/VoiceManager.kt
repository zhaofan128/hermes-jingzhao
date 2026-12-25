package com.jingzhao.vizor

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

class VoiceManager(
    private val ctx: Context,
    private val prefs: VizorPrefs,
    private val onTranscript: (String, Boolean) -> Unit,
    private val onState: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var listening = false
    private var speaking = false
    private var voiceMode = false
    private var track: AudioTrack? = null
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun init() {
        main.post {
            try {
                if (SpeechRecognizer.isRecognitionAvailable(ctx)) {
                    recognizer = SpeechRecognizer.createSpeechRecognizer(ctx)
                    recognizer?.setRecognitionListener(listener)
                }
                tts = TextToSpeech(ctx) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        tts?.setLanguage(Locale.CHINA)
                        tts?.setPitch(1.0f)
                        tts?.setSpeechRate(1.05f)
                        ttsReady = true
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {
                                main.post { speaking = true; onState("speaking") }
                            }
                            override fun onDone(utteranceId: String?) {
                                main.post { speaking = false; afterSpeak() }
                            }
                            override fun onError(utteranceId: String?) {
                                main.post { speaking = false; afterSpeak() }
                            }
                        })
                    }
                }
            } catch (_: Exception) {
                onState("unavailable")
            }
        }
    }

    fun setVoiceMode(active: Boolean) {
        voiceMode = active
        if (active) startListening() else {
            stopListening()
            stopSpeak()
            onState("idle")
        }
    }

    fun isVoiceMode(): Boolean = voiceMode

    fun startListening() {
        val rec = recognizer ?: return
        if (listening || speaking) return
        try {
            stopSpeak()
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            }
            listening = true
            onState("listening")
            rec.startListening(intent)
        } catch (_: Exception) {
            listening = false
            onState("error")
        }
    }

    fun stopListening() {
        listening = false
        try { recognizer?.stopListening() } catch (_: Exception) {}
        try { recognizer?.cancel() } catch (_: Exception) {}
    }

    fun speak(text: String) {
        if (text.isBlank()) return
        val clean = text.replace(Regex("```[\\s\\S]*?```"), "")
            .replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)"), "$1")
            .replace(Regex("[#*`>|]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.isBlank()) return
        if (voiceMode || prefs.autoSpeak) {
            stopListening() // Barge-in：播报期间释放麦克风，用户开口可打断
            if (prefs.ttsMode == "minimax" && prefs.minimaxKey.isNotBlank()) {
                speakMiniMax(clean)
            } else {
                main.post {
                    if (ttsReady) {
                        tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "vizor_tts")
                    } else {
                        speaking = false
                        afterSpeak()
                    }
                }
            }
        }
    }

    private fun speakMiniMax(text: String) {
        scope.launch {
            try {
                val json = JSONObject().apply {
                    put("model", "speech-2.8-turbo")
                    put("text", text)
                    put("stream", true)
                    put("audio_setting", JSONObject().apply {
                        put("sample_rate", 32000)
                        put("format", "pcm")
                        put("channel", 1)
                    })
                }.toString()
                val req = Request.Builder()
                    .url("https://api.minimaxi.com/v1/t2a_v2")
                    .header("Authorization", "Bearer ${prefs.minimaxKey}")
                    .header("Content-Type", "application/json")
                    .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    val src = resp.body?.source() ?: return@use
                    val minBuf = 32000 * 2 / 10
                    var audioTrack: AudioTrack? = null
                    main.post { speaking = true; onState("speaking") }
                    while (true) {
                        val line = src.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data == "[DONE]") break
                        val hex = try { JSONObject(data).optJSONObject("data")?.optString("audio", "") } catch (_: Exception) { "" } ?: ""
                        if (hex.length < 4) continue
                        val bytes = hexToBytes(hex)
                        if (bytes.isEmpty()) continue
                        val at: AudioTrack
                        if (audioTrack == null) {
                            val size = maxOf(minBuf, bytes.size * 4)
                            at = AudioTrack.Builder()
                                .setAudioAttributes(AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                                .setAudioFormat(AudioFormat.Builder()
                                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                    .setSampleRate(32000)
                                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                                .setBufferSizeInBytes(size)
                                .build()
                            audioTrack = at
                            track = at
                            at.play()
                        } else {
                            at = audioTrack!!
                        }
                        at.write(bytes, 0, bytes.size)
                    }
                    audioTrack?.let { runCatching { it.stop(); it.release() } }
                    track = null
                    main.post { speaking = false; afterSpeak() }
                }
            } catch (_: Exception) {
                main.post {
                    speaking = false
                    if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vizor_fallback")
                    else afterSpeak()
                }
            }
        }
    }

    fun stopSpeak() {
        track?.let { runCatching { it.stop(); it.release() } }
        track = null
        tts?.stop()
        speaking = false
    }

    private fun afterSpeak() {
        if (voiceMode) main.postDelayed({ if (voiceMode && !listening) startListening() }, 220)
        else onState("idle")
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { onState("listening") }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            onState("level:" + rmsdB.toInt())
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { listening = false }
        override fun onError(error: Int) {
            listening = false
            if (voiceMode && !speaking) main.postDelayed({ if (voiceMode) startListening() }, 600)
            else onState("idle")
        }
        override fun onResults(results: Bundle?) {
            listening = false
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val text = list?.firstOrNull().orEmpty()
            if (text.isNotBlank()) onTranscript(text, false)
            if (voiceMode && !speaking) main.postDelayed({ if (voiceMode) startListening() }, 300)
        }
        override fun onPartialResults(partialResults: Bundle?) {
            val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val text = list?.firstOrNull().orEmpty()
            if (text.isNotBlank()) onTranscript(text, true)
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    fun destroy() {
        stopListening()
        stopSpeak()
        try { recognizer?.destroy() } catch (_: Exception) {}
        try { tts?.shutdown() } catch (_: Exception) {}
    }

    private fun hexToBytes(hex: String): ByteArray {
        val len = hex.length / 2
        val out = ByteArray(len)
        var i = 0
        while (i < len) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) break
            out[i] = ((hi shl 4) or lo).toByte()
            i++
        }
        return out
    }
}
