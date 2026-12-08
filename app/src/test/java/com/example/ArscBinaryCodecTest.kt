package com.example

import com.example.apk.ApkPipeline
import com.example.apk.ApkStringEntry
import com.example.apk.ArscBinaryCodec
import com.example.apk.BinaryXmlParser
import com.example.apk.SampleApkGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipFile

class ArscBinaryCodecTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sampleApk_parseRewriteAndReparseRussianStrings_preservesStructure() {
        val apkFile = tempFolder.newFile("demo.apk")
        SampleApkGenerator.generateSampleApk(apkFile)

        val session = ApkPipeline.inspectApkFile(apkFile, "demo.apk", isSample = true)
        assertEquals("com.demo.notespro", session.metadata.packageName)
        assertEquals("QuickNotes Pro", session.metadata.appLabel)
        assertEquals("2.4.0", session.metadata.versionName)
        assertEquals(18, session.strings.size)

        val createNote = session.strings.first { it.keyName == "btn_create_note" }
        val settingsTitle = session.strings.first { it.keyName == "settings_title" }
        val deleteConfirm = session.strings.first { it.keyName == "delete_confirm_message" }

        val replacements = mapOf(
            createNote.poolIndex to "Создать заметку",
            settingsTitle.poolIndex to "Настройки",
            deleteConfirm.poolIndex to "Удалить «%1\$s» навсегда? Это действие нельзя отменить."
        )

        val rewrittenArsc = ArscBinaryCodec.rewriteArsc(session.originalArscBytes, replacements)
        val reparsed = ArscBinaryCodec.parse(rewrittenArsc)

        assertEquals(session.metadata.totalPoolStrings, reparsed.globalPool.stringCount)
        assertEquals("Создать заметку", reparsed.globalPool.strings[createNote.poolIndex])
        assertEquals("Настройки", reparsed.globalPool.strings[settingsTitle.poolIndex])
        assertEquals(
            "Удалить «%1\$s» навсегда? Это действие нельзя отменить.",
            reparsed.globalPool.strings[deleteConfirm.poolIndex]
        )

        ZipFile(apkFile).use { zip ->
            val manifestBytes = zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readBytes()
            val manifest = BinaryXmlParser.parseManifest(manifestBytes, reparsed)
            assertEquals("com.demo.notespro", manifest.packageName)
            assertEquals("24", manifest.minSdk)
            assertEquals("35", manifest.targetSdk)
        }
    }

    @Test
    fun placeholderValidation_detectsMismatchedSpecifiers() {
        val valid = ApkStringEntry(
            poolIndex = 0,
            resourceId = 1,
            keyName = "msg",
            typeName = "string",
            localeTag = "default",
            originalText = "Delete %1\$s (%d items)",
            translatedText = "Удалить %1\$s (%d элементов)"
        )
        assertFalse(valid.hasPlaceholderWarning)

        val invalid = valid.copy(translatedText = "Удалить элемент")
        assertTrue(invalid.hasPlaceholderWarning)
    }
}
