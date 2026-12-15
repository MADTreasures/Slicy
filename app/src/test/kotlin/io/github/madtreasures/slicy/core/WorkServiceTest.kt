package io.github.madtreasures.slicy.core

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The service that keeps a long task alive while the app is not on the screen. Android is strict
 * with such services: one that is started has to show its notification, also if the task is over
 * by then, or the system ends the whole app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36], application = Application::class)
class WorkServiceTest {
    private val context: Application get() = ApplicationProvider.getApplicationContext()

    private fun idle(milliseconds: Long = 0) {
        shadowOf(Looper.getMainLooper()).idleFor(milliseconds, TimeUnit.MILLISECONDS)
    }

    private fun shown(): Notification? {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return shadowOf(manager).allNotifications.firstOrNull()
    }

    @Test
    fun showsTheProgressOfATaskAndEndsWithIt() {
        val token = WorkService.begin(context, "Slicing")
        // the app asked for the service; Android would create it now
        val asked = shadowOf(context).nextStartedService
        assertNotNull("the service is asked for", asked)
        assertEquals(WorkService::class.java.name, asked.component?.className)
        val controller = Robolectric.buildService(WorkService::class.java, asked).create().startCommand(0, 1)
        val service = shadowOf(controller.get())

        val first = service.lastForegroundNotification
        assertNotNull("the service shows itself right away", first)
        assertEquals("Slicing", first.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertTrue("no percentage yet", first.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertTrue(first.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertFalse(service.isStoppedBySelf)

        WorkService.update(token, "Layer 12 of 100", 40)
        idle(1_500)
        val updated = shown()
        assertNotNull(updated)
        assertEquals("Layer 12 of 100", updated!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(40, updated.extras.getInt(Notification.EXTRA_PROGRESS))
        assertFalse(updated.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))

        WorkService.end(token)
        idle(1_500)
        assertTrue("the service ends with the task", service.isStoppedBySelf)
        assertTrue(service.isForegroundStopped)
        controller.destroy()
    }

    @Test
    fun twoTasksKeepTheServiceUntilBothAreOver() {
        val slicing = WorkService.begin(context, "Slicing")
        val controller = Robolectric.buildService(WorkService::class.java).create().startCommand(0, 1)
        val service = shadowOf(controller.get())
        val sending = WorkService.begin(context, "Sending")
        controller.startCommand(0, 2)
        assertEquals("Sending", service.lastForegroundNotification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())

        WorkService.end(sending)
        idle(1_500)
        assertFalse("one task is still running", service.isStoppedBySelf)
        assertEquals("Slicing", shown()!!.extras.getCharSequence(Notification.EXTRA_TITLE).toString())

        WorkService.end(slicing)
        idle(1_500)
        assertTrue(service.isStoppedBySelf)
        controller.destroy()
    }

    /** A short task can be over before Android has created the service. */
    @Test
    fun aTaskThatIsOverBeforeTheServiceStarts() {
        val token = WorkService.begin(context, "Slicing")
        assertNotNull(shadowOf(context).nextStartedService)
        WorkService.end(token)
        val controller = Robolectric.buildService(WorkService::class.java).create().startCommand(0, 1)
        val service = shadowOf(controller.get())
        // Android ends an app whose foreground service never shows itself, so it does that first ...
        assertEquals("even then the service shows itself once", 1, service.lastForegroundNotificationId)
        // ... and then leaves at once, taking the notification with it
        assertTrue(service.isForegroundStopped)
        assertTrue(service.isStoppedBySelf)
        assertNull(shown())
        controller.destroy()
        idle(1_500)
        // late calls for a task that is over do no harm and start nothing
        WorkService.update(token, "late", 99)
        WorkService.end(token)
        idle(1_500)
        assertNull(shadowOf(context).nextStartedService)
        assertNull(shown())
    }
}
