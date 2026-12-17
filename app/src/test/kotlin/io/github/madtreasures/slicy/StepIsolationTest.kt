package io.github.madtreasures.slicy

import android.app.Application
import android.content.ComponentName
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.core.step.StepService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowProcess

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36], application = Application::class)
class StepIsolationTest {
    @Test
    @Suppress("DEPRECATION")
    fun onlyTheAppCanBindTheIsolatedConversionService() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val info = app.packageManager.getServiceInfo(ComponentName(app, StepService::class.java), 0)
        assertFalse(info.exported)
        assertTrue(info.flags and ServiceInfo.FLAG_ISOLATED_PROCESS != 0)
        assertEquals(app.packageName + ":step", info.processName)
    }

    @Test
    fun aWorkerProcessDoesNotStartTheAppRepositories() {
        val worker = SlicyApp()
        shadowOf(worker).callAttach(ApplicationProvider.getApplicationContext<Application>())
        ShadowProcess.setIsolatedUid()
        assertTrue(Process.isIsolated())
        worker.onCreate()
        worker.onConfigurationChanged(Configuration())
        assertThrows(UninitializedPropertyAccessException::class.java) { worker.prefs }
        assertThrows(UninitializedPropertyAccessException::class.java) { worker.engine }
        assertThrows(UninitializedPropertyAccessException::class.java) { worker.printers }
        assertThrows(UninitializedPropertyAccessException::class.java) { worker.history }
    }
}
