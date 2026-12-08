package com.example.apk

data class ApkStringEntry(
    val poolIndex: Int,
    val resourceId: Int,
    val keyName: String,
    val typeName: String,
    val localeTag: String,
    val originalText: String,
    val translatedText: String? = null,
    val isEditedManually: Boolean = false,
    val isSelectedForTranslation: Boolean = true
) {
    val isTranslated: Boolean
        get() = !translatedText.isNullOrBlank()

    val hasPlaceholderWarning: Boolean
        get() {
            val target = translatedText ?: return false
            val srcTokens = PLACEHOLDER_REGEX.findAll(originalText).map { it.value }.toList()
            val dstTokens = PLACEHOLDER_REGEX.findAll(target).map { it.value }.toList()
            return srcTokens.sorted() != dstTokens.sorted()
        }

    companion object {
        private val PLACEHOLDER_REGEX = Regex("%(?:\\d+\\$)?[-+# 0,(]*(?:\\d+)?(?:\\.\\d+)?[a-zA-Z%]|\\{\\d+\\}")
    }
}

data class ApkMetadata(
    val fileName: String,
    val fileSizeBytes: Long,
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: String,
    val minSdk: String,
    val targetSdk: String,
    val totalPoolStrings: Int,
    val translatableCount: Int,
    val existingLocales: List<String>,
    val isSampleApk: Boolean = false,
    val isSplitBaseApk: Boolean = false,
    val detectedFramework: String? = null
)

data class BuiltApkInfo(
    val outputFilePath: String,
    val outputFileName: String,
    val fileSizeBytes: Long,
    val translatedCount: Int,
    val sha256Hex: String,
    val signatureSchemes: String
)

data class TranslationProjectHistoryItem(
    val id: String,
    val fileName: String,
    val packageName: String,
    val appLabel: String,
    val totalStrings: Int,
    val translatedStrings: Int,
    val timestampMillis: Long,
    val outputFileName: String?
)

data class InstalledAppInfo(
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: Long,
    val sourceApkPath: String,
    val fileSizeBytes: Long,
    val isSplitApk: Boolean,
    val splitCount: Int,
    val isSystemApp: Boolean,
    val splitApkPaths: List<String> = emptyList()
)
