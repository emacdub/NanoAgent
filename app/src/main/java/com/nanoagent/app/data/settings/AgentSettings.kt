package com.nanoagent.app.data.settings

enum class LlmRuntimeBackend {
    AICORE,
    LITERT_LM
}

enum class ModelTierPreference(
    val shortName: String,
    val label: String,
    val subtitle: String,
    val runtime: LlmRuntimeBackend,
    val catalogModelId: String? = null
) {
    GEMMA4_E4B_PREVIEW(
        shortName = "Gemma 4 E4B",
        label = "Gemma 4 E4B (AICore)",
        subtitle = "Gemini Nano 4 Full via AICore — highest reasoning & agentic quality",
        runtime = LlmRuntimeBackend.AICORE
    ),
    GEMMA4_E2B_PREVIEW(
        shortName = "Gemma 4 E2B",
        label = "Gemma 4 E2B (AICore)",
        subtitle = "Gemini Nano 4 Fast via AICore — 3x faster low-latency voice",
        runtime = LlmRuntimeBackend.AICORE
    ),
    STABLE_FULL(
        shortName = "Gemini Nano 4",
        label = "Gemini Nano Stable (Full)",
        subtitle = "Production Android AICore full model",
        runtime = LlmRuntimeBackend.AICORE
    ),
    STABLE_FAST(
        shortName = "Gemini Nano Fast",
        label = "Gemini Nano Stable (Fast)",
        subtitle = "Fast production Android AICore model",
        runtime = LlmRuntimeBackend.AICORE
    ),
    LITERT_GEMMA4_E4B(
        shortName = "Gemma 4 E4B Local",
        label = "Gemma 4 E4B (LiteRT-LM)",
        subtitle = "Standalone on-device .litertlm (~3.6 GB, GPU/CPU, works without AICore Preview)",
        runtime = LlmRuntimeBackend.LITERT_LM,
        catalogModelId = "litert_gemma4_e4b"
    ),
    LITERT_GEMMA4_E2B(
        shortName = "Gemma 4 E2B Local",
        label = "Gemma 4 E2B (LiteRT-LM)",
        subtitle = "Standalone fast edge .litertlm (~2.6 GB, GPU/CPU)",
        runtime = LlmRuntimeBackend.LITERT_LM,
        catalogModelId = "litert_gemma4_e2b"
    ),
    LITERT_QWEN3_0_6B(
        shortName = "Qwen 3 0.6B Local",
        label = "Qwen 3 0.6B (LiteRT-LM)",
        subtitle = "Ultra-fast ~600 MB local reasoning model",
        runtime = LlmRuntimeBackend.LITERT_LM,
        catalogModelId = "litert_qwen3_06b"
    ),
    LITERT_CUSTOM(
        shortName = "Custom LiteRT-LM",
        label = "Custom Local .litertlm File",
        subtitle = "Load any .litertlm file imported from device storage",
        runtime = LlmRuntimeBackend.LITERT_LM
    )
}

enum class LiteRtHardwareBackend(val label: String) {
    GPU("GPU (OpenCL — Fastest)"),
    CPU("CPU (YNNPACK — Universal)")
}

enum class SttEnginePreference(
    val label: String,
    val subtitle: String,
    val sherpaCatalogId: String? = null
) {
    MLKIT_GENAI_ADVANCED(
        label = "ML Kit GenAI Speech (Advanced)",
        subtitle = "On-device AICore speech model with automatic fallback"
    ),
    MLKIT_GENAI_BASIC(
        label = "ML Kit Speech (Basic)",
        subtitle = "Fast local Google speech model (Android 12+)"
    ),
    SHERPA_MOONSHINE_TINY(
        label = "Moonshine Tiny EN (On-Device ONNX)",
        subtitle = "Ultra-fast ~48 MB CPU neural ASR + Silero VAD",
        sherpaCatalogId = "moonshine_tiny_en"
    ),
    SHERPA_MOONSHINE_BASE(
        label = "Moonshine Base EN (On-Device ONNX)",
        subtitle = "High-accuracy ~102 MB English ASR + Silero VAD",
        sherpaCatalogId = "moonshine_base_en"
    ),
    SHERPA_PARAKEET_TDT_06B(
        label = "NVIDIA Parakeet TDT 0.6B (ONNX)",
        subtitle = "SOTA ~640 MB English punctuation-aware ASR + Silero VAD",
        sherpaCatalogId = "parakeet_tdt_06b"
    ),
    SHERPA_WHISPER_TINY_EN(
        label = "Whisper Tiny EN (On-Device ONNX)",
        subtitle = "Compact ~110 MB OpenAI Whisper + Silero VAD",
        sherpaCatalogId = "whisper_tiny_en"
    ),
    SHERPA_WHISPER_BASE_EN(
        label = "Whisper Base EN (On-Device ONNX)",
        subtitle = "Accurate ~195 MB OpenAI Whisper + Silero VAD",
        sherpaCatalogId = "whisper_base_en"
    ),
    SHERPA_SENSEVOICE_MULTI(
        label = "SenseVoice Small Multilingual (ONNX)",
        subtitle = "Fast ~230 MB EN/ZH/JA/KO/YUE ASR + Silero VAD",
        sherpaCatalogId = "sensevoice_multi"
    ),
    PLATFORM_OFFLINE(
        label = "Android Offline SpeechRecognizer",
        subtitle = "System offline speech recognizer fallback"
    )
}

