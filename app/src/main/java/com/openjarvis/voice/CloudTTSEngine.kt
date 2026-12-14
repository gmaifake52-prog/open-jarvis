package com.openjarvis.voice

import android.content.Context
import android.media.MediaPlayer
import android.util.Base64
import com.openjarvis.llm.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CloudTTSEngine(
    private val context: Context,
    private val provider: TtsEngineType,
    private val apiKeyProvider: () -> String,
    private val modelProvider: () -> String,
    private val styleProvider: () -> VoiceStyle,
    private val onFallback: (String) -> Unit
) : TTSEngine {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var player: MediaPlayer? = null
    private var job: Job? = null
    private var speechRate = 1.0f
    private var pitch = 1.0f
    private var generation = 0

    override fun speak(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        val key = apiKeyProvider().trim()
        if (key.isBlank()) {
            onFallback(clean)
            return
        }

        val myGen = ++generation
        job?.cancel()
        stopPlayer()

        job = scope.launch {
            try {
                val audioFile = withContext(Dispatchers.IO) {
                    val (bytes, ext) = if (provider == TtsEngineType.GEMINI) {
                        val (pcm, rate) = requestGemini(clean, key)
                        wavFromPcm(pcm, rate) to "wav"
                    } else {
                        requestOpenAi(clean, key) to "mp3"
                    }
                    File(context.cacheDir, "tts_cloud_$myGen.$ext").apply { writeBytes(bytes) }
                }
                if (myGen == generation) {
                    playFile(audioFile, myGen)
                }
            } catch (e: Exception) {
                if (myGen == generation) {
                    onFallback(clean)
                }
            }
        }
    }

    override fun speakQueued(text: String) = speak(text)

    private fun requestGemini(text: String, key: String): Pair<ByteArray, Int> {
        val style = styleProvider()
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().apply {
                    put("text", "Read this out loud in a natural, warm, conversational Hindi voice, exactly as written, without adding anything: $text")
                }))
            }))
            put("generationConfig", JSONObject().apply {
                put("responseModalities", JSONArray().put("AUDIO"))
                put("speechConfig", JSONObject().apply {
                    put("voiceConfig", JSONObject().apply {
                        put("prebuiltVoiceConfig", JSONObject().apply {
                            put("voiceName", style.geminiVoice)
                        })
                    })
                })
            })
        }.toString()

        val candidates = buildList {
            val custom = modelProvider().trim()
            if (custom.isNotEmpty() && !custom.startsWith("gpt-")) add(custom)
            add("gemini-2.5-flash-preview-tts")
            add("gemini-2.5-pro-preview-tts")
            add("gemini-2.0-flash-preview-tts")
        }.distinct()

        var lastError = "Gemini TTS failed"
        for (model in candidates) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$key"
            val request = Request.Builder()
                .url(url)
                .addHeader("Content-Type", "application/json")
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            HttpClient.client.newCall(request).execute().use { response ->
                val responseBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    lastError = "HTTP ${response.code}"
                    if (response.code == 404) return@use
                    throw Exception("Gemini TTS $lastError: $responseBody")
                }
                val json = JSONObject(responseBody)
                val part = json.getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                val inline = part.getJSONObject("inlineData")
                val mime = inline.optString("mimeType", "audio/L16;rate=24000")
                val rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
                val pcm = Base64.decode(inline.getString("data"), Base64.DEFAULT)
                return pcm to rate
            }
        }
        throw Exception(lastError)
    }

    private fun requestOpenAi(text: String, key: String): ByteArray {
        val style = styleProvider()
        val model = modelProvider().trim().takeIf { it.startsWith("gpt-") || it.contains("tts") }
            ?: "gpt-4o-mini-tts"
        val body = JSONObject().apply {
            put("model", model)
            put("voice", style.openAiVoice)
            put("input", text)
            put("response_format", "mp3")
        }.toString()

        val request = Request.Builder()
            .url("https://api.openai.com/v1/audio/speech")
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Content-Type", "application/json")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        HttpClient.client.newCall(request).execute().use { response ->
            val responseBody = response.body?.bytes()
            if (!response.isSuccessful || responseBody == null) {
                throw Exception("OpenAI TTS HTTP ${response.code}")
            }
            return responseBody
        }
    }

    private fun wavFromPcm(pcm: ByteArray, sampleRate: Int): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + pcm.size)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray())
            putInt(pcm.size)
        }.array()
        return header + pcm
    }

    private fun playFile(file: File, myGen: Int) {
        if (myGen != generation) return
        try {
            val mp = MediaPlayer()
            player = mp
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener {
                it.release()
                if (player === it) player = null
            }
            mp.setOnErrorListener { p, _, _ ->
                p.release()
                if (player === p) player = null
                true
            }
            mp.prepare()
            try {
                mp.playbackParams = mp.playbackParams.setSpeed(speechRate)
            } catch (_: Exception) {
            }
            mp.start()
        } catch (e: Exception) {
            onFallback("")
        }
    }

    private fun stopPlayer() {
        try {
            player?.stop()
        } catch (_: Exception) {
        }
        try {
            player?.release()
        } catch (_: Exception) {
        }
        player = null
    }

    override fun stop() {
        generation++
        job?.cancel()
        stopPlayer()
    }

    override fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.5f, 2.0f)
    }

    override fun setPitch(pitchValue: Float) {
        pitch = pitchValue.coerceIn(0.5f, 2.0f)
    }

    override fun isSpeaking(): Boolean = try {
        player?.isPlaying ?: false
    } catch (_: Exception) {
        false
    }

    override fun release() {
        stop()
        scope.cancel()
    }
}
