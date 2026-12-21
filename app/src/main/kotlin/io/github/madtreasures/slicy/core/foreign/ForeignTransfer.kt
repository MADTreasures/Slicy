package io.github.madtreasures.slicy.core.foreign

import android.annotation.SuppressLint
import io.github.madtreasures.slicy.printerlink.FtpException
import io.github.madtreasures.slicy.printerlink.FtpsClient
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrintJob
import io.github.madtreasures.slicy.printerlink.PrinterSession
import io.github.madtreasures.slicy.printerlink.PrinterTrustManager
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

internal const val FOREIGN_STORAGE_RESERVE = 16L * 1024 * 1024
internal const val FOREIGN_AUTO_BYTES = 200L * 1024 * 1024
internal const val FOREIGN_MAX_BYTES = 1024L * 1024 * 1024

/** Count only space already free. An automatic preview should never ask Android to evict other apps' caches. */
@SuppressLint("UsableSpace")
internal fun foreignFreeBytes(directory: File): Long = directory.usableSpace

private val innerPlate = Regex("""plate_\d+\.gcode""", RegexOption.IGNORE_CASE)

/** Only names from the current report. A printer can reuse the task id of a previous upload. */
internal fun foreignCandidates(job: ForeignJob): List<String> {
    fun name(raw: String): String {
        val leaf = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        if (leaf.length > 200 || leaf.any { it.isISOControl() } || leaf == "." || leaf == ".." || innerPlate.matches(leaf)) return ""
        return leaf
    }
    val title = name(job.name)
    val file = name(job.gcodeFile)
    val archives = PrintJob.printFileCandidates(title, file)
    // A named standalone G-code file takes priority over an older archive with the same stem.
    // An internal plate_N.gcode tells us nothing about the print file's name.
    val plain = when {
        job.plate != 1 || (job.gcodeFile.isNotEmpty() && file.isEmpty()) -> ""
        file.endsWith(".gcode", true) -> file
        file.isNotEmpty() || title.isEmpty() || title.endsWith(".3mf", true) -> ""
        title.endsWith(".gcode", true) -> title
        else -> "$title.gcode"
    }
    fun preferCache(paths: List<String>) = paths.sortedBy { if (it.startsWith("/cache/")) 0 else 1 }
    if (plain.isEmpty()) return preferCache(archives)
    val names = listOf(plain, plain.replace(' ', '_')).distinct()
    val paths = archives.map { it.substringBeforeLast('/') }.distinct().flatMap { dir -> names.map { "$dir/$it" } }
    return if (file.isNotEmpty() || title.endsWith(".gcode", true)) preferCache(paths) + preferCache(archives)
    else preferCache(archives) + preferCache(paths)
}

/** Check the server's size before RETR and actual bytes as they arrive, including without SIZE. */
internal fun foreignProgress(received: Long, total: Long?, free: Long, approved: Boolean): Int {
    val size = maxOf(total ?: 0L, received)
    if (size > FOREIGN_MAX_BYTES) throw ForeignFailure(ForeignProblem.TOO_LARGE)
    if (free < FOREIGN_STORAGE_RESERVE + size - received) throw ForeignFailure(ForeignProblem.STORAGE)
    if (!approved && size > FOREIGN_AUTO_BYTES) throw ForeignFailure(ForeignProblem.CONFIRM, total?.takeIf { it >= received } ?: 0L)
    return if (total != null && total > 0) (received * 100L / total).coerceAtMost(99L).toInt() else -1
}

/** Prefer the newest of the same kind if all times are known, otherwise keep the cache-first order. */
internal fun preferredForeign(
    found: List<Pair<String, Long>>,
    times: (String) -> Map<String, Long>,
): Pair<String, Long>? {
    val first = found.firstOrNull() ?: return null
    val plain = first.first.endsWith(".gcode", true)
    val matching = found.filter { it.first.endsWith(".gcode", true) == plain }
    if (matching.size == 1) return first
    val dates = HashMap<String, Map<String, Long>>()
    var latest = first
    var newest = Long.MIN_VALUE
    for (candidate in matching) {
        val path = candidate.first
        val directory = path.substringBeforeLast('/') + "/"
        val time = dates.getOrPut(directory) { times(directory) }[path.substringAfterLast('/')] ?: return first
        if (time > newest) {
            latest = candidate
            newest = time
        }
    }
    return latest
}

