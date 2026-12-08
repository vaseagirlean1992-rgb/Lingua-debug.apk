package com.example.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.apk.ApkStringEntry
import com.example.apk.TranslationTargetLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

data class TranslationRunSnapshot(
    val isRunning: Boolean = false,
    val completedInRun: Int = 0,
    val totalInRun: Int = 0,
    val elapsedMillis: Long = 0L,
    val estimatedRemainingMillis: Long? = null,
    val lastCompletedDurationMillis: Long? = null,
    val targetLanguage: TranslationTargetLanguage = TranslationTargetLanguage.RUSSIAN,
    val translatedResults: Map<Int, String> = emptyMap(),
    val errorMessage: String? = null,
    val statusMessage: String? = null
)

object ApkTranslationCoordinator {
    private val _snapshot = MutableStateFlow(TranslationRunSnapshot())
    val snapshot: StateFlow<TranslationRunSnapshot> = _snapshot.asStateFlow()

    @Volatile
    var pendingBatchEntries: List<ApkStringEntry> = emptyList()
        private set

    @Volatile
    var appContextLabel: String = "Android App"
        private set

    @Volatile
    var targetLanguage: TranslationTargetLanguage = TranslationTargetLanguage.RUSSIAN
        private set

    fun startServiceFor(
        context: Context,
        entries: List<ApkStringEntry>,
        appLabel: String,
        targetLanguage: TranslationTargetLanguage = TranslationTargetLanguage.RUSSIAN
    ) {
        pendingBatchEntries = entries
        appContextLabel = appLabel
        this.targetLanguage = targetLanguage
        _snapshot.value = TranslationRunSnapshot(
            isRunning = true,
            completedInRun = 0,
            totalInRun = entries.size,
            elapsedMillis = 0L,
            estimatedRemainingMillis = estimateInitialDurationMs(entries.size),
            lastCompletedDurationMillis = null,
            targetLanguage = targetLanguage,
            translatedResults = emptyMap(),
            errorMessage = null,
            statusMessage = null
        )
        val intent = Intent(context, ApkTranslationService::class.java).apply {
            action = ApkTranslationService.ACTION_START
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun stopService(context: Context) {
        val intent = Intent(context, ApkTranslationService::class.java).apply {
            action = ApkTranslationService.ACTION_STOP
        }
        context.startService(intent)
    }

    fun clearMessages() {
        _snapshot.update { it.copy(errorMessage = null, statusMessage = null) }
    }

    internal fun updateSnapshot(transform: (TranslationRunSnapshot) -> TranslationRunSnapshot) {
        _snapshot.update(transform)
    }

    private fun estimateInitialDurationMs(count: Int): Long {
        val batches = ((count + 44) / 45).coerceAtLeast(1)
        return batches * 4_500L
    }
}

class ApkTranslationService : Service() {

    companion object {
        private const val TAG = "ApkTranslationService"
        private const val CHANNEL_ID = "apk_translation_channel"
        private const val NOTIFICATION_ID = 1042
        private const val BATCH_SIZE = 45

        const val ACTION_START = "com.example.action.START_TRANSLATION"
        const val ACTION_STOP = "com.example.action.STOP_TRANSLATION"

        fun formatDuration(millis: Long): String {
            val totalSeconds = (millis / 1000L).coerceAtLeast(0L)
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return if (hours > 0) {
                String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val translator = GeminiApkTranslator()
    private var translationJob: Job? = null
    private var tickerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            cancelAndStop("Traducerea a fost oprită.")
            return START_NOT_STICKY
        }

        val entries = ApkTranslationCoordinator.pendingBatchEntries
        val appLabel = ApkTranslationCoordinator.appContextLabel
        val targetLang = ApkTranslationCoordinator.targetLanguage
        if (entries.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat(
            buildNotification(
                completed = 0,
                total = entries.size,
                elapsedMillis = 0L,
                etaMillis = ApkTranslationCoordinator.snapshot.value.estimatedRemainingMillis,
                targetLanguage = targetLang
            )
        )
        acquireWakeLock()
        startTranslationWork(entries, appLabel, targetLang)

        return START_NOT_STICKY
    }

    private fun startTranslationWork(
        entries: List<ApkStringEntry>,
        appLabel: String,
        targetLanguage: TranslationTargetLanguage
    ) {
        translationJob?.cancel()
        tickerJob?.cancel()

        val startTime = System.currentTimeMillis()
        var completedCount = 0

        tickerJob = serviceScope.launch {
            while (isActive) {
                delay(1_000L)
                val elapsed = System.currentTimeMillis() - startTime
                val snap = ApkTranslationCoordinator.snapshot.value
                val eta = computeEta(elapsed, snap.completedInRun, snap.totalInRun, snap.estimatedRemainingMillis)
                ApkTranslationCoordinator.updateSnapshot {
                    it.copy(
                        elapsedMillis = elapsed,
                        estimatedRemainingMillis = eta
                    )
                }
                if (elapsed % 2_000L < 1_000L) {
                    updateNotification(snap.completedInRun, snap.totalInRun, elapsed, eta, targetLanguage)
                }
            }
        }

        translationJob = serviceScope.launch {
            try {
                val batches = entries.chunked(BATCH_SIZE)
                for ((batchIndex, batch) in batches.withIndex()) {
                    if (batchIndex > 0) {
                        delay(350L)
                    }
                    val translatedMap = translator.translateBatch(batch, appLabel, targetLanguage)
                    completedCount += batch.size
                    val elapsed = System.currentTimeMillis() - startTime
                    val eta = computeEta(elapsed, completedCount, entries.size, null)

                    ApkTranslationCoordinator.updateSnapshot { current ->
                        val merged = LinkedHashMap(current.translatedResults)
                        merged.putAll(translatedMap)
                        current.copy(
                            completedInRun = completedCount,
                            elapsedMillis = elapsed,
                            estimatedRemainingMillis = eta,
                            translatedResults = merged
                        )
                    }
                    updateNotification(completedCount, entries.size, elapsed, eta, targetLanguage)
                }

                val totalElapsed = System.currentTimeMillis() - startTime
                tickerJob?.cancel()
                ApkTranslationCoordinator.updateSnapshot {
                    it.copy(
                        isRunning = false,
                        elapsedMillis = totalElapsed,
                        estimatedRemainingMillis = 0L,
                        lastCompletedDurationMillis = totalElapsed,
                        statusMessage = "Traducere ${targetLanguage.inLanguageRo} finalizată pentru $completedCount șiruri în ${formatDuration(totalElapsed)}."
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Translation service timed out", e)
                val totalElapsed = System.currentTimeMillis() - startTime
                tickerJob?.cancel()
                ApkTranslationCoordinator.updateSnapshot {
                    it.copy(
                        isRunning = false,
                        elapsedMillis = totalElapsed,
                        errorMessage = "Traducerea a expirat (timeout). Poți relua traducerea pentru șirurile rămase."
                    )
                }
            } catch (e: CancellationException) {
                tickerJob?.cancel()
                val totalElapsed = System.currentTimeMillis() - startTime
                ApkTranslationCoordinator.updateSnapshot {
                    it.copy(
                        isRunning = false,
                        elapsedMillis = totalElapsed,
                        statusMessage = "Traducerea a fost oprită la ${formatDuration(totalElapsed)}."
                    )
                }
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Translation service failed", e)
                val totalElapsed = System.currentTimeMillis() - startTime
                tickerJob?.cancel()
                ApkTranslationCoordinator.updateSnapshot {
                    it.copy(
                        isRunning = false,
                        elapsedMillis = totalElapsed,
                        errorMessage = e.localizedMessage ?: "Traducerea AI a eșuat."
                    )
                }
            } finally {
                releaseWakeLock()
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun computeEta(
        elapsedMillis: Long,
        completed: Int,
        total: Int,
        previousEta: Long?
    ): Long? {
        if (total <= 0) return 0L
        val remaining = (total - completed).coerceAtLeast(0)
        if (remaining == 0) return 0L
        return if (completed > 0 && elapsedMillis > 0L) {
            val msPerItem = elapsedMillis.toDouble() / completed.toDouble()
            (msPerItem * remaining).toLong()
        } else {
            previousEta
        }
    }

    private fun cancelAndStop(message: String) {
        translationJob?.cancel()
        tickerJob?.cancel()
        ApkTranslationCoordinator.updateSnapshot {
            it.copy(
                isRunning = false,
                statusMessage = message
            )
        }
        releaseWakeLock()
        stopForegroundCompat()
        stopSelf()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ApkLingua:TranslationWakeLock").apply {
            setReferenceCounted(false)
            acquire(20 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Traducere APK în fundal",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Afișează progresul și cronometrul traducerii chiar și cu ecranul blocat."
            }
            manager?.createNotificationChannel(channel)
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun updateNotification(
        completed: Int,
        total: Int,
        elapsedMillis: Long,
        etaMillis: Long?,
        targetLanguage: TranslationTargetLanguage
    ) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(
            NOTIFICATION_ID,
            buildNotification(completed, total, elapsedMillis, etaMillis, targetLanguage)
        )
    }

    private fun buildNotification(
        completed: Int,
        total: Int,
        elapsedMillis: Long,
        etaMillis: Long?,
        targetLanguage: TranslationTargetLanguage
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ApkTranslationService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val etaText = if (etaMillis != null && etaMillis > 0L) {
            " • Rămas ~${formatDuration(etaMillis)}"
        } else ""
        val contentText = "$completed / $total șiruri • Timp: ${formatDuration(elapsedMillis)}$etaText"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("APK Lingua traduce ${targetLanguage.inLanguageRo}...")
            .setContentText(contentText)
            .setProgress(total.coerceAtLeast(1), completed, completed == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, "Oprește", stopIntent)
            .build()
    }

    override fun onDestroy() {
        tickerJob?.cancel()
        translationJob?.cancel()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }
}
