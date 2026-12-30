package com.nanoagent.app.data.models

import com.nanoagent.app.voice.VoiceOption

enum class ModelKind {
    VAD,
    ASR,
    TTS,
    LLM
}

enum class ArchiveFormat {
    SINGLE_FILE,
    TAR_BZ2
}

enum class SherpaAsrArch {
    MOONSHINE,
    WHISPER,
    PARAKEET_TDT,
    SENSE_VOICE
}

enum class SherpaTtsArch {
    KOKORO,
    KITTEN,
    VITS_PIPER
}

data class DownloadableModelSpec(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val kind: ModelKind,
    val downloadUrl: String,
    val archiveFormat: ArchiveFormat,
    val approxSizeMb: Int,
    val dirName: String,
    val primaryFileName: String? = null,
    val asrArch: SherpaAsrArch? = null,
    val ttsArch: SherpaTtsArch? = null,
    val voices: List<VoiceOption> = emptyList()
)

object OnDeviceModelCatalog {

    val SILERO_VAD = DownloadableModelSpec(
        id = "silero_vad",
        displayName = "Silero VAD v5",
        subtitle = "Neural voice activity detection for natural end-of-prompt & barge-in",
        kind = ModelKind.VAD,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
        archiveFormat = ArchiveFormat.SINGLE_FILE,
        approxSizeMb = 2,
        dirName = "vad",
        primaryFileName = "silero_vad.onnx"
    )

    val SHERPA_ASR_MODELS: List<DownloadableModelSpec> = listOf(
        DownloadableModelSpec(
            id = "moonshine_tiny_en",
            displayName = "Moonshine Tiny EN (int8)",
            subtitle = "Ultra-fast local CPU English ASR — ideal for low-latency voice",
            kind = ModelKind.ASR,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-moonshine-tiny-en-int8.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 48,
            dirName = "asr/moonshine_tiny_en",
            asrArch = SherpaAsrArch.MOONSHINE
        ),
        DownloadableModelSpec(
            id = "moonshine_base_en",
            displayName = "Moonshine Base EN (int8)",
            subtitle = "Higher accuracy fast English ASR on-device",
            kind = ModelKind.ASR,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-moonshine-base-en-int8.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 102,
            dirName = "asr/moonshine_base_en",
            asrArch = SherpaAsrArch.MOONSHINE
        ),
        DownloadableModelSpec(
            id = "parakeet_tdt_06b",
            displayName = "NVIDIA Parakeet TDT 0.6B v2 (int8)",
            subtitle = "State-of-the-art punctuation-aware English ASR",
            kind = ModelKind.ASR,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 640,
            dirName = "asr/parakeet_tdt_06b",
            asrArch = SherpaAsrArch.PARAKEET_TDT
        ),
        DownloadableModelSpec(
            id = "whisper_tiny_en",
            displayName = "Whisper Tiny EN",
            subtitle = "Compact OpenAI Whisper local ONNX model",
            kind = ModelKind.ASR,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.en.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 110,
            dirName = "asr/whisper_tiny_en",
            asrArch = SherpaAsrArch.WHISPER
        ),
        DownloadableModelSpec(
            id = "whisper_base_en",
            displayName = "Whisper Base EN",
            subtitle = "Balanced accuracy OpenAI Whisper local ONNX model",
            kind = ModelKind.ASR,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.en.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 195,
            dirName = "asr/whisper_base_en",
            asrArch = SherpaAsrArch.WHISPER
        ),
        DownloadableModelSpec(
            id = "sensevoice_multi",
            displayName = "SenseVoice Small Multilingual (int8)",
            subtitle = "Fast multilingual ASR (EN, ZH, JA, KO, YUE)",
            kind = ModelKind.ASR,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 230,
            dirName = "asr/sensevoice_multi",
            asrArch = SherpaAsrArch.SENSE_VOICE
        )
    )

