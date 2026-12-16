package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.CameraKind
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** How [FrameDelivery] hands states and frames to a listener, without a network. */
class FrameDeliveryTest {
    private val format = VideoFormat(CameraCodec.H265, 352, 198, emptyList())

    private fun video(key: Boolean, leading: Boolean = false) = VideoFrame(format, ByteArray(100), key, 0, 0).also { it.leading = leading }

    /** Records everything; its first frame call waits until [release] opens. */
    private class Holding : CameraListener {
        val log = CopyOnWriteArrayList<Any>()
        val inFirstCall = CountDownLatch(1)
        val release = CountDownLatch(1)

        override fun onState(state: CameraState) {
            log.add(state)
        }

        override fun onFrame(frame: CameraFrame) {
            log.add(frame)
            inFirstCall.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
    }

    /** Waits until [log] holds [count] items (finish() would drop what still waits). */
    private fun awaitDelivered(log: List<Any>, count: Int) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (log.size < count && System.nanoTime() < deadline) Thread.sleep(5)
        assertEquals(count, log.size)
    }

    private fun delivery(listener: CameraListener, maxFrames: Int = 30) =
        FrameDelivery(listener, maxFrames, maxBytes = 1L shl 20, maxStates = 16, threadName = "test-delivery").apply { start() }

    @Test
    fun finishDropsWhatWaitsAndClosedComesNextAndLast() {
        val listener = Holding()
        val delivery = delivery(listener)
        val first = video(key = true)
        delivery.video(first)
        assertTrue(listener.inFirstCall.await(5, TimeUnit.SECONDS))
        repeat(5) { delivery.video(video(key = false)) }
        delivery.state(CameraState.Connecting(CameraKind.RTSPS))
        delivery.jpeg(JpegFrame(ByteArray(3), 0))
        delivery.finish()
        // given after the end: never delivered
        delivery.video(video(key = true))
        delivery.state(CameraState.NoCamera)
        listener.release.countDown()
        assertTrue(delivery.awaitEnd(5_000))
        assertEquals(listOf<Any>(first, CameraState.Closed), listener.log.toList())
        assertEquals(6L, delivery.dropped)
    }

    @Test
    fun aDeliveryThatNeverRanStillDeliversClosed() {
        val listener = Holding()
        val delivery = FrameDelivery(listener, 30, 1L shl 20, 16, "test-delivery")
        delivery.finish()
        assertTrue(delivery.awaitEnd(5_000))
        assertEquals(listOf<Any>(CameraState.Closed), listener.log.toList())
    }

    @Test
    fun afterAnOverflowVideoResumesAtAKeyFrameWithoutItsLeadingPictures() {
        val listener = Holding()
        val delivery = delivery(listener, maxFrames = 3)
        val first = video(key = true)
        delivery.video(first)
        assertTrue(listener.inFirstCall.await(5, TimeUnit.SECONDS))
        repeat(3) { delivery.video(video(key = false)) } // the queue is full now
        delivery.video(video(key = false)) // too many: what waits is dropped, video waits for a key frame
        delivery.video(video(key = false))
        val cra = video(key = true)
        delivery.video(cra)
        // its leading pictures may refer to pictures that were dropped
        delivery.video(video(key = false, leading = true))
        delivery.video(video(key = false, leading = true))
        val trailing = video(key = false)
        delivery.video(trailing)
        listener.release.countDown()
        awaitDelivered(listener.log, 3)
        delivery.finish()
        assertTrue(delivery.awaitEnd(5_000))
        assertEquals(listOf<Any>(first, cra, trailing, CameraState.Closed), listener.log.toList())
        assertEquals(3L + 2 + 2, delivery.dropped)
    }

    @Test
    fun leadingPicturesInTheMiddleOfTheVideoAreDelivered() {
        val listener = Holding().apply { release.countDown() }
        val delivery = delivery(listener)
        val frames = listOf(video(key = true), video(key = false), video(key = true), video(key = false, leading = true), video(key = false))
        frames.forEach { delivery.video(it) }
        awaitDelivered(listener.log, frames.size)
        delivery.finish()
        assertTrue(delivery.awaitEnd(5_000))
        assertEquals(frames + CameraState.Closed, listener.log.toList())
        assertEquals(0L, delivery.dropped)
    }

    @Test
    fun whatTheListenerThrowsDoesNotEndTheDelivery() {
        val failures = ArrayDeque(listOf<Throwable>(NotImplementedError(), AssertionError(), OutOfMemoryError(), StackOverflowError(), IllegalStateException()))
        val log = CopyOnWriteArrayList<Any>()
        val listener = object : CameraListener {
            override fun onState(state: CameraState) {
                log.add(state)
                synchronized(failures) { failures.removeFirstOrNull() }?.let { throw it }
            }

            override fun onFrame(frame: CameraFrame) {
                log.add(frame)
                synchronized(failures) { failures.removeFirstOrNull() }?.let { throw it }
            }
        }
        val delivery = delivery(listener)
        val items = List(4) { video(key = it == 0) }
        delivery.state(CameraState.Connecting(CameraKind.RTSPS))
        delivery.state(CameraState.Refused)
        items.forEach { delivery.video(it) }
        awaitDelivered(log, 2 + items.size)
        delivery.finish()
        assertTrue(delivery.awaitEnd(5_000))
        assertEquals(listOf<Any>(CameraState.Connecting(CameraKind.RTSPS), CameraState.Refused) + items + CameraState.Closed, log.toList())
    }

    @Test
    fun aBrokenVirtualMachineEndsTheDeliveryAndNobodyWaitsForIt() {
        val called = CountDownLatch(1)
        val listener = object : CameraListener {
            override fun onFrame(frame: CameraFrame) {
                called.countDown()
                throw InternalError("broken")
            }
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        try {
            val delivery = delivery(listener)
            delivery.video(video(key = true))
            assertTrue(called.await(5, TimeUnit.SECONDS))
            // the thread ended without Closed: nobody waits for it
            assertTrue(delivery.awaitEnd(5_000))
            delivery.finish()
            val started = System.nanoTime()
            assertTrue(delivery.awaitEnd(5_000))
            assertTrue((System.nanoTime() - started) / 1_000_000 < 100)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }
}
