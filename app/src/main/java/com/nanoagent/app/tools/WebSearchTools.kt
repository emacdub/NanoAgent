package com.nanoagent.app.tools

import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

fun createWebSearchTools(): List<AgentTool> {
    val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()
    return listOf(
        WebSearchTool(client),
        FetchWebPageTool(client)
    )
}

class WebSearchTool(private val httpClient: OkHttpClient) : AgentTool {
    private val json = Json { ignoreUnknownKeys = true }

    override val name = "web_search"
    override val category = ToolCategory.WEB
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Search the live web for current facts, news, weather info, definitions, or encyclopedia summaries. Automatically disabled when Strict Offline Mode is enabled.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "query" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Concise search query."
                )
            ),
            required = listOf("query")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val query = args.stringArg("query")?.trim().orEmpty()
        if (query.isEmpty()) {
            return ToolExecutionResult(
                payload = mapOf("error" to "Search query cannot be empty"),
                summary = "Empty search query",
                isError = true
            )
        }

        val snippets = mutableListOf<String>()
        val encoded = URLEncoder.encode(query, "UTF-8")

        // 1. DuckDuckGo Instant Answer JSON API (no API key required)
        runCatching {
            val req = Request.Builder()
                .url("https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1")
                .header("User-Agent", "NanoAgent/1.0 (Android On-Device AI)")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val obj = json.parseToJsonElement(body).jsonObject
                    val abstractText = obj["AbstractText"]?.jsonPrimitive?.content.orEmpty()
                    val answer = obj["Answer"]?.jsonPrimitive?.content.orEmpty()
                    if (answer.isNotBlank()) snippets += "Instant Answer: $answer"
                    if (abstractText.isNotBlank()) {
                        val source = obj["AbstractSource"]?.jsonPrimitive?.content.orEmpty()
                        snippets += "Summary ($source): ${abstractText.take(600)}"
                    }
                    val related = obj["RelatedTopics"]?.jsonArray.orEmpty()
                    for (item in related.take(3)) {
                        val text = item.jsonObject["Text"]?.jsonPrimitive?.content.orEmpty()
                        if (text.isNotBlank()) snippets += "- ${text.take(240)}"
                    }
                }
            }
        }

        // 2. Wikipedia OpenSearch + Extract fallback for crisp factual summaries
        if (snippets.size < 2) {
            runCatching {
                val wikiReq = Request.Builder()
                    .url("https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&srlimit=3&utf8=1&format=json")
                    .header("User-Agent", "NanoAgent/1.0 (Android On-Device AI)")
                    .build()
                httpClient.newCall(wikiReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        val root = json.parseToJsonElement(body).jsonObject
                        val results = root["query"]?.jsonObject?.get("search")?.jsonArray.orEmpty()
                        for (entry in results) {
                            val title = entry.jsonObject["title"]?.jsonPrimitive?.content.orEmpty()
                            val snippet = entry.jsonObject["snippet"]?.jsonPrimitive?.content
                                .orEmpty()
                                .replace(HTML_TAG_REGEX, "")
                                .replace("&quot;", "\"")
                                .replace("&amp;", "&")
                            if (title.isNotBlank()) {
                                snippets += "Wikipedia [$title]: $snippet"
                            }
                        }
                    }
                }
            }
        }

        return if (snippets.isNotEmpty()) {
            val combined = snippets.joinToString("\n").take(2400)
            ToolExecutionResult(
                payload = mapOf("query" to query, "results" to combined),
                summary = "Web search: \"$query\" (${snippets.size} result(s))"
            )
        } else {
            ToolExecutionResult(
                payload = mapOf("query" to query, "results" to "No online results retrieved. Device may be offline."),
                summary = "No results for \"$query\""
            )
        }
    }

    companion object {
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
    }
}

class FetchWebPageTool(private val httpClient: OkHttpClient) : AgentTool {
    override val name = "fetch_webpage"
    override val category = ToolCategory.WEB
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Fetch and extract readable text from an HTTPS web page URL so the agent can summarize or answer questions about it.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "url" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Full https:// URL to fetch."
                )
            ),
            required = listOf("url")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val url = args.stringArg("url")?.trim().orEmpty()
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            return ToolExecutionResult(
                payload = mapOf("error" to "URL must start with http:// or https://"),
                summary = "Invalid URL",
                isError = true
            )
        }
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "NanoAgent/1.0 (Android On-Device AI)")
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                return@use ToolExecutionResult(
                    payload = mapOf("error" to "HTTP ${resp.code}"),
                    summary = "HTTP ${resp.code} fetching URL",
                    isError = true
                )
            }
            val raw = resp.body?.string().orEmpty()
            val cleaned = raw
                .replace(SCRIPT_STYLE_REGEX, " ")
                .replace(HTML_TAG_REGEX, " ")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
                .take(2800)
            ToolExecutionResult(
                payload = mapOf("url" to url, "content" to cleaned),
                summary = "Fetched ${cleaned.length} chars from $url"
            )
        }
    }

    companion object {
        private val SCRIPT_STYLE_REGEX = Regex("<(script|style)[^>]*>[\\s\\S]*?</(script|style)>", RegexOption.IGNORE_CASE)
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
