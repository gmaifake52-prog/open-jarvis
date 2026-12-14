package com.openjarvis.voice

interface TTSEngine {
    fun speak(text: String)
    fun speakQueued(text: String)
    fun stop()
    fun setSpeechRate(rate: Float)
    fun setPitch(pitch: Float)
    fun isSpeaking(): Boolean
    fun release()
}

enum class TtsEngineType(val label: String, val subtitle: String) {
    SYSTEM("System (Hindi)", "Offline · Android TTS hi-IN"),
    GEMINI("Gemini Cloud", "Maya-style natural voice · Gemini API key"),
    OPENAI("OpenAI Cloud", "HD natural voice · OpenAI API key");

    companion object {
        fun fromName(name: String?): TtsEngineType =
            entries.firstOrNull { it.name == name } ?: SYSTEM
    }
}

enum class VoiceStyle(
    val label: String,
    val subtitle: String,
    val systemPitch: Float,
    val systemRate: Float,
    val geminiVoice: String,
    val openAiVoice: String
) {
    MAYA("Maya", "Warm female · classic Maya", 1.12f, 1.0f, "Kore", "sage"),
    FRIDAY("Friday", "Bright female · quick", 1.24f, 1.06f, "Aoede", "nova"),
    VENOM("Venom", "Deep male · calm", 0.68f, 0.95f, "Fenrir", "onyx");

    companion object {
        fun fromName(name: String?): VoiceStyle =
            entries.firstOrNull { it.name == name } ?: MAYA
    }
}
