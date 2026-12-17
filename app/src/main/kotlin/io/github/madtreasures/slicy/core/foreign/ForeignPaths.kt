package io.github.madtreasures.slicy.core.foreign

import android.app.ActivityManager
import android.content.Context
import io.github.madtreasures.slicy.engine.EngineException
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.SlicerEngine
import io.github.madtreasures.slicy.engine.ToolpathData
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job

private const val MIB = 1024L * 1024

/**
 * Budget for EngineSession.loadGcode. Leave a third of available RAM and at least 64 MiB
 * above Android's low-memory threshold. The engine estimates 16 bytes of native working
 * memory per source byte. Separately allow two bytes per source byte for the returned
 * arrays (about 0.6 measured for a large slice) and reserve 16 MiB of heap for the UI.
 */
internal fun foreignLoadBudget(memory: ActivityManager.MemoryInfo, heapFree: Long): Long {
    if (memory.lowMemory) return 0
    val available = memory.availMem
    val native = if (available == 0L && memory.totalMem == 0L && memory.threshold == 0L) {
        // No system figures at all: only try small jobs, up to 8 MiB of G-code.
        128 * MIB
    } else {
        minOf(available - available / 3, available - memory.threshold - 64 * MIB)
    }
    val maxFile = minOf(MAX_FOREIGN_GCODE_BYTES, (heapFree - 16 * MIB) / 2)
    return minOf(native, maxFile * EngineSession.GCODE_LOAD_BYTES_PER_BYTE).coerceAtLeast(0)
}

/** Read the dashboard's own plain file. Never replace or release the project's tool paths. */
internal suspend fun loadForeignPaths(context: Context, file: File, progress: (Int) -> Unit): ToolpathData {
    val caller = currentCoroutineContext().job
    caller.ensureActive()
    val bytes = file.length()
    if (bytes <= 0 || !file.isFile) throw ForeignFailure(ForeignProblem.BROKEN)
    if (bytes > MAX_FOREIGN_GCODE_BYTES) throw ForeignFailure(ForeignProblem.TOO_LARGE, bytes)
    val loaded = try {
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
        val heapFree = Runtime.getRuntime().run { maxMemory() - totalMemory() + freeMemory() }
        val budget = foreignLoadBudget(memory, heapFree)
        SlicerEngine.run {
            caller.ensureActive()
            // A child with no work of its own receives cancellation immediately, even
            // while the caller is waiting for JNI. The engine's cancel flag is global.
            // Disarm the callback under the same lock before another engine call can run.
            val signal = Job(caller)
            val lock = Any()
            var reading = true
            fun stop() = synchronized(lock) { if (reading) SlicerEngine.cancel() }
            signal.invokeOnCompletion { if (it != null) stop() }
            try {
                caller.ensureActive()
                loadGcode(file, maxMemory = budget) { percent, _ ->
                    // The initial progress also covers cancellation just before native entry,
                    // when the engine resets the shared flag.
                    if (caller.isActive) progress(percent) else stop()
                }
            } finally {
                synchronized(lock) { reading = false }
                signal.complete()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: EngineException) {
        caller.ensureActive()
        when (e.code) {
            EngineException.CANCELED -> throw CancellationException("G-code loading cancelled")
            EngineException.MEMORY -> throw ForeignFailure(ForeignProblem.TOO_LARGE, bytes)
            else -> throw ForeignFailure(ForeignProblem.BROKEN)
        }
    } catch (_: OutOfMemoryError) {
        throw ForeignFailure(ForeignProblem.TOO_LARGE, bytes)
    } catch (_: RuntimeException) {
        caller.ensureActive()
        throw ForeignFailure(ForeignProblem.BROKEN)
    }
    caller.ensureActive()
    // Only Bambu Studio files have an end marker. Other slicers give complete == null.
    val paths = loaded.toolpaths
    if (loaded.summary.complete == false || loaded.summary.layers != paths.layerCount || !paths.displayable(caller)) {
        throw ForeignFailure(ForeignProblem.BROKEN)
    }
    return paths
}

/** Reject invalid geometry before it can affect the camera or reach the GL index buffer. */
private fun ToolpathData.displayable(caller: Job): Boolean {
    if (vertexCount < 2 || positions.size % 3 != 0 || roles.size != vertexCount || filaments.size != vertexCount) return false
    if (layerCount == 0 || layerIndexEnd.size != layerCount || layerIndexEnd.last() != indices.size || layerZ.last() <= 0f) return false
    var end = 0
    for (layer in layerZ.indices) {
        if (layerZ[layer] !in 0f..10_000f || layerIndexEnd[layer] <= end) return false
        end = layerIndexEnd[layer]
    }
    for (i in positions.indices) {
        if (i % 65_536 == 0) caller.ensureActive()
        if (positions[i] !in -10_000f..10_000f) return false
    }
    var hasLine = false
    for (i in indices.indices) {
        if (i % 65_536 == 0) caller.ensureActive()
        if (indices[i] == ToolpathData.RESTART_INDEX) continue
        if (indices[i] !in 0 until vertexCount) return false
        if (i > 0 && indices[i - 1] != ToolpathData.RESTART_INDEX) hasLine = true
    }
    return hasLine
}
