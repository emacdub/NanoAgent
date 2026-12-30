package com.nanoagent.app.ai

/**
 * Buffers streamed LLM tokens and emits complete, speakable sentences as early as possible
 * so local TTS starts speaking with minimal latency while Gemma 4 E4B is still generating.
 */
class SentenceChunker(
    private val minChunkChars: Int = 24,
    private val fastFirstClause: Boolean = false,
    private val firstClauseMinChars: Int = 34
) {
    private val buffer = StringBuilder()
    private var emittedAnyChunk = false

    fun append(token: String): List<String> {
        if (token.isEmpty()) return emptyList()
        buffer.append(token)
        return extractReadySentences()
    }

    fun flush(): String? {
        val remaining = cleanForSpeech(buffer.toString())
        buffer.clear()
        return remaining.takeIf { it.isNotBlank() }
    }

    fun reset() {
        buffer.clear()
        emittedAnyChunk = false
    }

    private fun extractReadySentences(): List<String> {
        val ready = mutableListOf<String>()
        while (true) {
            val splitIndex = findSentenceBoundary(buffer)
            if (splitIndex < 0) break
            val raw = buffer.substring(0, splitIndex + 1)
            buffer.delete(0, splitIndex + 1)
            val cleaned = cleanForSpeech(raw)
            if (cleaned.isNotBlank()) {
                emittedAnyChunk = true
                ready += cleaned
            }
        }
        return ready
    }

    private fun findSentenceBoundary(text: CharSequence): Int {
        if (text.length < minChunkChars) return -1
        for (i in minChunkChars until text.length) {
            val c = text[i]
            if (c == '\n') return i
            if (c == '.' || c == '!' || c == '?') {
                val next = text.getOrNull(i + 1)
                if (next == null || next.isWhitespace() || next == '"' || next == ')') {
                    // Avoid splitting decimal numbers like 3.14
                    val prev = text.getOrNull(i - 1)
                    if (c == '.' && prev != null && prev.isDigit() && next != null && next.isDigit()) {
                        continue
                    }
                    return i
                }
            }
            // For the very first spoken chunk in Voice Mode, allow an early clause split
            // so TTS begins speaking immediately instead of waiting for a long sentence to end.
            if (fastFirstClause && !emittedAnyChunk && i >= firstClauseMinChars &&
                (c == ',' || c == ';' || c == ':' || c == '—')
            ) {
                val next = text.getOrNull(i + 1)
                val prev = text.getOrNull(i - 1)
                val isNumericSeparator = prev != null && prev.isDigit() && next != null && next.isDigit()
                if (!isNumericSeparator && (next == null || next.isWhitespace())) {
                    return i
                }
            }
        }
        return -1
    }

    companion object {
        private val MARKDOWN_LINK_REGEX = Regex("\\[([^\\]]+)]\\([^)]+\\)")
        private val CODE_FENCE_REGEX = Regex("```[\\s\\S]*?```")
        private val INLINE_MARKDOWN_REGEX = Regex("[*_`#~>]+")
        private val WHITESPACE_REGEX = Regex("\\s+")

        fun cleanForSpeech(input: String): String {
            return input
                .replace(CODE_FENCE_REGEX, " code snippet ")
                .replace(MARKDOWN_LINK_REGEX, "$1")
                .replace(INLINE_MARKDOWN_REGEX, "")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
        }
    }
}
