package com.example.ai

import android.util.Log
import com.example.apk.ApkStringEntry
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class GeminiApkTranslator {

    companion object {
        private const val TAG = "GeminiApkTranslator"
        private const val PRIMARY_TIMEOUT_MS = 25_000L
        private const val FALLBACK_TIMEOUT_MS = 35_000L

        private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|500|502|503|504)\\b")
        private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
        private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
            "unavailable",
            "overloaded",
            "high demand",
            "resource exhausted",
            "resource_exhausted",
            "quota",
            "rate limit",
            "too many requests",
            "deadline exceeded",
            "try again",
            "something unexpected",
            "internal error"
        )
    }

    private val translationBatchSchema = Schema.obj(
        properties = mapOf(
            "translations" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "id" to Schema.integer(description = "Original poolIndex integer from input"),
                        "ru" to Schema.string(description = "Natural Russian UI translation preserving format specifiers")
                    )
                ),
                description = "List of translated entries matching every input id"
            )
        )
    )

    private val sharedSystemInstruction = content {
        text(
            """
            You are an expert Android mobile app localizer translating UI strings from English into natural, idiomatic Russian (Русский).
            Rules:
            1. Return ONLY valid JSON matching the provided schema.
            2. Keep EVERY Android format specifier and escape sequence verbatim and in valid Russian grammar order: %s, %d, %f, %1${'$'}s, %2${'$'}d, %.2f, \n, \t, {0}, {1}, HTML tags (<b>, </b>, <i>, <br/>).
            3. Use the resource `key` (e.g. btn_save, settings_title, empty_state) to pick concise, natural Android UI phrasing (buttons in infinitive/imperative, labels concise).
            4. Keep brand names or technical tokens untouched when appropriate, while translating all English words into Russian Cyrillic.
            5. Return an item for every single `id` in the input array.
            """.trimIndent()
        )
    }

    private fun buildGenerationConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = translationBatchSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildGenerationConfig(ThinkingLevel.LOW),
            systemInstruction = sharedSystemInstruction
        )
    }

    private val fallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildGenerationConfig(ThinkingLevel.MINIMAL),
            systemInstruction = sharedSystemInstruction
        )
    }

    suspend fun translateBatch(
        batch: List<ApkStringEntry>,
        appContextLabel: String
    ): Map<Int, String> {
        if (batch.isEmpty()) return emptyMap()

        return try {
            executeBatchCall(batch, appContextLabel)
        } catch (e: JSONException) {
            if (batch.size > 1) {
                Log.w(TAG, "Batch of ${batch.size} returned incomplete JSON; splitting in half", e)
                val mid = batch.size / 2
                val left = translateBatch(batch.subList(0, mid), appContextLabel)
                val right = translateBatch(batch.subList(mid, batch.size), appContextLabel)
                LinkedHashMap<Int, String>(left.size + right.size).apply {
                    putAll(left)
                    putAll(right)
                }
            } else {
                throw e
            }
        }
    }

    private suspend fun executeBatchCall(
        batch: List<ApkStringEntry>,
        appContextLabel: String
    ): Map<Int, String> {
        val inputArray = JSONArray()
        for (item in batch) {
            inputArray.put(
                JSONObject().apply {
                    put("id", item.poolIndex)
                    put("key", item.keyName)
                    put("type", item.typeName)
                    put("en", item.originalText)
                }
            )
        }

        val prompt = """
            App name/context: "$appContextLabel"
            Translate the following ${batch.size} Android UI strings from English to Russian:
            $inputArray
        """.trimIndent()

        val jsonString = runWithFallbackAndRetry { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                }
            }
            buffer.toString()
        }

        if (jsonString.isBlank()) {
            throw IllegalStateException("Modelul AI a returnat un răspuns gol.")
        }

        val root = JSONObject(jsonString)
        val arr = root.getJSONArray("translations")
        val result = LinkedHashMap<Int, String>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val id = obj.getInt("id")
            val ru = obj.getString("ru")
            if (ru.isNotBlank()) {
                result[id] = ru
            }
        }
        return result
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        val message = e.message.orEmpty().lowercase()
        if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
            return false
        }
        if (e is ServerException) {
            return true
        }
        return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
            TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
    }

    private suspend fun <T> runWithFallbackAndRetry(
        block: suspend (GenerativeModel) -> T
    ): T {
        val attempts = listOf(
            Triple(primaryModel, PRIMARY_TIMEOUT_MS, 0L),
            Triple(fallbackModel, FALLBACK_TIMEOUT_MS, 1_200L),
            Triple(fallbackModel, FALLBACK_TIMEOUT_MS, 3_500L),
            Triple(primaryModel, PRIMARY_TIMEOUT_MS, 6_000L)
        )

        var lastException: Exception? = null
        for ((index, attempt) in attempts.withIndex()) {
            val (model, timeoutMs, backoffMs) = attempt
            if (backoffMs > 0L) {
                currentCoroutineContext().ensureActive()
                delay(backoffMs)
            }
            try {
                return withTimeout(timeoutMs) { block(model) }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                lastException = e
                Log.w(TAG, "Attempt ${index + 1} timed out after ${timeoutMs}ms", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isTransientAiFailure(e)) {
                    throw e
                }
                lastException = e
                Log.w(TAG, "Attempt ${index + 1} hit transient overload/error: ${e.message}", e)
            }
        }
        throw lastException ?: IllegalStateException("Serviciul AI este temporar supraîncărcat.")
    }
}
