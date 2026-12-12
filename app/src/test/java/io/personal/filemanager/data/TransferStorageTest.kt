package io.personal.filemanager.data

import io.personal.filemanager.FileManagerApp
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class TransferStorageTest {
    @Test fun firstTransferUsesPrivateFolderWithoutSharedStorageAccess() {
        val app = RuntimeEnvironment.getApplication() as FileManagerApp
        val history = app.container.transfer.history
        val expected = File(app.filesDir.canonicalFile, "received")
        assertEquals(expected, history.directory.value)
        assertEquals(expected, history.requireDestination())
    }
}
