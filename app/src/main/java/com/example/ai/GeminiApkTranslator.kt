package com.example.ai

import android.util.Log
import com.example.apk.ApkStringEntry
import com.example.apk.TranslationTargetLanguage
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
import java.util.concurrent.ConcurrentHashMap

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
                        "tr" to Schema.string(description = "Natural target UI translation preserving format specifiers")
                    )
                ),
                description = "List of translated entries matching every input id"
            )
        )
    )

    private fun buildSystemInstruction(targetLanguage: TranslationTargetLanguage) = content {
        text(
            """
            You are an expert Android mobile app localizer translating UI strings from English into natural, idiomatic ${targetLanguage.englishName}.
            Rules:
            1. Return ONLY valid JSON matching the provided schema, putting the translated string in the `tr` field.
            2. Keep EVERY Android format specifier and escape sequence verbatim and in valid target grammar order: %s, %d, %f, %1${'$'}s, %2${'$'}d, %.2f, \n, \t, {0}, {1}, HTML tags (<b>, </b>, <i>, <br/>).
            3. Use the resource `key` (e.g. btn_save, settings_title, empty_state) to pick concise, natural Android UI phrasing (buttons in infinitive/imperative, labels concise).
            4. Keep brand names or technical tokens untouched when appropriate, while translating all English words into ${targetLanguage.styleGuidance}.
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

    private val modelCache = ConcurrentHashMap<String, GenerativeModel>()

    private fun getModel(
        modelName: String,
        thinkingLevel: ThinkingLevel,
        targetLanguage: TranslationTargetLanguage
    ): GenerativeModel {
        val cacheKey = "${modelName}_${targetLanguage.code}"
        return modelCache.getOrPut(cacheKey) {
            Firebase.ai.generativeModel(
                modelName = modelName,
                generationConfig = buildGenerationConfig(thinkingLevel),
                systemInstruction = buildSystemInstruction(targetLanguage)
            )
        }
    }

    @Volatile
    private var primaryDailyQuotaExhausted = false

    @Volatile
    private var secondaryDailyQuotaExhausted = false

    suspend fun translateBatch(
        batch: List<ApkStringEntry>,
        appContextLabel: String,
        targetLanguage: TranslationTargetLanguage = TranslationTargetLanguage.RUSSIAN
    ): Map<Int, String> {
        if (batch.isEmpty()) return emptyMap()

        return try {
            executeBatchCall(batch, appContextLabel, targetLanguage)
        } catch (e: JSONException) {
            if (batch.size > 1) {
                Log.w(TAG, "Batch of ${batch.size} returned incomplete JSON; splitting in half", e)
                val mid = batch.size / 2
                val left = translateBatch(batch.subList(0, mid), appContextLabel, targetLanguage)
                val right = translateBatch(batch.subList(mid, batch.size), appContextLabel, targetLanguage)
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
        appContextLabel: String,
        targetLanguage: TranslationTargetLanguage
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
            Translate the following ${batch.size} Android UI strings from English to ${targetLanguage.englishName}:
            $inputArray
        """.trimIndent()

        val jsonString = runWithFallbackAndRetry(targetLanguage) { model ->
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
            val translated = obj.optString("tr").ifBlank { obj.optString("ru") }
            if (translated.isNotBlank()) {
                result[id] = translated
            }
        }
        return result
    }

    private fun isAppCheckFailure(e: Exception): Boolean {
        val message = e.message.orEmpty().lowercase()
        return "app check" in message || "appcheck" in message
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        val message = e.message.orEmpty().lowercase()
        if ("app check" in message || "appcheck" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
            return false
        }
        if (e is ServerException) {
            return true
        }
        return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
            TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
    }

    private fun isDailyQuotaExhausted(e: Exception): Boolean {
        val message = e.message.orEmpty().lowercase()
        return ("per day" in message || "limit: 20" in message || "free_tier_requests" in message) ||
            (e is QuotaExceededException && "quota" in message && "day" in message)
    }

    private suspend fun <T> runWithFallbackAndRetry(
        targetLanguage: TranslationTargetLanguage,
        block: suspend (GenerativeModel) -> T
    ): T {
        when (val precheck = ensureValidAppCheckToken(forceRefresh = false)) {
            is AppCheckTokenVerification.Ready -> Unit
            is AppCheckTokenVerification.Failed -> throw IllegalStateException(precheck.userMessage, precheck.cause)
        }

        val primaryModel = getModel("gemini-4-hydrogen", ThinkingLevel.LOW, targetLanguage)
        val fallbackModel = getModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, targetLanguage)
        val secondaryModel = getModel("gemini-3.8-flash", ThinkingLevel.LOW, targetLanguage)

        val attemptPlan = buildList {
            if (!primaryDailyQuotaExhausted) {
                add(Triple("primary", primaryModel, PRIMARY_TIMEOUT_MS) to 0L)
                add(Triple("fallback", fallbackModel, FALLBACK_TIMEOUT_MS) to 1_000L)
                if (!secondaryDailyQuotaExhausted) {
                    add(Triple("secondary", secondaryModel, PRIMARY_TIMEOUT_MS) to 2_500L)
                }
                add(Triple("fallback", fallbackModel, FALLBACK_TIMEOUT_MS) to 5_000L)
            } else {
                add(Triple("fallback", fallbackModel, PRIMARY_TIMEOUT_MS) to 0L)
                if (!secondaryDailyQuotaExhausted) {
                    add(Triple("secondary", secondaryModel, PRIMARY_TIMEOUT_MS) to 1_200L)
                }
                add(Triple("fallback", fallbackModel, FALLBACK_TIMEOUT_MS) to 3_500L)
                add(Triple("fallback", fallbackModel, FALLBACK_TIMEOUT_MS) to 6_000L)
            }
        }

        var lastException: Exception? = null
        var retriedAppCheck = false
        for ((index, entry) in attemptPlan.withIndex()) {
            val (modelInfo, backoffMs) = entry
            val (modelTag, model, timeoutMs) = modelInfo
            if (modelTag == "primary" && primaryDailyQuotaExhausted) continue
            if (modelTag == "secondary" && secondaryDailyQuotaExhausted) continue

            if (backoffMs > 0L) {
                currentCoroutineContext().ensureActive()
                delay(backoffMs)
            }
            try {
                return withTimeout(timeoutMs) { block(model) }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                lastException = e
                Log.w(TAG, "Attempt ${index + 1} ($modelTag) timed out after ${timeoutMs}ms", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isAppCheckFailure(e)) {
                    if (!retriedAppCheck) {
                        retriedAppCheck = true
                        Log.w(TAG, "App Check rejected token; forcing token refresh and retrying same model ($modelTag)", e)
                        when (val refreshed = ensureValidAppCheckToken(forceRefresh = true)) {
                            is AppCheckTokenVerification.Ready -> {
                                delay(350L)
                                try {
                                    return withTimeout(timeoutMs) { block(model) }
                                } catch (retryEx: CancellationException) {
                                    throw retryEx
                                } catch (retryEx: Exception) {
                                    if (isAppCheckFailure(retryEx)) {
                                        throw IllegalStateException(
                                            "Tokenul Firebase App Check este respins de server (403). Dacă APK-ul a fost compilat în GitHub Actions, verifică secretul GOOGLE_SERVICES_JSON și reîncearcă.",
                                            retryEx
                                        )
                                    }
                                    throw retryEx
                                }
                            }
                            is AppCheckTokenVerification.Failed -> {
                                throw IllegalStateException(refreshed.userMessage, refreshed.cause ?: e)
                            }
                        }
                    }
                    throw IllegalStateException(
                        "Tokenul Firebase App Check este respins de server (403). Verifică conexiunea și configurația Firebase a APK-ului.",
                        e
                    )
                }
                if (!isTransientAiFailure(e)) {
                    throw e
                }
                if (isDailyQuotaExhausted(e)) {
                    when (modelTag) {
                        "primary" -> primaryDailyQuotaExhausted = true
                        "secondary" -> secondaryDailyQuotaExhausted = true
                    }
                    Log.w(TAG, "Daily free-tier quota exhausted on $modelTag; switching permanently for session", e)
                } else {
                    Log.w(TAG, "Attempt ${index + 1} ($modelTag) hit transient overload/error: ${e.message}", e)
                }
                lastException = e
            }
        }
        throw lastException ?: IllegalStateException("Serviciul AI este temporar supraîncărcat.")
    }
}
