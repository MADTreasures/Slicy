package io.github.madtreasures.slicy.core.step

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import io.github.madtreasures.slicy.engine.EngineException
import io.github.madtreasures.slicy.engine.StepConverter
import io.github.madtreasures.slicy.engine.StepOptions
import io.github.madtreasures.slicy.engine.StepReport
import java.util.concurrent.Executors

/** Private, isolated CAD reader. The service has no access to the app's files or engine session. */
class StepService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "slicy-step") }
    private var active: Conversion? = null
    private val commands = Messenger(Handler(Looper.getMainLooper()) { message ->
        when (message.what) {
            StepProtocol.CONVERT -> start(message)
            StepProtocol.CANCEL -> active?.takeIf { it.reply == message.replyTo }?.let { cancel(it) }
        }
        true
    })

    // Fail closed if the manifest ever loses the isolatedProcess attribute.
    override fun onBind(intent: Intent): IBinder? = if (Process.isIsolated()) commands.binder else null

    override fun onUnbind(intent: Intent): Boolean {
        active?.let { cancel(it) }
        return false
    }

    override fun onDestroy() {
        active?.let { cancel(it) }
        worker.shutdown()
        super.onDestroy()
    }

    private inner class Conversion(
        val reply: Messenger,
        val input: ParcelFileDescriptor,
        val output: ParcelFileDescriptor,
        val options: StepOptions,
    ) : IBinder.DeathRecipient {
        @Volatile var cancelled = false
        @Volatile var enteredNative = false

        override fun binderDied() {
            main.post { cancel(this) }
        }

        fun run() {
            var detail = ""
            var report = StepReport()
            val result = try {
                input.use { source ->
                    output.use { target ->
                        if (!cancelled) {
                            report = StepConverter.convert(source.fd, target.fd, options) { percent, _ ->
                                // The first callback is after the reader resets its cancellation flag.
                                enteredNative = true
                                if (cancelled || !reply.sendResult(StepProtocol.PROGRESS, percent)) {
                                    StepConverter.cancel()
                                }
                            }
                        }
                    }
                }
                StepProtocol.DONE
            } catch (failure: EngineException) {
                detail = failure.message.orEmpty().take(StepProtocol.MAX_DETAIL)
                if (failure.code == EngineException.CANCELED) StepProtocol.CANCELED else StepProtocol.FAILED
            } catch (_: Exception) {
                StepProtocol.FAILED
            }
            // Release both descriptors before telling the client it can consume the file.
            main.post {
                unlink()
                if (active === this) {
                    active = null
                    when {
                        cancelled -> reply.sendResult(StepProtocol.CANCELED, detail = detail)
                        result == StepProtocol.DONE -> reply.sendResult(result, report.openShells, report.leftOut)
                        else -> reply.sendResult(result, detail = detail)
                    }
                }
            }
        }

        fun unlink() {
            runCatching { reply.binder.unlinkToDeath(this, 0) }
        }
    }

    @Suppress("DEPRECATION") // The typed Bundle overload was added in API 33.
    private fun start(message: Message) {
        val reply = message.replyTo
        var input: ParcelFileDescriptor? = null
        var output: ParcelFileDescriptor? = null
        var started = false
        try {
            val data = message.data
            input = data.getParcelable(StepProtocol.INPUT)
            output = data.getParcelable(StepProtocol.OUTPUT)
            if (input == null || output == null || reply == null || active != null || worker.isShutdown) return
            val options = StepOptions(
                linearDeflection = data.getDouble(StepProtocol.LINEAR),
                angleDeflection = data.getDouble(StepProtocol.ANGLE),
                splitCompound = data.getBoolean(StepProtocol.SPLIT),
            )
            val job = Conversion(reply, input, output, options)
            reply.binder.linkToDeath(job, 0)
            try {
                worker.execute { job.run() }
                active = job
                started = true
            } finally {
                if (!started) job.unlink()
            }
        } catch (_: RemoteException) {
            // The client has already gone away.
        } catch (_: RuntimeException) {
            // An invalid request or a service already shutting down.
        } finally {
            if (!started) {
                runCatching { input?.close() }
                runCatching { output?.close() }
                reply?.sendResult(StepProtocol.FAILED)
            }
        }
    }

    private fun cancel(job: Conversion) {
        if (active !== job || job.cancelled) return
        job.cancelled = true
        // Never block the service command handler waiting for the worker or library loading.
        if (job.enteredNative) StepConverter.cancel()
        main.postDelayed({
            if (active === job && Process.isIsolated()) Process.killProcess(Process.myPid())
        }, StepProtocol.CANCEL_GRACE_MS)
    }
}

private fun Messenger.sendResult(code: Int, arg1: Int = 0, arg2: Int = 0, detail: String = ""): Boolean {
    val message = Message.obtain(null, code, arg1, arg2)
    if (detail.isNotEmpty()) message.data.putString(StepProtocol.DETAIL, detail)
    return try {
        send(message)
        true
    } catch (_: RemoteException) {
        false
    }
}