enum class TtsEnginePreference(
    val label: String,
    val subtitle: String,
    val sherpaCatalogId: String? = null
) {
    MLKIT_GENAI(
        label = "ML Kit GenAI TTS (Neural)",
        subtitle = "Google on-device neural voices (8 voices, live word highlight)"
    ),
    SHERPA_KOKORO_EN_V019(
        label = "Kokoro v0.19 EN (On-Device ONNX)",
        subtitle = "11 studio-quality US/UK neural voices (~115 MB)",
        sherpaCatalogId = "kokoro_en_v019"
    ),
    SHERPA_KOKORO_MULTI_V10(
        label = "Kokoro v1.0 Multilingual (ONNX)",
        subtitle = "16 curated studio voices across accents (~132 MB)",
        sherpaCatalogId = "kokoro_multi_v10"
    ),
    SHERPA_KITTEN_NANO_V02(
        label = "KittenTTS Nano v0.2 (On-Device ONNX)",
        subtitle = "Ultra-lightweight ~28 MB multi-speaker TTS (8 voices)",
        sherpaCatalogId = "kitten_nano_v02"
    ),
    SHERPA_PIPER_LESSAC(
        label = "Piper VITS — Lessac US Female",
        subtitle = "Fast ~25 MB local CPU neural TTS",
        sherpaCatalogId = "piper_lessac_us"
    ),
    SHERPA_PIPER_RYAN(
        label = "Piper VITS — Ryan US Male",
        subtitle = "Fast ~25 MB natural American male TTS",
        sherpaCatalogId = "piper_ryan_us"
    ),
    SHERPA_PIPER_AMY(
        label = "Piper VITS — Amy US Female",
        subtitle = "Fast ~25 MB conversational female TTS",
        sherpaCatalogId = "piper_amy_us"
    ),
    SHERPA_PIPER_ALBA(
        label = "Piper VITS — Alba UK Female",
        subtitle = "Fast ~25 MB British neural TTS",
        sherpaCatalogId = "piper_alba_uk"
    ),
    PLATFORM(
        label = "Android Platform TTS",
        subtitle = "System TextToSpeech engine fallback"
    )
}

data class AgentSettings(
    // Model & Runtime configuration
    val modelTier: ModelTierPreference = ModelTierPreference.GEMMA4_E4B_PREVIEW,
    val liteRtBackend: LiteRtHardwareBackend = LiteRtHardwareBackend.GPU,
    val customLiteRtModelPath: String = "",
    val enableThinking: Boolean = true,
    val showThoughtsInChat: Boolean = true,
    val temperature: Float = 0.4f,
    val topK: Int = 40,
    val maxOutputTokens: Int = 1024,
    val maxAgentTurns: Int = 6,
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,

    // Speech-to-Text & Text-to-Speech configuration
    val sttEngine: SttEnginePreference = SttEnginePreference.MLKIT_GENAI_ADVANCED,
    val ttsEngine: TtsEnginePreference = TtsEnginePreference.MLKIT_GENAI,
    val enableVoiceTts: Boolean = true,
    val voiceLocaleTag: String = "en-US",
    val preferredTtsVoiceName: String = "star02",
    val ttsSpeechRate: Float = 1.0f,
    val ttsPitch: Float = 1.0f,
    val autoSpeakInChat: Boolean = false,

    // Natural Hands-Free Voice Loop (Auto End-of-Prompt & Barge-In)
    val autoEndOfSpeechMs: Long = 850L,
    val smartTrailingPauseExtension: Boolean = true,
    val useNeuralSileroVad: Boolean = true,
    val enableBargeIn: Boolean = true,
    val bargeInSensitivity: Float = 0.6f, // 0.0 (strict) to 1.0 (sensitive)
    val autoRestartListening: Boolean = true,

    // Tool & Privacy controls
    val enableDeviceTools: Boolean = true,
    val enableNotesTools: Boolean = true,
    val enableMemoryTools: Boolean = true,
    val enableWebSearchTools: Boolean = true,
    val strictOfflineMode: Boolean = false,

    // Main Control Agent & Background Persistent Memory Engine (Control Agent ONLY)
    val controlAgentSystemPrompt: String = DEFAULT_CONTROL_AGENT_SYSTEM_PROMPT,
    val backgroundMemoryModelTier: ModelTierPreference = ModelTierPreference.GEMMA4_E2B_PREVIEW,
    val enableAutoBackgroundMemory: Boolean = true,

    // Live OTA APK Update Feed URL (e.g. GitHub Pages latest.json or custom host)
    val updateManifestUrl: String = DEFAULT_UPDATE_MANIFEST_URL
) {
    companion object {
        const val DEFAULT_UPDATE_MANIFEST_URL = "https://emacdub.github.io/NanoAgent/latest.json"
        const val DEFAULT_SYSTEM_PROMPT =
            "You are a helpful, concise on-device AI assistant running locally on Android. " +
                "Answer clearly and directly."
        const val DEFAULT_CONTROL_AGENT_SYSTEM_PROMPT =
            "You are NanoAgent, the user's persistent Main Control Agent running locally on Android (inspired by OpenClaw & Hermes). " +
                "You maintain long-term continuity via your permanent memory file (MEMORY.md) and compacted conversation context. " +
                "Proactively update permanent memory with update_permanent_memory when the user shares durable preferences, projects, or decisions. " +
                "For parallel, research, or longer tasks, spin off autonomous worker agents using spawn_sub_agent and track them with list_agents. " +
                "Use device, notes, memory, and web tools whenever helpful. Keep spoken replies concise and natural."
    }
}
