package com.openjarvis.voice

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class VoiceManager(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "voice_prefs"
        private const val KEY_VOICE_ENABLED = "voice_enabled"
        private const val KEY_STT_MODE = "stt_mode"
        private const val KEY_SPEAK_RESULTS = "speak_results"
        private const val KEY_SPEECH_RATE = "speech_rate"
        private const val KEY_TTS_ENGINE = "tts_engine"
        private const val KEY_TTS_STYLE = "tts_style"
        private const val KEY_TTS_API_KEY = "tts_api_key"
        private const val KEY_TTS_MODEL = "tts_model"
    }

    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        PREFS_NAME,
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private val sttEngine = AndroidSTTEngine(context)
    private val systemEngine = AndroidTTSEngine(context)
    private var ttsEngine: TTSEngine = buildCloudEngineIfNeeded()
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val _state = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    sealed class VoiceState {
        object Idle : VoiceState()
        object Recording : VoiceState()
        object Transcribing : VoiceState()
        data class Result(val text: String) : VoiceState()
        data class Error(val message: String) : VoiceState()
    }

    init {
        applyVoiceStyle()
    }

    fun isVoiceEnabled(): Boolean = prefs.getBoolean(KEY_VOICE_ENABLED, false)

    fun setVoiceEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_ENABLED, enabled).apply()
    }

    fun getSTTMode(): STTMode {
        val mode = prefs.getString(KEY_STT_MODE, STTMode.PUSH_TO_TALK.name)
        return try {
            STTMode.valueOf(mode ?: STTMode.PUSH_TO_TALK.name)
        } catch (e: Exception) {
            STTMode.PUSH_TO_TALK
        }
    }

    fun setSTTMode(mode: STTMode) {
        prefs.edit().putString(KEY_STT_MODE, mode.name).apply()
    }

    fun isSpeakResultsEnabled(): Boolean = prefs.getBoolean(KEY_SPEAK_RESULTS, true)

    fun setSpeakResultsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SPEAK_RESULTS, enabled).apply()
    }

    fun getSpeechRate(): Float = prefs.getFloat(KEY_SPEECH_RATE, 1.05f)

    fun setSpeechRate(rate: Float) {
        prefs.edit().putFloat(KEY_SPEECH_RATE, rate.coerceIn(0.5f, 2.0f)).apply()
        applyVoiceStyle()
    }

    // ---- TTS engine & voice style ----

    fun getTtsEngineType(): TtsEngineType =
        TtsEngineType.fromName(prefs.getString(KEY_TTS_ENGINE, TtsEngineType.SYSTEM.name))

    fun setTtsEngineType(type: TtsEngineType) {
        prefs.edit().putString(KEY_TTS_ENGINE, type.name).apply()
        rebuildTtsEngine()
    }

    fun getTtsStyle(): VoiceStyle =
        VoiceStyle.fromName(prefs.getString(KEY_TTS_STYLE, VoiceStyle.MAYA.name))

    fun setTtsStyle(style: VoiceStyle) {
        prefs.edit().putString(KEY_TTS_STYLE, style.name).apply()
        applyVoiceStyle()
    }

    fun getTtsApiKey(): String = prefs.getString(KEY_TTS_API_KEY, "").orEmpty()

    fun setTtsApiKey(key: String) {
        prefs.edit().putString(KEY_TTS_API_KEY, key.trim()).apply()
        rebuildTtsEngine()
    }

    fun getTtsModel(): String = prefs.getString(KEY_TTS_MODEL, "").orEmpty()

    fun setTtsModel(model: String) {
        prefs.edit().putString(KEY_TTS_MODEL, model.trim()).apply()
    }

    private fun buildCloudEngineIfNeeded(): TTSEngine {
        val type = getTtsEngineType()
        if (type == TtsEngineType.SYSTEM || getTtsApiKey().isBlank()) {
            return systemEngine
        }
        return CloudTTSEngine(
            context = context,
            provider = type,
            apiKeyProvider = { getTtsApiKey() },
            modelProvider = { getTtsModel() },
            styleProvider = { getTtsStyle() },
            onFallback = { text -> if (text.isNotBlank()) systemEngine.speak(text) }
        )
    }

    private fun rebuildTtsEngine() {
        val old = ttsEngine
        ttsEngine = buildCloudEngineIfNeeded()
        if (old !== systemEngine && old !== ttsEngine) {
            old.release()
        }
        applyVoiceStyle()
    }

    private fun applyVoiceStyle() {
        val style = getTtsStyle()
        val rate = getSpeechRate() * style.systemRate
        ttsEngine.setSpeechRate(rate)
        ttsEngine.setPitch(style.systemPitch)

        if (ttsEngine !== systemEngine) {
            systemEngine.setSpeechRate(rate)
            systemEngine.setPitch(style.systemPitch)
        }
    }

    // Push-to-talk mode
    fun startListening() {
        if (!isVoiceEnabled()) {
            _state.value = VoiceState.Error("Voice disabled in settings")
            return
        }

        scope.launch {
            _state.value = VoiceState.Recording

            sttEngine.startListening(
                onResult = { text ->
                    if (!text.isNullOrBlank()) {
                        _state.value = VoiceState.Result(text)
                        if (isSpeakResultsEnabled()) {
                            ttsEngine.speak("Heard: $text")
                        }
                    } else {
                        _state.value = VoiceState.Error("Could not understand audio")
                    }
                },
                onError = { error ->
                    _state.value = VoiceState.Error(error)
                }
            )
        }
    }

    fun stopListening(): String? {
        val text = sttEngine.stop()
        _state.value = if (!text.isNullOrBlank()) {
            VoiceState.Result(text)
        } else {
            VoiceState.Idle
        }
        return text
    }

    // Auto VAD mode
    fun startListeningWithVAD() {
        if (!isVoiceEnabled()) {
            _state.value = VoiceState.Error("Voice disabled in settings")
            return
        }

        scope.launch {
            _state.value = VoiceState.Recording
            _state.value = VoiceState.Transcribing

            // For now, use simple push-to-talk with Android's built-in VAD
            sttEngine.startListening(
                onResult = { text ->
                    if (!text.isNullOrBlank()) {
                        _state.value = VoiceState.Result(text)
                        if (isSpeakResultsEnabled()) {
                            ttsEngine.speak("Heard: $text")
                        }
                    } else {
                        _state.value = VoiceState.Idle
                    }
                },
                onError = { error ->
                    _state.value = VoiceState.Error(error)
                }
            )
        }
    }

    fun speak(text: String) {
        if (isSpeakResultsEnabled()) {
            ttsEngine.speak(text)
        }
    }

    fun stopSpeaking() {
        ttsEngine.stop()
    }

    fun resetState() {
        if (_state.value is VoiceState.Result || _state.value is VoiceState.Error) {
            _state.value = VoiceState.Idle
        }
    }

    fun release() {
        sttEngine.release()
        if (ttsEngine !== systemEngine) {
            ttsEngine.release()
        }
        systemEngine.release()
        scope.cancel()
    }
}
