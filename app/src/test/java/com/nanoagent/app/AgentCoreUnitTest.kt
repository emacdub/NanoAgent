package com.nanoagent.app

import com.google.mlkit.genai.common.FunctionArgValue
import com.nanoagent.app.ai.SentenceChunker
import com.nanoagent.app.data.models.OnDeviceModelCatalog
import com.nanoagent.app.data.settings.AgentSettings
import com.nanoagent.app.tools.CalculateTool
import com.nanoagent.app.tools.MathEvaluator
import com.nanoagent.app.tools.ToolRegistry
import com.nanoagent.app.voice.EndOfPromptDetector
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCoreUnitTest {

    @Test
    fun mathEvaluator_handlesArithmeticFunctionsAndPrecedence() {
        assertEquals(14.0, MathEvaluator.evaluate("2 + 3 * 4"), 1e-6)
        assertEquals(20.0, MathEvaluator.evaluate("(2 + 3) * 4"), 1e-6)
        assertEquals(16.0, MathEvaluator.evaluate("sqrt(256)"), 1e-6)
        assertEquals(8.0, MathEvaluator.evaluate("2 ^ 3"), 1e-6)
        assertEquals(94.166667, MathEvaluator.evaluate("(250 * 1.13) / 3"), 1e-4)
    }

    @Test
    fun sentenceChunker_streamsSentencesAndCleansMarkdown() {
        val chunker = SentenceChunker(minChunkChars = 12)
        val out = mutableListOf<String>()
        out += chunker.append("Hello **friend**, ")
        out += chunker.append("your 5 minute timer is running. ")
        out += chunker.append("Here is `pi = 3.14` for you!")
        chunker.flush()?.let { out += it }

        assertEquals(2, out.size)
        assertEquals("Hello friend, your 5 minute timer is running.", out[0])
        assertEquals("Here is pi = 3.14 for you!", out[1])
    }

    @Test
    fun sentenceChunker_fastFirstClauseSplitsEarlyOnClauseOnlyOnce() {
        val chunker = SentenceChunker(minChunkChars = 18, fastFirstClause = true, firstClauseMinChars = 30)
        val first = chunker.append("Sure, I can help you plan that trip to Vancouver, ")
        assertEquals(1, first.size)
        assertEquals("Sure, I can help you plan that trip to Vancouver,", first[0])

        // Subsequent clauses wait for full sentence boundary for natural cadence
        val secondPartial = chunker.append("with a budget around 1,500 dollars, and great food spots")
        assertEquals(0, secondPartial.size)
        val secondDone = chunker.append(" nearby.")
        assertEquals(1, secondDone.size)
        assertEquals("with a budget around 1,500 dollars, and great food spots nearby.", secondDone[0])
    }

    @Test
    fun toolRegistry_respectsSettingsAndExecutesCalculateTool() = runTest {
        val registry = ToolRegistry(listOf(CalculateTool()))
        val enabled = AgentSettings(enableDeviceTools = true)
        val result = registry.execute(
            toolName = "calculate",
            args = mapOf("expression" to FunctionArgValue.StringValue("12 * 12")),
            settings = enabled
        )
        assertFalse(result.isError)
        assertEquals("144", result.payload["result"])

        val disabled = AgentSettings(enableDeviceTools = false)
        val blocked = registry.execute(
            toolName = "calculate",
            args = mapOf("expression" to FunctionArgValue.StringValue("12 * 12")),
            settings = disabled
        )
        assertTrue(blocked.isError)
    }

    @Test
    fun endOfPromptDetector_extendsPauseOnMidThoughtAndRespondsCrisplyOnQuestion() {
        val base = 1150L
        val midThought = EndOfPromptDetector.computeSilenceWindowMs(
            baseSilenceMs = base,
            currentTranscript = "Can you remind me to buy milk and",
            smartExtensionEnabled = true
        )
        val hesitation = EndOfPromptDetector.computeSilenceWindowMs(
            baseSilenceMs = base,
            currentTranscript = "Set a timer for um",
            smartExtensionEnabled = true
        )
        val completeQuestion = EndOfPromptDetector.computeSilenceWindowMs(
            baseSilenceMs = base,
            currentTranscript = "What is the weather in Toronto today?",
            smartExtensionEnabled = true
        )
        val crispCommand = EndOfPromptDetector.computeSilenceWindowMs(
            baseSilenceMs = base,
            currentTranscript = "Stop",
            smartExtensionEnabled = true
        )

        assertTrue("Expected mid-thought extension > base", midThought > base)
        assertTrue("Expected hesitation extension > base", hesitation > base)
        assertTrue("Expected complete question < base", completeQuestion < base)
        assertTrue("Expected crisp command < base", crispCommand < base)
    }

    @Test
    fun adaptiveNoiseFloor_tracksAmbientNoiseAndScalesThreshold() {
        val floor = EndOfPromptDetector.AdaptiveNoiseFloor(initialFloor = 200.0)
        repeat(20) { floor.update(rms = 600.0, isLikelySpeech = false) }
        assertTrue("Noise floor should rise toward ambient noise", floor.currentFloor() > 400.0)

        val sensitive = floor.speechThreshold(sensitivity = 0.9f)
        val strict = floor.speechThreshold(sensitivity = 0.2f)
        assertTrue("Higher sensitivity should yield a lower threshold", sensitive < strict)
    }

    @Test
    fun modelCatalog_hasUniqueIdsAndVoices() {
        val ids = OnDeviceModelCatalog.ALL_MODELS.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(OnDeviceModelCatalog.SHERPA_ASR_MODELS.size >= 6)
        assertTrue(OnDeviceModelCatalog.SHERPA_TTS_MODELS.size >= 7)
        assertTrue(OnDeviceModelCatalog.KOKORO_V019_VOICES.size >= 11)
        assertTrue(OnDeviceModelCatalog.KOKORO_V10_VOICES.size >= 16)
        assertTrue(OnDeviceModelCatalog.LITERT_LLM_MODELS.size >= 3)
    }

    @Test
    fun appUpdateManager_parsesCustomManifestAndGitHubRelease() {
        val customJson = """
            {"versionCode": 12, "versionName": "1.2.0", "apkUrl": "https://example.com/app.apk", "releaseNotes": "Voice fix"}
        """.trimIndent()
        val parsedCustom = com.nanoagent.app.data.updates.AppUpdateManager.parseManifest(customJson)
        assertEquals(12, parsedCustom.versionCode)
        assertEquals("1.2.0", parsedCustom.versionName)
        assertEquals("https://example.com/app.apk", parsedCustom.apkUrl)

        val ghJson = """
            {
              "tag_name": "v1.1.42",
              "body": "Automated build",
              "assets": [
                {"name": "NanoAgent-v1.1.42.apk", "browser_download_url": "https://github.com/org/repo/releases/download/v1.1.42/NanoAgent.apk"}
              ]
            }
        """.trimIndent()
        val parsedGh = com.nanoagent.app.data.updates.AppUpdateManager.parseManifest(ghJson)
        assertEquals(42, parsedGh.versionCode)
        assertEquals("1.1.42", parsedGh.versionName)
        assertEquals("https://github.com/org/repo/releases/download/v1.1.42/NanoAgent.apk", parsedGh.apkUrl)
    }

    @Test
    fun backgroundMemoryEngine_parsesDigestAndMemoryUpdates() {
        val raw = """
            [DIGEST]
            - User is building an Android AI agent called NanoAgent.
            - Prior turns covered voice latency and OTA updates.

            [MEMORY_UPDATES]
            - User prefers fast on-device models like Gemma 4 E2B for background compaction.
            - Primary workspace is NanoAgent on Android.
        """.trimIndent()

        val parsed = com.nanoagent.app.ai.BackgroundMemoryEngine.parseCompactionOutput(raw)
        assertTrue(parsed.digest.contains("NanoAgent"))
        assertEquals(2, parsed.memoryBullets.size)
        assertTrue(parsed.memoryBullets[0].contains("Gemma 4 E2B"))
    }

    @Test
    fun persistentMemoryStore_trimsWithinContextBudget() {
        val longText = "A".repeat(4000)
        val trimmed = com.nanoagent.app.data.memory.PersistentMemoryStore.trimToBudget(longText, 500)
        assertTrue(trimmed.length <= 510)
        assertTrue(trimmed.contains("trimmed to context budget"))
    }
}
