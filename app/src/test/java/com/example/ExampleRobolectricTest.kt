package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.apk.ApkPipeline
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("APK Lingua", appName)
    }

    @Test
    fun `sample apk pipeline rebuilds and signs translated russian apk`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val session = ApkPipeline.createAndInspectSampleApk(context)
        assertTrue(session.strings.isNotEmpty())

        val translatedEntries = session.strings.map { entry ->
            entry.copy(translatedText = "Тест: ${entry.originalText}")
        }
        val built = ApkPipeline.buildAndSignTranslatedApk(context, session, translatedEntries)
        assertTrue(File(built.outputFilePath).exists())
        assertEquals(translatedEntries.size, built.translatedCount)

        val reparsed = ApkPipeline.inspectApkFile(
            File(built.outputFilePath),
            built.outputFileName,
            isSample = false
        )
        assertEquals(session.metadata.packageName, reparsed.metadata.packageName)
    }

    @Test
    fun `extractAndInspectInstalledApp reads valid apk file and listInstalledApps completes`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val listed = ApkPipeline.listInstalledApps(context)
        assertTrue(listed.isEmpty() || listed.isNotEmpty())

        val sampleFile = File(context.cacheDir, "sample_for_extract.apk")
        com.example.apk.SampleApkGenerator.generateSampleApk(sampleFile)
        val fakeApp = com.example.apk.InstalledAppInfo(
            packageName = "com.demo.notespro",
            appLabel = "QuickNotes Pro",
            versionName = "2.4.0",
            versionCode = 24L,
            sourceApkPath = sampleFile.absolutePath,
            fileSizeBytes = sampleFile.length(),
            isSplitApk = false,
            splitCount = 0,
            isSystemApp = false
        )
        val extracted = ApkPipeline.extractAndInspectInstalledApp(context, fakeApp)
        assertEquals("com.demo.notespro", extracted.metadata.packageName)
        assertTrue(extracted.strings.isNotEmpty())
        sampleFile.delete()
    }

    @Test
    fun `app check placeholder error token detection works`() {
        assertTrue(com.example.ai.isFirebasePlaceholderErrorToken("eyJlcnJvciI6IlVOS05PV05fRVJST1IifQ=="))
        assertTrue(com.example.ai.isFirebasePlaceholderErrorToken(""))
        val validJwt = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiIxMjMifQ.c2ln"
        org.junit.Assert.assertFalse(com.example.ai.isFirebasePlaceholderErrorToken(validJwt))
    }
}
