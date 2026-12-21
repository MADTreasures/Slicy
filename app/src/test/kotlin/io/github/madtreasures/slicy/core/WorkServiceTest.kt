package io.github.madtreasures.slicy.core

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowService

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

    /**
     * Stands for Android at the moment at which the service shows itself: the service has looked
     * at its tasks by then and is not yet known to them.
     */
    @Implements(Service::class)
    class Showing : ShadowService() {
        @Implementation
        protected override fun startForeground(id: Int, notification: Notification) {
            meanwhile?.invoke()
            super.startForeground(id, notification)
        }

        companion object {
            var meanwhile: (() -> Unit)? = null
        }
    }

    /** Ends a task as the upload does: on another thread, and to the end before this one goes on. */
    private fun endElsewhere(token: Int) {
        val thread = Thread { WorkService.end(token) }
        thread.start()
        thread.join(10_000)
        assertFalse(thread.isAlive)
    }

    /** An upload that fails at once ends on its own thread, which can be while the service is starting. */
    @Test
    @Config(shadows = [Showing::class])
    fun aTaskThatEndsWhileTheServiceStartsLeavesNoServiceBehind() {
        val begun = ArrayList<Int>()
        fun begin(title: String) = WorkService.begin(context, title).also { begun.add(it) }
        try {
            val token = begin("Sending")
            Showing.meanwhile = { endElsewhere(token) }
            val controller = Robolectric.buildService(WorkService::class.java).create().startCommand(0, 1)
            val service = shadowOf(controller.get())
            idle(1_500)
            assertEquals("the service has shown itself once", 1, service.lastForegroundNotificationId)
            assertTrue("the service ends: nothing is left that could end it later", service.isStoppedBySelf)
            assertTrue(service.isForegroundStopped)
            assertNull("no notification stays", shown())
            assertNull("the phone is not kept awake", ShadowPowerManager.getLatestWakeLock()?.takeIf { it.isHeld })
            controller.destroy()

            // one of two tasks ends at that moment: the service stays for the other one and shows it
            val slicing = begin("Slicing")
            val sending = begin("Sending")
            Showing.meanwhile = { endElsewhere(sending) }
            val second = Robolectric.buildService(WorkService::class.java).create().startCommand(0, 1)
            Showing.meanwhile = null
            idle(1_500)
            assertFalse("one task is still running", shadowOf(second.get()).isStoppedBySelf)
            assertEquals("Slicing", shown()!!.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
            WorkService.end(slicing)
            idle(1_500)
            assertTrue(shadowOf(second.get()).isStoppedBySelf)
            second.destroy()
            assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
        } finally {
            Showing.meanwhile = null
            // the tasks are those of the whole process: none stays for the next test
            begun.forEach { WorkService.end(it) }
        }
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
