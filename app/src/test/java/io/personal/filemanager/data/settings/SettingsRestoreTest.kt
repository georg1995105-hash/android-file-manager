package io.personal.filemanager.data.settings

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.personal.filemanager.data.backup.BackupSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class SettingsRestoreTest {
    @Test
    fun rollbackRestoresMissingKeysWithoutOverwritingUnrelatedPreferences() = runBlocking {
        val settings = SettingsRepository(ApplicationProvider.getApplicationContext<Context>())
        val before = settings.captureForRestore()
        assertNull(before.exported.showHidden)

        settings.importSettings(BackupSettings(showHidden = true, browserDescending = true))
        settings.setLinkIcons(false)
        before.rollback()

        assertEquals(before.exported, settings.exportSettings())
        assertFalse(settings.linkIcons.first())
    }
}