    val KOKORO_V019_VOICES: List<VoiceOption> = listOf(
        VoiceOption("10", "Heart (US Female)", "Warm, expressive flagship Kokoro voice", "en-US", true),
        VoiceOption("0", "Bella (US Female)", "Clear, friendly conversational voice", "en-US", true),
        VoiceOption("1", "Sarah (US Female)", "Calm, natural studio narrator", "en-US", true),
        VoiceOption("2", "Nicole (US Female)", "Soft, relaxed assistant voice", "en-US", true),
        VoiceOption("3", "Sky (US Female)", "Bright, energetic voice", "en-US", true),
        VoiceOption("4", "Adam (US Male)", "Crisp, clear male voice", "en-US", true),
        VoiceOption("5", "Michael (US Male)", "Deep, warm male voice", "en-US", true),
        VoiceOption("6", "Emma (UK Female)", "Natural British female voice", "en-GB", true),
        VoiceOption("7", "Isabella (UK Female)", "Poised British female voice", "en-GB", true),
        VoiceOption("8", "George (UK Male)", "Refined British male voice", "en-GB", true),
        VoiceOption("9", "Lewis (UK Male)", "Friendly British male voice", "en-GB", true)
    )

    val KOKORO_V10_VOICES: List<VoiceOption> = listOf(
        VoiceOption("3", "Heart (US Female)", "Expressive flagship Kokoro v1.0 voice", "en-US", true),
        VoiceOption("2", "Bella (US Female)", "Clear, warm American female", "en-US", true),
        VoiceOption("0", "Alloy (US Female)", "Balanced neutral voice", "en-US", true),
        VoiceOption("1", "Aoede (US Female)", "Melodic conversational voice", "en-US", true),
        VoiceOption("5", "Kore (US Female)", "Crisp assistant voice", "en-US", true),
        VoiceOption("6", "Nicole (US Female)", "Gentle, soft-spoken voice", "en-US", true),
        VoiceOption("7", "Nova (US Female)", "Bright modern voice", "en-US", true),
        VoiceOption("9", "Sarah (US Female)", "Natural newsreader voice", "en-US", true),
        VoiceOption("10", "Sky (US Female)", "Lively conversational voice", "en-US", true),
        VoiceOption("11", "Adam (US Male)", "Clear American male", "en-US", true),
        VoiceOption("12", "Echo (US Male)", "Smooth, resonant male", "en-US", true),
        VoiceOption("14", "Fenrir (US Male)", "Deep authoritative male", "en-US", true),
        VoiceOption("16", "Michael (US Male)", "Warm natural male", "en-US", true),
        VoiceOption("18", "Puck (US Male)", "Playful, upbeat male", "en-US", true),
        VoiceOption("21", "Emma (UK Female)", "British studio female", "en-GB", true),
        VoiceOption("26", "George (UK Male)", "British studio male", "en-GB", true)
    )

    val KITTEN_NANO_VOICES: List<VoiceOption> = listOf(
        VoiceOption("0", "Bella (Female)", "Lightweight KittenTTS expressive female", "en-US", true),
        VoiceOption("1", "Jasper (Male)", "Lightweight KittenTTS male", "en-US", true),
        VoiceOption("2", "Luna (Female)", "Soft KittenTTS female", "en-US", true),
        VoiceOption("3", "Bruno (Male)", "Deep KittenTTS male", "en-US", true),
        VoiceOption("4", "Rosie (Female)", "Bright KittenTTS female", "en-US", true),
        VoiceOption("5", "Hugo (Male)", "Warm KittenTTS male", "en-US", true),
        VoiceOption("6", "Kiki (Female)", "Upbeat KittenTTS female", "en-US", true),
        VoiceOption("7", "Leo (Male)", "Young conversational male", "en-US", true)
    )

