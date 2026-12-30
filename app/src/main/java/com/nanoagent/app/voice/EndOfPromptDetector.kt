package com.nanoagent.app.voice

/**
 * Natural turn-taking helper that calculates context-aware end-of-prompt silence windows
 * and tracks adaptive ambient noise floors so voice mode feels responsive without cutting
 * the user off mid-sentence.
 */
object EndOfPromptDetector {

    private val TRAILING_CONTINUATION_WORDS = setOf(
        "and", "but", "or", "so", "because", "if", "that", "which", "who",
        "to", "for", "of", "in", "on", "at", "with", "about", "from", "into",
        "the", "a", "an", "my", "your", "our", "their", "this", "these",
        "um", "uh", "uhh", "umm", "hmm", "like", "well", "actually", "basically"
    )

    private val CRISP_SHORT_COMMANDS = setOf(
        "stop", "cancel", "yes", "no", "yeah", "nope", "okay", "ok", "thanks",
        "thank", "hello", "hi", "hey", "bye", "repeat", "louder", "quieter", "pause"
    )

    /**
     * Computes how long to wait after the last detected speech before locking in the prompt.
     */
    fun computeSilenceWindowMs(
        baseSilenceMs: Long,
        currentTranscript: String,
        smartExtensionEnabled: Boolean
    ): Long {
        val clampedBase = baseSilenceMs.coerceIn(550L, 4000L)
        if (!smartExtensionEnabled) return clampedBase

        val trimmed = currentTranscript.trim()
        if (trimmed.isEmpty()) return clampedBase

        val lastChar = trimmed.last()
        val words = trimmed
            .lowercase()
            .split(Regex("\\s+"))
            .map { it.trim(',', '.', '?', '!', ';', ':', '"', '\'') }
            .filter { it.isNotEmpty() }

        if (words.isEmpty()) return clampedBase
        val lastWord = words.last()

        // Comma or ellipsis strongly indicates the speaker is mid-thought
        if (lastChar == ',' || trimmed.endsWith("...") || lastChar == ';') {
            return (clampedBase + 650L).coerceAtMost(4200L)
        }

        // Trailing conjunction, preposition, or filler word -> give speaker breathing room
        if (lastWord in TRAILING_CONTINUATION_WORDS) {
            return (clampedBase + 650L).coerceAtMost(4200L)
        }

        // Complete question or punctuation-terminated sentence -> respond crisply
        if ((lastChar == '?' || lastChar == '!' || lastChar == '.') && words.size >= 3) {
            return (clampedBase * 0.72f).toLong().coerceAtLeast(550L)
        }

        // Crisp 1-word command like "stop" or "yes"
        if (words.size == 1 && lastWord in CRISP_SHORT_COMMANDS) {
            return (clampedBase * 0.75f).toLong().coerceAtLeast(580L)
        }

        // Very short 1-2 word fragment might be start of a longer prompt
        if (words.size <= 2) {
            return (clampedBase + 200L).coerceAtMost(3600L)
        }

        return clampedBase
    }

    /**
     * Tracks ambient room RMS so energy-based VAD adapts cleanly from quiet bedrooms to noisy cafes.
     */
    class AdaptiveNoiseFloor(initialFloor: Double = 240.0) {
        private var noiseFloor = initialFloor

        fun update(rms: Double, isLikelySpeech: Boolean) {
            if (!isLikelySpeech) {
                noiseFloor = (noiseFloor * 0.92 + rms * 0.08).coerceIn(120.0, 2600.0)
            }
        }

        fun speechThreshold(sensitivity: Float): Double {
            val sens = sensitivity.coerceIn(0f, 1f)
            // Higher sensitivity -> tighter multiplier above ambient floor
            val multiplier = 3.2 - (sens * 1.45) // 1.75x .. 3.2x ambient floor
            val minimumDelta = 520.0 - (sens * 260.0) // 260 .. 520 RMS
            return maxOf(noiseFloor * multiplier, noiseFloor + minimumDelta)
        }

        fun currentFloor(): Double = noiseFloor
    }
}