/**
 * Called on IO. Use N1's candidate list and FTPS client directly so the size is known before
 * transferring and a stale file associated with a reused task id can never override the names.
 * The address, TLS identity and credentials come solely from the active printer connection.
 */
internal suspend fun fetchForeign(
    session: PrinterSession,
    job: ForeignJob,
    directory: File,
    approved: Boolean,
    progress: (Int) -> Unit,
): File {
    val context = currentCoroutineContext()
    val endpoint = session.endpoint
    fun current() = session.linkState is LinkState.Online && endpoint.serial == job.serial && job.matches(session.status)
    fun checkCurrent() {
        context.ensureActive()
        if (!current()) throw ForeignFailure(ForeignProblem.TRANSFER)
    }
    checkCurrent()
    val candidates = foreignCandidates(job)
    if (candidates.isEmpty()) throw ForeignFailure(ForeignProblem.MISSING)
    if (!directory.isDirectory && !directory.mkdirs()) throw ForeignFailure(ForeignProblem.STORAGE)
    val part = File(directory, "job.part")
    var last = -1
    fun report(received: Long, total: Long?) {
        checkCurrent()
        val percent = foreignProgress(received, total, foreignFreeBytes(directory), approved)
        if (percent != last) {
            last = percent
            progress(percent)
        }
    }
    // the printer may say nothing while it serves a large file: the session must not end its connection for that
    val transfer = session.transferStarted()
    try {
        progress(-1)
        val address = LanGuard.resolve(endpoint.ip)
        val trust = PrinterTrustManager(endpoint.serial, endpoint.pinnedCertificate)
        val tls = SSLContext.getInstance("TLSv1.2").apply { init(null, arrayOf<TrustManager>(trust), SecureRandom()) }
        val path = FtpsClient(address, tls, endpoint.ftpPort, connectTimeoutMs = 5_000, replyTimeoutMs = 5_000).use { ftp ->
            checkCurrent()
            ftp.connect("bblp", endpoint.accessCode)
            val found = try {
                // Check cancellation between SIZE commands as well as between data blocks.
                candidates.mapNotNull { candidate ->
                    checkCurrent()
                    ftp.firstExisting(listOf(candidate))
                }
            } catch (e: FtpException) {
                if (e.code != 502) throw e
                null // no SIZE: try each name with RETR, checking the received byte count
            }
            val choices = if (found == null) candidates.map { it to null } else {
                val best = preferredForeign(found) { directory ->
                    checkCurrent()
                    try {
                        ftp.modificationTimes(directory)
                    } catch (_: IOException) {
                        emptyMap()
                    }
                }
                listOfNotNull(best)
            }
            for ((remote, size) in choices) {
                report(0, size)
                try {
                    part.outputStream().use { output ->
                        ftp.download(remote, output, { report(it, size) }, { !context.isActive || !current() }, size)
                    }
                    return@use remote
                } catch (e: FtpException) {
                    if (e.code != 550 && e.code != 553 && e.code != 450) throw e
                }
            }
            throw ForeignFailure(ForeignProblem.MISSING)
        }
        checkCurrent()
        if (part.length() == 0L) throw ForeignFailure(ForeignProblem.BROKEN)
        progress(100)
        checkCurrent()
        val result = File(directory, if (path.endsWith(".gcode", true)) "job.gcode" else "job.3mf")
        if (!part.renameTo(result)) throw ForeignFailure(ForeignProblem.STORAGE)
        return result
    } catch (e: ForeignFailure) {
        context.ensureActive()
        throw e
    } catch (_: IOException) {
        context.ensureActive()
        throw ForeignFailure(if (foreignFreeBytes(directory) < FOREIGN_STORAGE_RESERVE) ForeignProblem.STORAGE else ForeignProblem.TRANSFER)
    } catch (_: GeneralSecurityException) {
        throw ForeignFailure(ForeignProblem.TRANSFER)
    } finally {
        transfer.close()
        part.delete()
    }
}
