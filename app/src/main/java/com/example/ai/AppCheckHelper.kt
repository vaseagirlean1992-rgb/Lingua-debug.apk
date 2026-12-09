package com.example.ai

import android.content.Context
import android.content.Intent
import android.util.Base64
import android.util.Log
import com.example.BuildConfig
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.AppCheckToken
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.nio.charset.StandardCharsets
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val APP_CHECK_STORE_PREFIX = "com.google.firebase.appcheck.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"
private const val TOKEN_FETCH_TIMEOUT_MS = 15_000L

sealed interface AppCheckTokenVerification {
    data class Ready(val token: String) : AppCheckTokenVerification
    data class Failed(val userMessage: String, val cause: Throwable? = null) : AppCheckTokenVerification
}

object AppCheckManagerState {
    @Volatile
    var appContext: Context? = null

    @Volatile
    var configuredInProcess: Boolean = false

    @Volatile
    var hasInjectedDebugToken: Boolean = false

    @Volatile
    var recaptchaActive: Boolean = false
}

fun configureAppCheck(context: Context, intent: Intent?) {
    val applicationContext = context.applicationContext ?: context
    AppCheckManagerState.appContext = applicationContext
    try {
        if (FirebaseApp.getApps(applicationContext).isEmpty()) {
            FirebaseApp.initializeApp(applicationContext)
        }

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)

            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = FirebaseApp.getInstance().persistenceKey
                val prefs = applicationContext.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                // Synchronous commit() is required before DebugAppCheckProviderFactory initializes.
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully.")

                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    DebugAppCheckProviderFactory.getInstance()
                )
                AppCheckManagerState.hasInjectedDebugToken = true
                AppCheckManagerState.recaptchaActive = false
                AppCheckManagerState.configuredInProcess = true
                Log.d(TAG, "DebugAppCheckProviderFactory installed.")
            } else {
                // Standalone device launch without an injected debug token:
                // use reCAPTCHA Enterprise when configured so physical devices pass App Check.
                AppCheckManagerState.hasInjectedDebugToken = false
                if (!installRecaptchaIfConfigured(applicationContext)) {
                    Log.w(TAG, "No debug token or reCAPTCHA key found; installing DebugAppCheckProviderFactory.")
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        DebugAppCheckProviderFactory.getInstance()
                    )
                    AppCheckManagerState.recaptchaActive = false
                }
                AppCheckManagerState.configuredInProcess = true
            }
        } else {
            AppCheckManagerState.hasInjectedDebugToken = false
            installRecaptchaIfConfigured(applicationContext)
            AppCheckManagerState.configuredInProcess = true
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}

suspend fun ensureValidAppCheckToken(forceRefresh: Boolean = false): AppCheckTokenVerification {
    val context = resolveAppContext()
        ?: return AppCheckTokenVerification.Failed(
            "Firebase nu este inițializat în acest context. Repornește aplicația și încearcă din nou."
        )

    if (!AppCheckManagerState.configuredInProcess) {
        configureAppCheck(context, null)
    }

    if (forceRefresh) {
        resetCachedTokenAndProvider(context)
    }

    val firstAttempt = fetchTokenSafely(forceRefresh = forceRefresh)
    if (firstAttempt is AppCheckTokenVerification.Ready) {
        return firstAttempt
    }

    if (!forceRefresh) {
        Log.w(TAG, "Initial App Check token check failed; clearing cache and forcing refresh.")
        resetCachedTokenAndProvider(context)
        return fetchTokenSafely(forceRefresh = true)
    }

    return firstAttempt
}

private fun resolveAppContext(): Context? {
    AppCheckManagerState.appContext?.let { return it }
    return runCatching {
        FirebaseApp.getInstance().applicationContext.also {
            AppCheckManagerState.appContext = it
        }
    }.getOrNull()
}

private fun resetCachedTokenAndProvider(context: Context) {
    runCatching {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        if (!AppCheckManagerState.hasInjectedDebugToken) {
            context.getSharedPreferences(
                "$APP_CHECK_STORE_PREFIX$persistenceKey",
                Context.MODE_PRIVATE
            ).edit().clear().commit()

            // Re-install reCAPTCHA provider factory when not using an injected debug token
            // so a previously failed RecaptchaTasksClient does not remain wedged for the session.
            installRecaptchaIfConfigured(context)
        }
    }.onFailure { err ->
        Log.w(TAG, "Failed to reset cached App Check token/provider", err)
    }
}

private suspend fun fetchTokenSafely(forceRefresh: Boolean): AppCheckTokenVerification {
    return try {
        val tokenObj = withTimeout(TOKEN_FETCH_TIMEOUT_MS) {
            FirebaseAppCheck.getInstance().getAppCheckToken(forceRefresh).awaitTask()
        }
        val rawToken = tokenObj.token
        val decodedError = extractPlaceholderTokenError(rawToken)
        if (rawToken.isBlank() || decodedError != null) {
            val detail = decodedError ?: "token gol"
            Log.e(TAG, "FirebaseAppCheck returned placeholder/error token: $detail")
            AppCheckTokenVerification.Failed(
                userMessage = buildDiagnosticAppCheckMessage(detail)
            )
        } else {
            AppCheckTokenVerification.Ready(rawToken)
        }
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) {
            throw e
        }
        Log.e(TAG, "Failed to obtain App Check token (forceRefresh=$forceRefresh)", e)
        AppCheckTokenVerification.Failed(
            userMessage = buildDiagnosticAppCheckMessage(e.localizedMessage ?: e::class.java.simpleName),
            cause = e
        )
    }
}

private fun buildDiagnosticAppCheckMessage(detail: String): String {
    val cleanDetail = detail.trim().take(160)
    return if (AppCheckManagerState.recaptchaActive) {
        "Verificarea Firebase App Check / reCAPTCHA a eșuat ($cleanDetail). Verifică conexiunea la internet și Google Play Services, apoi încearcă din nou."
    } else {
        "Verificarea Firebase App Check a eșuat ($cleanDetail). Verifică conexiunea și configurația Firebase a APK-ului."
    }
}

internal fun isFirebasePlaceholderErrorToken(token: String): Boolean {
    return extractPlaceholderTokenError(token) != null
}

private fun extractPlaceholderTokenError(token: String): String? {
    if (token.isBlank()) return "empty_token"
    val looksJsonEncoded = token.startsWith("eyJ") && token.count { it == '.' } == 0
    if (!looksJsonEncoded) return null
    return runCatching {
        val decodedBytes = Base64.decode(token, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val text = String(decodedBytes, StandardCharsets.UTF_8)
        if ("\"error\"" in text) text else null
    }.getOrNull()
}

private suspend fun Task<AppCheckToken>.awaitTask(): AppCheckToken =
    suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { exception ->
            if (cont.isActive) cont.resumeWithException(exception)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.cancel()
        }
    }

private fun installRecaptchaIfConfigured(context: Context): Boolean {
    val resId = context.resources.getIdentifier(
        RECAPTCHA_SITE_KEY_RES,
        "string",
        context.packageName
    )
    if (resId == 0) {
        Log.e(TAG, "recaptcha_site_key string resource not found in package.")
        return false
    }
    val siteKey = context.getString(resId)
    if (siteKey.isBlank()) {
        Log.e(TAG, "recaptcha_site_key resource string is blank.")
        return false
    }
    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
    )
    AppCheckManagerState.recaptchaActive = true
    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
    return true
}
