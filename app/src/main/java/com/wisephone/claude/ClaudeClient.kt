package com.wisephone.claude

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A source link Claude cited (from the web search tool). */
data class Source(val url: String, val title: String)

data class ClaudeReply(val text: String, val sources: List<Source>)

class ClaudeException(message: String) : Exception(message)

/**
 * Thin wrapper over the Anthropic Messages API (POST /v1/messages), using raw HTTP via OkHttp.
 *
 * The API key and model are read fresh on every call so Settings changes apply immediately.
 * The API key is only ever placed in the x-api-key header; it is never logged.
 */
class ClaudeClient(
    private val apiKey: () -> String?,
    private val model: suspend () -> String,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        // Web-search answers can take a while.
        .readTimeout(180, TimeUnit.SECONDS)
        .callTimeout(240, TimeUnit.SECONDS)
        .build()

    /**
     * Send one user message and return Claude's text.
     *
     * @param jsonSchema if set, Claude's reply is constrained to JSON matching this schema
     *   (structured outputs). Cannot be combined with [webSearch].
     * @param webSearch if true, enables the server-side web search tool so Claude can look things up.
     * @param effort "low" for quick classification calls, "medium"/"high" for real answers.
     */
    suspend fun send(
        system: String,
        userMessage: String,
        jsonSchema: JsonObject? = null,
        webSearch: Boolean = false,
        effort: String = "medium",
        maxTokens: Int = 16000,
    ): ClaudeReply = withContext(Dispatchers.IO) {
        val key = apiKey()
        if (key.isNullOrBlank()) throw ClaudeException("No Anthropic API key. Add one in Settings.")
        val modelName = model()

        val messages = mutableListOf<JsonElement>(
            buildJsonObject {
                put("role", "user")
                put("content", userMessage)
            }
        )
        val textParts = StringBuilder()
        val sources = LinkedHashMap<String, Source>()

        // A server-tool turn can come back as "pause_turn"; we then resend so Claude continues.
        repeat(MAX_CONTINUATIONS) {
            val body = buildRequestBody(modelName, system, messages, jsonSchema, webSearch, effort, maxTokens)
            val response = post(key, modelName, body)

            val content = response["content"]?.jsonArray ?: JsonArray(emptyList())
            collectTextAndSources(content, textParts, sources)

            when (val stop = response["stop_reason"]?.jsonPrimitive?.contentOrNull) {
                "pause_turn" -> {
                    messages += buildJsonObject {
                        put("role", "assistant")
                        put("content", content)
                    }
                }
                "refusal" -> throw ClaudeException("Claude declined to answer this request.")
                "max_tokens" -> if (jsonSchema != null) {
                    throw ClaudeException("Claude's reply was cut off. Try again.")
                } else {
                    return@withContext ClaudeReply(textParts.toString().trim(), sources.values.toList())
                }
                else -> {
                    if (stop == null) throw ClaudeException("Unexpected response from Claude.")
                    return@withContext ClaudeReply(textParts.toString().trim(), sources.values.toList())
                }
            }
        }
        ClaudeReply(textParts.toString().trim(), sources.values.toList())
    }

    /** Like [send] with a schema, but returns the parsed JSON object. */
    suspend fun sendForJson(
        system: String,
        userMessage: String,
        schema: JsonObject,
        effort: String = "low",
    ): JsonObject {
        val reply = send(system, userMessage, jsonSchema = schema, effort = effort, maxTokens = 4000)
        return parseJsonObject(reply.text)
    }

    private fun buildRequestBody(
        modelName: String,
        system: String,
        messages: List<JsonElement>,
        jsonSchema: JsonObject?,
        webSearch: Boolean,
        effort: String,
        maxTokens: Int,
    ): JsonObject = buildJsonObject {
        put("model", modelName)
        put("max_tokens", maxTokens)
        put("system", system)
        put("messages", JsonArray(messages))
        if (webSearch) {
            put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("type", webSearchToolType(modelName))
                    put("name", "web_search")
                    put("max_uses", 5)
                })
            })
        }
        val supportsEffort = !modelName.contains("haiku")
        if (supportsEffort || jsonSchema != null) {
            put("output_config", buildJsonObject {
                if (supportsEffort) put("effort", effort)
                if (jsonSchema != null) {
                    put("format", buildJsonObject {
                        put("type", "json_schema")
                        put("schema", jsonSchema)
                    })
                }
            })
        }
        // On models with safety classifiers, let the API retry on a fallback model instead of
        // failing outright when a request is declined.
        if (useFallbacks(modelName)) put("fallbacks", "default")
    }

    /** Set if the API ever rejects the fallback option, so we stop sending it. */
    @Volatile private var fallbacksRejected = false

    private fun useFallbacks(modelName: String) = modelName in FALLBACK_MODELS && !fallbacksRejected

    private fun post(key: String, modelName: String, body: JsonObject): JsonObject {
        try {
            return postOnce(key, modelName, body)
        } catch (e: FallbackRejected) {
            // Retry once without the fallback option.
            fallbacksRejected = true
            return postOnce(key, modelName, JsonObject(body - "fallbacks"))
        }
    }

    private class FallbackRejected : Exception()

    private fun postOnce(key: String, modelName: String, body: JsonObject): JsonObject {
        val builder = Request.Builder()
            .url(API_URL)
            .header("x-api-key", key)
            .header("anthropic-version", "2023-06-01")
            .header("content-type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA))
        val withFallbacks = body.containsKey("fallbacks")
        if (withFallbacks) builder.header("anthropic-beta", "server-side-fallback-2026-07-01")

        try {
            http.newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code == 400 && withFallbacks && text.contains("fallback", ignoreCase = true)) {
                    throw FallbackRejected()
                }
                if (!resp.isSuccessful) throw ClaudeException(describeError(resp.code, text))
                return json.parseToJsonElement(text).jsonObject
            }
        } catch (e: IOException) {
            throw ClaudeException("Network error talking to Claude: ${e.message}")
        }
    }

    private fun collectTextAndSources(
        content: JsonArray,
        text: StringBuilder,
        sources: MutableMap<String, Source>,
    ) {
        for (block in content) {
            val obj = block.jsonObject
            when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> {
                    text.append(obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    // Citations from web search attach to text blocks.
                    obj["citations"]?.let { cites ->
                        if (cites is JsonArray) for (c in cites) {
                            val co = c.jsonObject
                            val url = co["url"]?.jsonPrimitive?.contentOrNull ?: continue
                            val title = co["title"]?.jsonPrimitive?.contentOrNull ?: url
                            sources.putIfAbsent(url, Source(url, title))
                        }
                    }
                }
            }
        }
    }

    private fun describeError(code: Int, body: String): String {
        val apiMessage = runCatching {
            json.parseToJsonElement(body).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        return when (code) {
            401 -> "Claude rejected the API key (401). Check it in Settings."
            404 -> "Model not found (404). Check the model name in Settings."
            429 -> "Rate limited by Claude (429). Wait a moment and try again."
            529, 503 -> "Claude is overloaded right now ($code). Try again shortly."
            else -> "Claude error $code: ${apiMessage ?: "unknown error"}"
        }
    }

    companion object {
        private const val API_URL = "https://api.anthropic.com/v1/messages"
        private const val MAX_CONTINUATIONS = 4
        private val JSON_MEDIA = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
        private val FALLBACK_MODELS = setOf("claude-opus-5", "claude-fable-5-1")

        /** Newer models get the dynamic-filtering web search tool; older ones the basic one. */
        private fun webSearchToolType(model: String): String {
            val basic = listOf("haiku", "sonnet-4-5", "opus-4-5", "opus-4-1", "claude-3")
            return if (basic.any { model.contains(it) }) "web_search_20250305" else "web_search_20260209"
        }

        /** Parse a JSON object from Claude's text, tolerating stray prose or code fences around it. */
        fun parseJsonObject(text: String): JsonObject {
            runCatching { return json.parseToJsonElement(text).jsonObject }
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start >= 0 && end > start) {
                runCatching { return json.parseToJsonElement(text.substring(start, end + 1)).jsonObject }
            }
            throw ClaudeException("Claude returned an unreadable reply.")
        }

        // Small helpers for building JSON schemas without a lot of noise.
        fun stringProp(description: String? = null) = buildJsonObject {
            put("type", "string")
            if (description != null) put("description", description)
        }

        fun enumProp(vararg values: String) = buildJsonObject {
            put("type", "string")
            put("enum", JsonArray(values.map { JsonPrimitive(it) }))
        }

        fun boolProp() = buildJsonObject { put("type", "boolean") }

        fun objectSchema(properties: Map<String, JsonObject>) = buildJsonObject {
            put("type", "object")
            put("properties", JsonObject(properties))
            put("required", JsonArray(properties.keys.map { JsonPrimitive(it) }))
            put("additionalProperties", false)
        }
    }
}

fun JsonObject.str(key: String): String = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()
fun JsonObject.bool(key: String): Boolean = this[key]?.jsonPrimitive?.contentOrNull == "true"
