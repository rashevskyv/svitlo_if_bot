package ua.svitlo.widget

import android.app.DownloadManager.STATUS_FAILED
import android.app.DownloadManager.STATUS_RUNNING
import android.app.DownloadManager.STATUS_SUCCESSFUL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h760dp-xxhdpi")
class UpdateStateTest {
    @Test fun machine() {
        val d = UpdateState.fromDownload(STATUS_RUNNING, 370, 1000)
        assertEquals("Завантаження… 37%", d.label); assertEquals(0.37f, d.fill, 0.001f); assertTrue(d.busy)
        assertEquals("Завантаження…", UpdateState.fromDownload(STATUS_RUNNING, 500, -1).label)
        assertEquals(-1f, UpdateState.fromDownload(STATUS_RUNNING, 500, -1).fill, 0f)
        assertEquals(UpdateState.Installing, UpdateState.fromDownload(STATUS_SUCCESSFUL, 1000, 1000))
        assertEquals("Встановлення…", UpdateState.Installing.label)
        assertEquals(UpdateState.Error, UpdateState.fromDownload(STATUS_FAILED, 0, 0))
        assertEquals("Помилка завантаження. Спробувати ще", UpdateState.Error.label)
        assertFalse(UpdateState.Error.busy); assertFalse(UpdateState.Idle.busy)
    }
}
