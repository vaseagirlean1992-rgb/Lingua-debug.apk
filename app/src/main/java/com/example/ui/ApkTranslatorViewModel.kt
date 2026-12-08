package com.example.ui

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.ApkTranslationCoordinator
import com.example.ai.GeminiApkTranslator
import com.example.apk.ApkMetadata
import com.example.apk.ApkPipeline
import com.example.apk.ApkStringEntry
import com.example.apk.BuiltApkInfo
import com.example.apk.InstalledAppInfo
import com.example.apk.LoadedApkSession
import com.example.apk.TranslationProjectHistoryItem
import com.example.apk.TranslationTargetLanguage
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

enum class StudioTab {
    STUDIO,
    STRINGS,
    EXPORT,
    HISTORY
}

enum class StringFilter {
    ALL,
    PENDING,
    TRANSLATED,
    EDITED
}

data class ApkStudioUiState(
    val activeTab: StudioTab = StudioTab.STUDIO,
    val isLoadingApk: Boolean = false,
    val metadata: ApkMetadata? = null,
    val strings: List<ApkStringEntry> = emptyList(),
    val isTranslating: Boolean = false,
    val translatedBatchProgress: Int = 0,
    val totalBatchTarget: Int = 0,
    val elapsedMillis: Long = 0L,
    val estimatedRemainingMillis: Long? = null,
    val lastCompletedDurationMillis: Long? = null,
    val isBuildingApk: Boolean = false,
    val builtApkInfo: BuiltApkInfo? = null,
    val searchQuery: String = "",
    val filterMode: StringFilter = StringFilter.ALL,
    val editingEntry: ApkStringEntry? = null,
    val translatingSinglePoolIndex: Int? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val history: List<TranslationProjectHistoryItem> = emptyList(),
    val showInstalledAppsSheet: Boolean = false,
    val isLoadingInstalledApps: Boolean = false,
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val installedAppSearchQuery: String = "",
    val includeSystemApps: Boolean = false,
    val targetLanguage: TranslationTargetLanguage = TranslationTargetLanguage.RUSSIAN
) {
    val translatedCount: Int
        get() = strings.count { it.isTranslated }

    val selectedCount: Int
        get() = strings.count { it.isSelectedForTranslation }

    val pendingSelectedCount: Int
        get() = strings.count { it.isSelectedForTranslation && !it.isTranslated }

    val estimatedTotalRemainingTextSeconds: Long
        get() {
            val batches = ((pendingSelectedCount + 44) / 45).coerceAtLeast(1)
            return if (pendingSelectedCount == 0) 0L else batches * 4L
        }

    val warningCount: Int
        get() = strings.count { it.isSelectedForTranslation && it.hasPlaceholderWarning }

    val filteredStrings: List<ApkStringEntry>
        get() {
            val q = searchQuery.trim().lowercase()
            return strings.filter { entry ->
                val matchesFilter = when (filterMode) {
                    StringFilter.ALL -> true
                    StringFilter.PENDING -> !entry.isTranslated
                    StringFilter.TRANSLATED -> entry.isTranslated
                    StringFilter.EDITED -> entry.isEditedManually
                }
                val matchesQuery = if (q.isEmpty()) true else {
                    entry.keyName.lowercase().contains(q) ||
                        entry.originalText.lowercase().contains(q) ||
                        entry.translatedText?.lowercase()?.contains(q) == true
                }
                matchesFilter && matchesQuery
            }
        }
}

class ApkTranslatorViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "ApkTranslatorVM"
    }

    private val translator = GeminiApkTranslator()
    private var currentSession: LoadedApkSession? = null
    private var pendingExtractedApp: InstalledAppInfo? = null

    private val _uiState = MutableStateFlow(
        ApkStudioUiState(history = ApkPipeline.loadHistory(application))
    )
    val uiState: StateFlow<ApkStudioUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            ApkTranslationCoordinator.snapshot.collect { snap ->
                _uiState.update { current ->
                    val updatedStrings = if (snap.translatedResults.isNotEmpty()) {
                        current.strings.map { entry ->
                            val ru = snap.translatedResults[entry.poolIndex]
                            if (ru != null && entry.translatedText != ru) {
                                entry.copy(translatedText = ru)
                            } else {
                                entry
                            }
                        }
                    } else {
                        current.strings
                    }

                    current.copy(
                        strings = updatedStrings,
                        isTranslating = snap.isRunning,
                        translatedBatchProgress = snap.completedInRun,
                        totalBatchTarget = snap.totalInRun,
                        elapsedMillis = snap.elapsedMillis,
                        estimatedRemainingMillis = snap.estimatedRemainingMillis,
                        lastCompletedDurationMillis = snap.lastCompletedDurationMillis
                            ?: current.lastCompletedDurationMillis,
                        errorMessage = snap.errorMessage ?: current.errorMessage,
                        statusMessage = snap.statusMessage ?: current.statusMessage,
                        builtApkInfo = if (snap.isRunning) null else current.builtApkInfo
                    )
                }
                if (snap.errorMessage != null || snap.statusMessage != null) {
                    ApkTranslationCoordinator.clearMessages()
                }
            }
        }
    }

    fun setActiveTab(tab: StudioTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun setTargetLanguage(language: TranslationTargetLanguage) {
        _uiState.update { current ->
            if (current.targetLanguage == language || current.isTranslating) {
                return@update current
            }
            val clearedStrings = if (current.strings.any { it.isTranslated }) {
                current.strings.map { it.copy(translatedText = null, isEditedManually = false) }
            } else {
                current.strings
            }
            current.copy(
                targetLanguage = language,
                strings = clearedStrings,
                editingEntry = null,
                builtApkInfo = null,
                lastCompletedDurationMillis = null,
                elapsedMillis = 0L,
                estimatedRemainingMillis = null,
                statusMessage = if (current.strings.any { it.isTranslated }) {
                    "Limba țintă a fost schimbată în ${language.displayNameRo}. Traducerile anterioare au fost resetate."
                } else null
            )
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setFilterMode(filter: StringFilter) {
        _uiState.update { it.copy(filterMode = filter) }
    }

    fun openEditor(entry: ApkStringEntry?) {
        _uiState.update { it.copy(editingEntry = entry) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun clearStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun importApkUri(uri: Uri) {
        if (_uiState.value.isTranslating) {
            ApkTranslationCoordinator.stopService(getApplication())
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingApk = true,
                    errorMessage = null,
                    statusMessage = null,
                    builtApkInfo = null,
                    lastCompletedDurationMillis = null,
                    elapsedMillis = 0L
                )
            }
            try {
                val session = ApkPipeline.inspectApkFromUri(getApplication(), uri)
                currentSession = session
                _uiState.update {
                    it.copy(
                        isLoadingApk = false,
                        metadata = session.metadata,
                        strings = session.strings,
                        statusMessage = "APK încărcat: ${session.strings.size} șiruri pregătite pentru traducere."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to inspect APK from URI", e)
                _uiState.update {
                    it.copy(
                        isLoadingApk = false,
                        errorMessage = e.localizedMessage ?: "Nu s-a putut analiza fișierul APK."
                    )
                }
            }
        }
    }

    fun loadSampleApk() {
        if (_uiState.value.isTranslating) {
            ApkTranslationCoordinator.stopService(getApplication())
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingApk = true,
                    errorMessage = null,
                    statusMessage = null,
                    builtApkInfo = null,
                    lastCompletedDurationMillis = null,
                    elapsedMillis = 0L
                )
            }
            try {
                val session = ApkPipeline.createAndInspectSampleApk(getApplication())
                currentSession = session
                _uiState.update {
                    it.copy(
                        isLoadingApk = false,
                        metadata = session.metadata,
                        strings = session.strings,
                        statusMessage = "APK demonstrativ încărcat (${session.strings.size} șiruri)."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load sample APK", e)
                _uiState.update {
                    it.copy(
                        isLoadingApk = false,
                        errorMessage = e.localizedMessage ?: "Eroare la generarea APK-ului demonstrativ."
                    )
                }
            }
        }
    }

    fun openInstalledAppsPicker() {
        _uiState.update {
            it.copy(
                showInstalledAppsSheet = true,
                isLoadingInstalledApps = true,
                installedAppSearchQuery = ""
            )
        }
        viewModelScope.launch {
            try {
                val apps = ApkPipeline.listInstalledApps(getApplication())
                _uiState.update {
                    it.copy(
                        isLoadingInstalledApps = false,
                        installedApps = apps
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to list installed apps", e)
                _uiState.update {
                    it.copy(
                        isLoadingInstalledApps = false,
                        errorMessage = e.localizedMessage ?: "Nu s-au putut încărca aplicațiile instalate."
                    )
                }
            }
        }
    }

    fun dismissInstalledAppsPicker() {
        _uiState.update { it.copy(showInstalledAppsSheet = false) }
    }

    fun setInstalledAppSearchQuery(query: String) {
        _uiState.update { it.copy(installedAppSearchQuery = query) }
    }

    fun toggleIncludeSystemApps(include: Boolean) {
        _uiState.update { it.copy(includeSystemApps = include) }
    }

    fun importInstalledApp(app: InstalledAppInfo) {
        if (_uiState.value.isTranslating) {
            ApkTranslationCoordinator.stopService(getApplication())
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    showInstalledAppsSheet = false,
                    isLoadingApk = true,
                    errorMessage = null,
                    statusMessage = null,
                    builtApkInfo = null,
                    lastCompletedDurationMillis = null,
                    elapsedMillis = 0L
                )
            }
            try {
                val session = ApkPipeline.extractAndInspectInstalledApp(getApplication(), app)
                currentSession = session
                val splitNote = if (app.isSplitApk) {
                    " (unificat ${app.splitCount + 1} splituri într-un APK complet)"
                } else ""
                _uiState.update {
                    it.copy(
                        isLoadingApk = false,
                        metadata = session.metadata,
                        strings = session.strings,
                        statusMessage = "APK extras din ${app.appLabel}$splitNote: ${session.strings.size} șiruri pregătite."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to extract APK from installed app", e)
                _uiState.update {
                    it.copy(
                        isLoadingApk = false,
                        errorMessage = e.localizedMessage ?: "Nu s-a putut extrage APK-ul din ${app.appLabel}."
                    )
                }
            }
        }
    }

    fun setPendingExtractedApp(app: InstalledAppInfo) {
        pendingExtractedApp = app
    }

    fun saveExtractedApkToUri(targetUri: Uri) {
        val app = pendingExtractedApp ?: return
        pendingExtractedApp = null
        viewModelScope.launch {
            try {
                ApkPipeline.saveInstalledAppAsApkToUri(getApplication(), app, targetUri)
                val extra = if (app.isSplitApk) " (unificat din ${app.splitCount + 1} splituri)" else ""
                _uiState.update { it.copy(statusMessage = "APK-ul original a fost extras$extra și salvat cu succes.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save extracted original APK", e)
                _uiState.update {
                    it.copy(errorMessage = e.localizedMessage ?: "Nu s-a putut salva APK-ul extras.")
                }
            }
        }
    }

    private fun ensureFirebaseReady(): Boolean {
        val ctx = getApplication<Application>()
        if (FirebaseApp.getApps(ctx).isNotEmpty()) return true
        return FirebaseApp.initializeApp(ctx) != null
    }

    fun startBatchTranslation() {
        val state = _uiState.value
        if (state.isTranslating) return
        if (!ensureFirebaseReady()) {
            _uiState.update {
                it.copy(
                    errorMessage = "Firebase nu este inițializat în acest APK (lipsește app/google-services.json la compilare). Adaugă secretul GOOGLE_SERVICES_JSON în GitHub Actions și reconstruiește APK-ul."
                )
            }
            return
        }
        val pending = state.strings.filter { it.isSelectedForTranslation && !it.isTranslated }
        if (pending.isEmpty()) {
            _uiState.update { it.copy(statusMessage = "Toate șirurile selectate sunt deja traduse.") }
            return
        }

        val appContextLabel = state.metadata?.appLabel ?: "Android App"
        ApkTranslationCoordinator.startServiceFor(
            context = getApplication(),
            entries = pending,
            appLabel = appContextLabel,
            targetLanguage = state.targetLanguage
        )
    }

    fun cancelTranslation() {
        ApkTranslationCoordinator.stopService(getApplication())
    }

    fun translateSingleEntry(poolIndex: Int) {
        if (!ensureFirebaseReady()) {
            _uiState.update {
                it.copy(
                    errorMessage = "Firebase nu este inițializat în acest APK (lipsește app/google-services.json la compilare)."
                )
            }
            return
        }
        val state = _uiState.value
        val entry = state.strings.find { it.poolIndex == poolIndex } ?: return
        val appContextLabel = state.metadata?.appLabel ?: "Android App"
        val targetLang = state.targetLanguage
        viewModelScope.launch {
            _uiState.update { it.copy(translatingSinglePoolIndex = poolIndex, errorMessage = null) }
            try {
                val result = translator.translateBatch(listOf(entry), appContextLabel, targetLang)
                val translated = result[poolIndex]
                _uiState.update { current ->
                    val updatedList = current.strings.map {
                        if (it.poolIndex == poolIndex && translated != null) {
                            it.copy(translatedText = translated, isEditedManually = false)
                        } else it
                    }
                    val updatedEditing = updatedList.find { it.poolIndex == poolIndex }
                    current.copy(
                        strings = updatedList,
                        editingEntry = if (current.editingEntry?.poolIndex == poolIndex) updatedEditing else current.editingEntry,
                        translatingSinglePoolIndex = null,
                        builtApkInfo = null
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Single translation timed out", e)
                _uiState.update {
                    it.copy(
                        translatingSinglePoolIndex = null,
                        errorMessage = "Traducerea șirului a expirat. Încearcă din nou."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Single translation failed", e)
                _uiState.update {
                    it.copy(
                        translatingSinglePoolIndex = null,
                        errorMessage = e.localizedMessage ?: "Nu s-a putut traduce șirul."
                    )
                }
            }
        }
    }

    fun updateManualTranslation(poolIndex: Int, newRussianText: String) {
        _uiState.update { current ->
            val updated = current.strings.map { entry ->
                if (entry.poolIndex == poolIndex) {
                    entry.copy(
                        translatedText = newRussianText.ifBlank { null },
                        isEditedManually = newRussianText.isNotBlank()
                    )
                } else entry
            }
            current.copy(
                strings = updated,
                editingEntry = null,
                builtApkInfo = null
            )
        }
    }

    fun toggleEntrySelection(poolIndex: Int) {
        _uiState.update { current ->
            current.copy(
                strings = current.strings.map {
                    if (it.poolIndex == poolIndex) it.copy(isSelectedForTranslation = !it.isSelectedForTranslation)
                    else it
                },
                builtApkInfo = null
            )
        }
    }

    fun selectAllEntries(selected: Boolean) {
        _uiState.update { current ->
            current.copy(
                strings = current.strings.map { it.copy(isSelectedForTranslation = selected) },
                builtApkInfo = null
            )
        }
    }

    fun buildAndSignApk() {
        val session = currentSession ?: return
        val state = _uiState.value
        val entries = state.strings
        val targetLang = state.targetLanguage
        viewModelScope.launch {
            _uiState.update { it.copy(isBuildingApk = true, errorMessage = null, statusMessage = null) }
            try {
                val built = ApkPipeline.buildAndSignTranslatedApk(getApplication(), session, entries, targetLang)
                val historyItem = TranslationProjectHistoryItem(
                    id = UUID.randomUUID().toString(),
                    fileName = session.metadata.fileName,
                    packageName = session.metadata.packageName,
                    appLabel = session.metadata.appLabel,
                    totalStrings = entries.size,
                    translatedStrings = built.translatedCount,
                    timestampMillis = System.currentTimeMillis(),
                    outputFileName = built.outputFileName,
                    targetLanguageCode = targetLang.code
                )
                ApkPipeline.appendHistory(getApplication(), historyItem)
                _uiState.update {
                    it.copy(
                        isBuildingApk = false,
                        builtApkInfo = built,
                        history = ApkPipeline.loadHistory(getApplication()),
                        statusMessage = "APK reconstruit și semnat cu succes (${built.signatureSchemes})."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to rebuild/sign APK", e)
                _uiState.update {
                    it.copy(
                        isBuildingApk = false,
                        errorMessage = e.localizedMessage ?: "Reconstruirea APK-ului a eșuat."
                    )
                }
            }
        }
    }

    fun saveBuiltApkToUri(targetUri: Uri) {
        val path = _uiState.value.builtApkInfo?.outputFilePath ?: return
        viewModelScope.launch {
            try {
                ApkPipeline.copyFileToUri(getApplication(), File(path), targetUri)
                _uiState.update { it.copy(statusMessage = "APK-ul tradus a fost salvat cu succes.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save built APK", e)
                _uiState.update {
                    it.copy(errorMessage = e.localizedMessage ?: "Nu s-a putut salva fișierul APK.")
                }
            }
        }
    }

    fun clearHistory() {
        ApkPipeline.clearHistory(getApplication())
        _uiState.update { it.copy(history = emptyList(), statusMessage = "Istoricul a fost șters.") }
    }
}
