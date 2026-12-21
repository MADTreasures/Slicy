package io.github.madtreasures.slicy

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the installed app declares to the system. The build merges the manifest from the app's own
 * and those of its libraries, so a library can add what nobody wrote into the app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36], application = Application::class)
class ManifestTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    /**
     * The permissions of the installed app are these and no others: Android lists them in the details
     * of the app, so each of them is something the app says about itself. Their reasons stand in the
     * manifest; one that is added, by the app or by a library, has to be given its reason there and
     * its place here. The last one is the app's own, with which a library keeps other apps from
     * sending to its receivers.
     */
    @Test
    @Suppress("DEPRECATION")
    fun theAppAsksForThePermissionsThatItHasAReasonFor() {
        val asked = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertEquals(
            listOf(
                "android.permission.ACCESS_LOCAL_NETWORK",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.CHANGE_WIFI_MULTICAST_STATE",
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                "android.permission.INTERNET",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.WAKE_LOCK",
                "${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            ),
            asked.sorted(),
        )
    }

    /**
     * The libraries that start themselves with the app are the two that only work inside it: this
     * list is what the system hands to their starter. The emoji library that comes with Compose would
     * ask the font provider of the phone (Google Play services) for a font at every start, which may
     * download it and learns that the app was opened. A library that adds itself here has to be
     * looked at before it is let in.
     */
    @Test
    @Suppress("DEPRECATION")
    fun noLibraryAsksAnotherAppForAFontWhenTheAppStarts() {
        val provider = app.packageManager.getProviderInfo(ComponentName(app, "androidx.startup.InitializationProvider"), PackageManager.GET_META_DATA)
        val started = provider.metaData.keySet().filter { provider.metaData.getString(it) == "androidx.startup" }.toSet()
        assertEquals(
            setOf("androidx.lifecycle.ProcessLifecycleInitializer", "androidx.profileinstaller.ProfileInstallerInitializer"),
            started,
        )
    }
}