    val SHERPA_TTS_MODELS: List<DownloadableModelSpec> = listOf(
        DownloadableModelSpec(
            id = "kokoro_en_v019",
            displayName = "Kokoro v0.19 EN (int8)",
            subtitle = "11 ultra-natural US/UK voices — top quality on-device neural TTS",
            kind = ModelKind.TTS,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-en-v0_19.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 115,
            dirName = "tts/kokoro_en_v019",
            ttsArch = SherpaTtsArch.KOKORO,
            voices = KOKORO_V019_VOICES
        ),
        DownloadableModelSpec(
            id = "kokoro_multi_v10",
            displayName = "Kokoro v1.0 Multilingual (int8)",
            subtitle = "50+ multi-accent & multilingual voices (16 curated presets)",
            kind = ModelKind.TTS,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 132,
            dirName = "tts/kokoro_multi_v10",
            ttsArch = SherpaTtsArch.KOKORO,
            voices = KOKORO_V10_VOICES
        ),
        DownloadableModelSpec(
            id = "kitten_nano_v02",
            displayName = "KittenTTS Nano v0.2 (fp16)",
            subtitle = "Ultra-compact ~28 MB multi-speaker neural TTS (8 voices)",
            kind = ModelKind.TTS,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kitten-nano-en-v0_2-fp16.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 28,
            dirName = "tts/kitten_nano_v02",
            ttsArch = SherpaTtsArch.KITTEN,
            voices = KITTEN_NANO_VOICES
        ),
        DownloadableModelSpec(
            id = "piper_lessac_us",
            displayName = "Piper VITS — Lessac (US Female)",
            subtitle = "Ultra-fast ~25 MB local CPU neural TTS",
            kind = ModelKind.TTS,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-lessac-medium-int8.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 25,
            dirName = "tts/piper_lessac_us",
            ttsArch = SherpaTtsArch.VITS_PIPER,
            voices = listOf(VoiceOption("0", "Lessac (US Female)", "Crisp Piper VITS studio female", "en-US", true))
        ),
        DownloadableModelSpec(
            id = "piper_ryan_us",
            displayName = "Piper VITS — Ryan (US Male)",
            subtitle = "Fast ~25 MB natural American male neural TTS",
            kind = ModelKind.TTS,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-ryan-medium-int8.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 25,
            dirName = "tts/piper_ryan_us",
            ttsArch = SherpaTtsArch.VITS_PIPER,
            voices = listOf(VoiceOption("0", "Ryan (US Male)", "Warm Piper VITS American male", "en-US", true))
        ),
        DownloadableModelSpec(
            id = "piper_amy_us",
            displayName = "Piper VITS — Amy (US Female)",
            subtitle = "Fast ~25 MB friendly American female neural TTS",
            kind = ModelKind.TTS,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-amy-medium-int8.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 25,
            dirName = "tts/piper_amy_us",
            ttsArch = SherpaTtsArch.VITS_PIPER,
            voices = listOf(VoiceOption("0", "Amy (US Female)", "Friendly Piper VITS female", "en-US", true))
        ),
        DownloadableModelSpec(
            id = "piper_alba_uk",
            displayName = "Piper VITS — Alba (UK Female)",
            subtitle = "Fast ~25 MB natural Scottish/British neural TTS",
            kind = ModelKind.TTS,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_GB-alba-medium-int8.tar.bz2",
            archiveFormat = ArchiveFormat.TAR_BZ2,
            approxSizeMb = 25,
            dirName = "tts/piper_alba_uk",
            ttsArch = SherpaTtsArch.VITS_PIPER,
            voices = listOf(VoiceOption("0", "Alba (UK Female)", "Natural British/Scottish Piper voice", "en-GB", true))
        )
    )

    val LITERT_LLM_MODELS: List<DownloadableModelSpec> = listOf(
        DownloadableModelSpec(
            id = "litert_gemma4_e4b",
            displayName = "Gemma 4 E4B (LiteRT-LM)",
            subtitle = "Full 4B-effective multimodal & reasoning model (standalone GPU/CPU)",
            kind = ModelKind.LLM,
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
            archiveFormat = ArchiveFormat.SINGLE_FILE,
            approxSizeMb = 3650,
            dirName = "llm",
            primaryFileName = "gemma-4-E4B-it.litertlm"
        ),
        DownloadableModelSpec(
            id = "litert_gemma4_e2b",
            displayName = "Gemma 4 E2B (LiteRT-LM)",
            subtitle = "Fast 2B-effective edge model (standalone GPU/CPU)",
            kind = ModelKind.LLM,
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            archiveFormat = ArchiveFormat.SINGLE_FILE,
            approxSizeMb = 2580,
            dirName = "llm",
            primaryFileName = "gemma-4-E2B-it.litertlm"
        ),
        DownloadableModelSpec(
            id = "litert_qwen3_06b",
            displayName = "Qwen 3 0.6B (LiteRT-LM)",
            subtitle = "Ultra-light ~600 MB local reasoning model for instant responses",
            kind = ModelKind.LLM,
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm",
            archiveFormat = ArchiveFormat.SINGLE_FILE,
            approxSizeMb = 610,
            dirName = "llm",
            primaryFileName = "Qwen3-0.6B.litertlm"
        )
    )

    val ALL_MODELS: List<DownloadableModelSpec> =
        listOf(SILERO_VAD) + SHERPA_ASR_MODELS + SHERPA_TTS_MODELS + LITERT_LLM_MODELS

    fun findById(id: String): DownloadableModelSpec? = ALL_MODELS.firstOrNull { it.id == id }
}
