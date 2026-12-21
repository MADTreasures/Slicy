package io.github.madtreasures.slicy.core.step

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import io.github.madtreasures.slicy.engine.EngineException
import io.github.madtreasures.slicy.engine.StepOptions
import io.github.madtreasures.slicy.engine.StepReport
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** An unreadable model, lost worker or invalid conversion result. */
internal class StepFailure(message: String = "") : IOException(message)

/** One conversion. No Activity references or global callback slots survive an import. */
internal class StepClient(
    private val context: Context,
    private val timeoutMs: Long = 120_000,
    private val cancelGraceMs: Long = StepProtocol.CANCEL_GRACE_MS,
) {
    private val started = AtomicBoolean()
    private val cancelled = AtomicBoolean()
    private val connection = Connection()

    /** May be called even before the import coroutine has reached [convert]. */
    fun cancel() {
        if (cancelled.compareAndSet(false, true)) connection.events.trySend(Event.CancelRequested)
    }

    private fun checkCancelled() {
        if (cancelled.get()) throw EngineException(EngineException.CANCELED, "")
    }

    /** [output] is a new private cache file. Only a successful return passes it to the caller. */
    suspend fun convert(input: File, output: File, options: StepOptions, onProgress: (Int) -> Unit = {}): StepReport {
        check(started.compareAndSet(false, true))
        var created = false
        var complete = false
        try {
            val report = withContext(Dispatchers.IO) {
                checkCancelled()
                val report = ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY).use { source ->
                    if (!output.createNewFile()) throw StepFailure()
                    created = true
                    ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_WRITE_ONLY).use { target ->
                        val request = Message.obtain(null, StepProtocol.CONVERT)
                        request.replyTo = connection.replies
                        with(request.data) {
                            putParcelable(StepProtocol.INPUT, source)
                            putParcelable(StepProtocol.OUTPUT, target)
                            putDouble(StepProtocol.LINEAR, options.linearDeflection)
                            putDouble(StepProtocol.ANGLE, options.angleDeflection)
                            putBoolean(StepProtocol.SPLIT, options.splitCompound)
                        }
                        exchange(request, onProgress)
                    }
                }
                if (output.length() <= 0) throw StepFailure()
                report
            }
            checkCancelled()
            complete = true
            return report
        } finally {
            connection.events.cancel()
            if (created && !complete) withContext(NonCancellable + Dispatchers.IO) { output.delete() }
        }
    }

    private suspend fun exchange(request: Message, onProgress: (Int) -> Unit): StepReport {
        var linked: IBinder? = null
        var pending: Messenger? = null
        checkCancelled()
        try {
            val intent = Intent(context, StepService::class.java)
            if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) throw StepFailure()
            val binder = (nextEvent() as? Event.Connected)?.binder ?: throw StepFailure()
            binder.linkToDeath(connection, 0)
            linked = binder
            checkCancelled()
            val service = Messenger(binder)
            service.send(request)
            pending = service
            var last = -1
            while (true) {
                when (val event = nextEvent()) {
                    is Event.Progress -> {
                        // (the worker repeats its percentage every few seconds while one long phase runs: a sign of
                        // life that only restarts the wait)
                        if (event.percent !in last.coerceAtLeast(0)..100) throw StepFailure()
                        if (event.percent > last) {
                            last = event.percent
                            onProgress(last)
                        }
                    }
                    is Event.Connected -> throw StepFailure() // never reuse a request after reconnect
                    else -> {
                        pending = null
                        when (event) {
                            is Event.Done -> return event.report
                            Event.Cancelled -> throw EngineException(EngineException.CANCELED, "")
                            is Event.Failed -> throw StepFailure(event.detail)
                            else -> throw StepFailure()
                        }
                    }
                }
            }
        } catch (_: RemoteException) {
            throw StepFailure()
        } catch (_: SecurityException) {
            throw StepFailure()
        } finally {
            pending?.let { runCatching { stop(it) } }
            runCatching { linked?.unlinkToDeath(connection, 0) }
            // Android also requires releasing a connection when bindService returned false.
            runCatching { context.unbindService(connection) }
        }
    }

    /** Limit silent intervals, including the initial bind. A working converter reports at least every few seconds. */
    private suspend fun nextEvent(): Event {
        checkCancelled()
        val event = withTimeoutOrNull(timeoutMs) { connection.events.receive() }
        checkCancelled()
        return event ?: throw StepFailure()
    }

    /** Give a running reader a bounded time to close its descriptors, then release the process. */
    private suspend fun stop(service: Messenger) = withContext(NonCancellable) {
        val cancel = Message.obtain(null, StepProtocol.CANCEL)
        cancel.replyTo = connection.replies
        try {
            service.send(cancel)
        } catch (_: RemoteException) {
            return@withContext
        }
        withTimeoutOrNull(cancelGraceMs) {
            // A locally queued request may still be ahead of the actual acknowledgement.
            while (true) {
                when (connection.events.receive()) {
                    is Event.Progress, Event.CancelRequested -> continue
                    else -> break
                }
            }
        }
    }

    private sealed interface Event {
        class Connected(val binder: IBinder) : Event
        class Progress(val percent: Int) : Event
        class Failed(val detail: String = "") : Event
        class Done(val report: StepReport) : Event
        data object CancelRequested : Event
        data object Cancelled : Event
    }

    /** Binder and main-thread callbacks only post immutable values to the conversion coroutine. */
    private class Connection : ServiceConnection, IBinder.DeathRecipient {
        // Progress reports (at most 101 new percentages, and a repeated one every few seconds), connection and
        // terminal events: the conversion coroutine takes each as it comes.
        val events = Channel<Event>(128)
        val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
            val event = try {
                when (message.what) {
                    StepProtocol.PROGRESS -> Event.Progress(message.arg1)
                    // (counts from the worker: a negative one is no count)
                    StepProtocol.DONE -> Event.Done(StepReport(message.arg1.coerceAtLeast(0), message.arg2.coerceAtLeast(0)))
                    StepProtocol.CANCELED -> Event.Cancelled
                    StepProtocol.FAILED -> Event.Failed(message.data.getString(StepProtocol.DETAIL).orEmpty().take(StepProtocol.MAX_DETAIL))
                    else -> Event.Failed()
                }
            } catch (_: RuntimeException) {
                Event.Failed()
            }
            events.trySend(event)
            true
        })

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null) binderDied() else events.trySend(Event.Connected(service))
        }

        override fun onServiceDisconnected(name: ComponentName?) = binderDied()

        override fun onBindingDied(name: ComponentName?) = binderDied()

        override fun onNullBinding(name: ComponentName?) = binderDied()

        override fun binderDied() {
            events.trySend(Event.Failed())
        }
    }
}
