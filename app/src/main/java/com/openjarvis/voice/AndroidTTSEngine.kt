package com.openjarvis.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

class AndroidTTSEngine(private val context: Context) : TTSEngine {

    private var tts: TextToSpeech? = null
    private var isReady = false
    private var speechRate = 1.05f
    private var pitch = 1.12f
    private var pendingText: String? = null
    private var pendingQueued = false

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                isReady = true
                applyHindiLocale()
                tts?.setSpeechRate(speechRate)
                tts?.setPitch(pitch)

                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {}
                    override fun onError(utteranceId: String?) {}
                })

                pendingText?.let { text ->
                    pendingText = null
                    if (pendingQueued) speakQueued(text) else speak(text)
                }
            }
        }
    }

    private fun applyHindiLocale() {
        val engine = tts ?: return
        val hindi = Locale("hi", "IN")
        val result = engine.setLanguage(hindi)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            val fallback = engine.setLanguage(Locale.getDefault())
            if (fallback == TextToSpeech.LANG_MISSING_DATA || fallback == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.language = Locale.US
            }
        }
    }

    private fun clean(text: String): String =
        text
            .replace(Regex("\\[\\{.*?\\}\\]"), "")
            .replace(Regex("[\\[\\]{}\":]"), " ")
            .trim()

    override fun speak(text: String) {
        val clean = clean(text)
        if (clean.isBlank()) return
        if (!isReady) {
            pendingText = text
            pendingQueued = false
            return
        }
        val utteranceId = "jarvis_${UUID.randomUUID()}"
        tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    override fun speakQueued(text: String) {
        val clean = clean(text)
        if (clean.isBlank()) return
        if (!isReady) {
            pendingText = text
            pendingQueued = true
            return
        }
        val utteranceId = "jarvis_${UUID.randomUUID()}"
        tts?.speak(clean, TextToSpeech.QUEUE_ADD, null, utteranceId)
    }

    override fun stop() {
        pendingText = null
        tts?.stop()
    }

    override fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.5f, 2.0f)
        tts?.setSpeechRate(speechRate)
    }

    override fun setPitch(pitchValue: Float) {
        pitch = pitchValue.coerceIn(0.5f, 2.0f)
        tts?.setPitch(pitch)
    }

    fun getSpeechRate(): Float = speechRate
    fun getPitch(): Float = pitch

    override fun isSpeaking(): Boolean = tts?.isSpeaking ?: false

    override fun release() {
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
