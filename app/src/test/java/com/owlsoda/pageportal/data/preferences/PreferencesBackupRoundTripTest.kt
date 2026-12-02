package com.owlsoda.pageportal.data.preferences

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PreferencesBackupRoundTripTest {

    @Test
    fun `exports and re-imports v3 highlight style and smart download policies cleanly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = PreferencesRepository(context)

        val original = AppPreferencesBackup(
            themeMode = "AMOLED",
            playbackSpeed = 1.5f,
            readerTheme = "DARK",
            readerSmilHighlightStyle = "PILL",
            wifiOnlyDownloads = true,
            autoDownloadNextInSeries = true,
            autoEvictFinishedBooks = true
        )

        val json = Gson().toJson(original)
        val deserialized = Gson().fromJson(json, AppPreferencesBackup::class.java)

        repo.importPreferences(deserialized)
        val exported = repo.exportPreferences()

        assertEquals("AMOLED", exported.themeMode)
        assertEquals(1.5f, exported.playbackSpeed, 0.01f)
        assertEquals("PILL", exported.readerSmilHighlightStyle)
        assertTrue(exported.wifiOnlyDownloads)
        assertTrue(exported.autoDownloadNextInSeries)
        assertTrue(exported.autoEvictFinishedBooks)
        assertTrue(repo.wifiOnlyDownloads.first())
        assertTrue(repo.autoDownloadNextInSeries.first())
        assertTrue(repo.autoEvictFinishedBooks.first())
        assertEquals("PILL", repo.readerSmilHighlightStyle.first())
    }
}
