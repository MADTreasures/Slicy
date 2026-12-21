package io.github.madtreasures.slicy.core.history

import io.github.madtreasures.slicy.engine.EngineSession
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.ZipFile

/** A job as the history keeps it: its record, and which of its files are still there. */
data class JobEntry(
    val record: JobRecord,
    /** the picture of the plate from the print file; null if there was none */
    val thumbnail: File?,
    /** the print file, for sending it again; null once it has been dropped */
    val printFile: File?,
    /** the snapshot of the plate (see [JobSnapshot]); null if there is none or it has been dropped */
    val snapshot: File?,
    /** Snapshots of the other plates that are still on disk, by 1-based plate number. */
    val otherSnapshots: Map<Int, File> = emptyMap(),
) {
    /** The plate being printed may have been started on the printer itself. */
    fun snapshotForPlate(plate: Int): File? = if (plate == record.plate) snapshot else otherSnapshots[plate]
}

/**
 * The jobs that were sent, in the app's private storage, one folder per job:
 * ```
 * history/<id>/job.json         the record
 * history/<id>/thumbnail.png    the picture of the plate, from the print file
 * history/<id>/print.gcode.3mf  the print file, for sending it again
 * history/<id>/scene.bin        the snapshot of the started plate (JobSnapshot)
 * history/<id>/scene_<n>.bin    each other printable plate of the same file (n from 1)
 * ```
 * A new job is put together in `history/.new-<id>/` and renamed to `<id>` once it is whole; its
 * files are on the storage before its record is written, and the record before the folder is
 * renamed. The record is written aside and renamed over the old one when it changes; a job that is
 * removed is renamed to `history/.gone-<id>/` first. So a crash leaves either the old state or the
 * new one, and what a crash left half done is removed at the next [load]. A folder whose record
 * cannot be read (damaged, or written by a later version of the app) is skipped and left as it is;
 * only [clear] removes it.
 *
 * What is kept ([Limits]): the newest 200 records with their pictures; print files for the newest
 * jobs, at most 5 and at most 500 MB together; snapshots of the newest jobs, at most 300 MB
 * together. Within a job the started plate comes first, then the others in plate order. A file
 * that does not fit is dropped together with those of all older jobs; the record stays.
 *
 * Not thread-safe: one thread works with it ([JobHistory]'s).
 *
 * @param link gives a file a second name (a hard link); throws where the storage does not allow it
 * @param copy copies a file's content where a link cannot be made
 */
class JobStore(
    val root: File,
    val limits: Limits = Limits(),
    private val link: (source: File, target: File) -> Unit = { source, target -> Files.createLink(target.toPath(), source.toPath()) },
    private val copy: (InputStream, OutputStream) -> Unit = { input, output -> input.copyTo(output, 256 * 1024) },
) {
    data class Limits(
        val records: Int = 200,
        val printFiles: Int = 5,
        val printFileBytes: Long = 500L * 1024 * 1024,
        val snapshotBytes: Long = 300L * 1024 * 1024,
    )

    /** A job that is being put together. */
    class Staged internal constructor(val id: String, internal val dir: File) {
        val printFile: File get() = File(dir, PRINT_FILE)
        internal val otherPlates = mutableSetOf<Int>()
    }

    private var entries: List<JobEntry> = emptyList()

    /** Folders of jobs whose records cannot be read: left alone, but for [clear]. */
    private var unreadable: List<File> = emptyList()

    /** How many folders [load] found whose records cannot be read: they stay until [clear]. */
    val unreadableCount: Int get() = unreadable.size

    /** The folders of jobs that are being put together right now: [load] leaves them alone. */
    private val staging = HashSet<String>()

    /** All jobs, newest first, as the last call left them. */
    val jobs: List<JobEntry> get() = entries

    /**
     * Reads all records, newest first. Removes what a crash left half done and what is beyond the
     * limits; skips the folders whose records cannot be read, and leaves them as they are.
     */
    fun load(): List<JobEntry> {
        root.mkdirs()
        val found = ArrayList<JobEntry>()
        val skipped = ArrayList<File>()
        for (child in root.listFiles().orEmpty()) {
            val name = child.name
            when {
                name.startsWith(NEW) -> if (!isStaging(name.removePrefix(NEW))) deleteTree(child)
                name.startsWith(GONE) -> deleteTree(child)
                Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS) -> {
                    // what an update left half written
                    child.listFiles().orEmpty().filter { it.name.endsWith(PART) }.forEach { it.delete() }
                    when {
                        // every job has its record from the start: without one, it is what a removal left
                        !Files.isRegularFile(File(child, RECORD).toPath(), LinkOption.NOFOLLOW_LINKS) -> deleteTree(child)
                        else -> read(child)?.let { found.add(it) } ?: skipped.add(child)
                    }
                }
            }
        }
        unreadable = skipped
        entries = trim(found.sortedWith(NEWEST_FIRST))
        return entries
    }

    private fun isStaging(id: String): Boolean = synchronized(staging) { id in staging }

    /** The entry of the job in [dir]; null if its record cannot be read. */
    private fun read(dir: File): JobEntry? {
        val file = File(dir, RECORD)
        if (!file.isFile || file.length() > MAX_RECORD_BYTES) return null
        val record = runCatching { JobRecord.parse(file.readText()) }.getOrNull() ?: return null
        if (record.id != dir.name) return null
        return entryOf(record, dir)
    }

    private fun entryOf(record: JobRecord, dir: File): JobEntry = JobEntry(
        record = record,
        thumbnail = File(dir, THUMBNAIL).takeIf { it.isFile },
        printFile = File(dir, PRINT_FILE).takeIf { it.isFile },
        // a snapshot that is not whole, or not the one that was written, is no snapshot
        snapshot = File(dir, SNAPSHOT).takeIf { JobSnapshot.looksWhole(it, record.snapshotBytes) },
        otherSnapshots = buildMap {
            for ((plate, size) in record.otherSnapshotBytes.toSortedMap()) {
                val file = otherSnapshot(dir, plate)
                if (JobSnapshot.looksWhole(file, size)) put(plate, file)
            }
        },
    )

    /**
     * Starts a new job and secures its print file right away: the app writes the next print file
     * to the same place, and removes the old one when the plate changes. A job that repeats
     * [earlier] secures its picture and snapshots as well, which may be removed in the meantime.
     */
    fun begin(id: String, printFile: File?, earlier: JobEntry? = null): Staged {
        synchronized(staging) { staging.add(id) }
        val dir = File(root, NEW + id)
        try {
            deleteTree(dir)
            if (!dir.mkdirs()) throw IOException("cannot make $dir")
            val staged = Staged(id, dir)
            if (printFile != null && printFile.isFile && printFile.length() <= limits.printFileBytes) {
                runCatching { linkOrCopy(printFile, staged.printFile) }
            }
            earlier?.thumbnail?.let { runCatching { linkOrCopy(it, File(dir, THUMBNAIL)) } }
            earlier?.snapshot?.let { runCatching { linkOrCopy(it, File(dir, SNAPSHOT)) } }
            for ((plate, file) in earlier?.otherSnapshots.orEmpty()) {
                runCatching { linkOrCopy(file, otherSnapshot(dir, plate)) }.onSuccess { staged.otherPlates.add(plate) }
            }
            return staged
        } catch (e: Exception) {
            abandon(Staged(id, dir))
            throw e
        }
    }

    /**
     * Completes a job that was started with [begin]: its picture, its snapshot and its record.
     * Then it is in the history.
     *
     * @param snapshot writes the snapshot into the file it is given, and makes sure that it is on the
     *   storage before it returns; null if there is none (a job sent again keeps that of the job it repeats)
     */
    fun complete(staged: Staged, record: JobRecord, snapshot: ((File) -> Unit)? = null): List<JobEntry> =
        complete(staged, record, snapshot, emptyMap())

    internal fun complete(
        staged: Staged,
        record: JobRecord,
        snapshot: ((File) -> Unit)?,
        otherSnapshots: Map<Int, SnapshotSource>,
    ): List<JobEntry> {
        try {
            require(record.id == staged.id) { "the record belongs to another job" }
            val dir = staged.dir
            // the picture of the print file; else the one of the job that this one repeats
            if (staged.printFile.isFile) runCatching { extractThumbnail(staged.printFile, record.plate, File(dir, THUMBNAIL)) }
            val scene = File(dir, SNAPSHOT)
            if (snapshot != null) {
                // a new file: the one there may be a second name of the earlier job's snapshot
                scene.delete()
                runCatching { snapshot(scene) }.onFailure { scene.delete() }
            }
            // the record says how large its snapshot is: a file of another size is not that snapshot
            val size = if (JobSnapshot.looksWhole(scene)) scene.length() else 0L
            if (size == 0L) scene.delete()
            val completed = record.copy(
                snapshotBytes = size,
                otherSnapshotBytes = saveOtherPlates(staged, record.plate, otherSnapshots, limits.snapshotBytes - size),
            )
            val whole = writeRecord(dir, completed)
            val target = File(root, whole.id)
            if (target.exists()) throw IOException("$target exists")
            if (!dir.renameTo(target)) throw IOException("cannot rename $dir")
            entries = trim((entries + entryOf(whole, target)).sortedWith(NEWEST_FIRST))
            return entries
        } catch (e: Exception) {
            deleteTree(staged.dir)
            throw e
        } finally {
            synchronized(staging) { staging.remove(staged.id) }
        }
    }

    /** Bound the staging folder too: avoid writing up to 36 complete copies of a large shared mesh. */
    private fun saveOtherPlates(staged: Staged, sent: Int, sources: Map<Int, SnapshotSource>, space: Long): Map<Int, Long> {
        var remaining = space
        val sizes = mutableMapOf<Int, Long>()
        for (plate in (staged.otherPlates + sources.keys).sorted()) {
            val file = otherSnapshot(staged.dir, plate)
            val source = sources[plate]
            if (plate == sent || plate !in 1..EngineSession.MAX_PLATES || remaining <= 0) {
                file.delete()
                continue
            }
            if (source != null) {
                file.delete() // never overwrite a hard link to a previous job
                if (source.header.plate != plate || (source.byteSize ?: 0L) > remaining) continue
                runCatching { JobSnapshot.write(file, source) }.onFailure { file.delete() }
            }
            val size = file.length()
            if (size <= remaining && JobSnapshot.looksWhole(file)) {
                sizes[plate] = size
                remaining -= size
            } else {
                file.delete()
            }
        }
        return sizes
    }

    /** Gives up a job that was started with [begin]. */
    fun abandon(staged: Staged) {
        deleteTree(staged.dir)
        synchronized(staging) { staging.remove(staged.id) }
    }

    /** Writes the changed record of a job that is in the history. */
    fun update(record: JobRecord): List<JobEntry> {
        val entry = entries.firstOrNull { it.record.id == record.id } ?: return entries
        val saved = writeRecord(File(root, record.id), record)
        entries = entries.map { if (it === entry) it.copy(record = saved) else it }
        return entries
    }

    /** Removes a job with all its files. */
    fun delete(id: String): List<JobEntry> {
        if (entries.none { it.record.id == id }) return entries
        remove(File(root, id))
        entries = entries.filter { it.record.id != id }
        return entries
    }

    /** Removes all jobs, also those whose records cannot be read. */
    fun clear(): List<JobEntry> {
        for (entry in entries) remove(File(root, entry.record.id))
        for (dir in unreadable) remove(dir)
        unreadable = emptyList()
        entries = emptyList()
        return entries
    }

    /** First out of the way under another name, then away: a crash in between leaves nothing that is read again. */
    private fun remove(dir: File) {
        if (!dir.exists()) return
        val gone = File(root, GONE + dir.name)
        deleteTree(gone)
        deleteTree(if (dir.renameTo(gone)) gone else dir)
    }

    /** Drops what is beyond the limits; [sorted] is newest first. */
    private fun trim(sorted: List<JobEntry>): List<JobEntry> {
        for (old in sorted.drop(limits.records)) remove(File(root, old.record.id))
        var printFiles = 0
        var printBytes = 0L
        var printFull = false
        var snapshotBytes = 0L
        var snapshotsFull = false
        fun keepSnapshot(file: File): Boolean {
            val size = file.length()
            if (!snapshotsFull && snapshotBytes + size <= limits.snapshotBytes) {
                snapshotBytes += size
                return true
            }
            snapshotsFull = true
            file.delete()
            return false
        }
        return sorted.take(limits.records).map { entry ->
            var kept = entry
            entry.printFile?.let { file ->
                val size = file.length()
                if (!printFull && printFiles < limits.printFiles && printBytes + size <= limits.printFileBytes) {
                    printFiles++
                    printBytes += size
                } else {
                    printFull = true
                    file.delete()
                    kept = kept.copy(printFile = null)
                }
            }
            if (entry.snapshot != null && !keepSnapshot(entry.snapshot)) kept = kept.copy(snapshot = null)
            if (entry.otherSnapshots.isNotEmpty()) {
                val others = entry.otherSnapshots.filterValues(::keepSnapshot)
                if (others.size != entry.otherSnapshots.size) kept = kept.copy(otherSnapshots = others)
            }
            kept
        }
    }

    /**
     * Gives [target] the content of [source]: a second name for it (a hard link, which takes no
     * room) where the storage allows that, else a copy that is on the storage before this returns.
     * Android does not let apps make hard links, so on a phone this copies. A copy that fails
     * leaves no [target].
     */
    fun linkOrCopy(source: File, target: File) {
        target.delete()
        val linked = runCatching { link(source, target) }.isSuccess
        if (!linked) writeAtomically(target) { out -> source.inputStream().use { copy(it, out) } }
    }

    private fun writeRecord(dir: File, record: JobRecord): JobRecord {
        val bytes = record.toJson().toByteArray(Charsets.UTF_8)
        // Extremely long filament change sequences can exceed the record limit. Keep the
        // job readable and block rack reprints instead of passing on a truncated sequence.
        if (bytes.size > MAX_RECORD_BYTES && record.estimate.nozzleGrouping != null) {
            return writeRecord(dir, record.copy(estimate = record.estimate.copy(nozzleGrouping = null)))
        }
        writeAtomically(File(dir, RECORD)) { it.write(bytes) }
        return record
    }

    companion object {
        const val RECORD = "job.json"
        const val THUMBNAIL = "thumbnail.png"
        const val PRINT_FILE = "print.gcode.3mf"
        const val SNAPSHOT = JobSnapshot.FILE_NAME

        private fun otherSnapshot(dir: File, plate: Int) = File(dir, "scene_$plate.bin")

        private const val NEW = ".new-"
        private const val GONE = ".gone-"
        private const val PART = ".part"

        /** A record is a few kB; a larger file is no record. */
        const val MAX_RECORD_BYTES = 256L * 1024

        /** A picture of the plate is some 100 kB; a larger one is not kept. */
        const val MAX_THUMBNAIL_BYTES = 1024L * 1024

        private val NEWEST_FIRST = compareByDescending<JobEntry> { it.record.sentAt }.thenByDescending { it.record.id }

        /** Writes [file] under another name, makes sure it is on the storage, and renames it. */
        fun writeAtomically(file: File, write: (FileOutputStream) -> Unit) {
            val part = File(file.parentFile, file.name + PART)
            try {
                FileOutputStream(part).use { out ->
                    write(out)
                    out.flush()
                    out.fd.sync()
                }
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                part.delete()
                throw e
            }
        }

        /**
         * Removes [file], and all that is in it if it is a folder. A link is removed itself, never what
         * it points to: nothing outside the history can go with it.
         */
        fun deleteTree(file: File) {
            val path = file.toPath()
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { Files.deleteIfExists(path) }
                return
            }
            // without FOLLOW_LINKS the walk does not enter links: they come to visitFile as what they are
            runCatching {
                Files.walkFileTree(
                    path,
                    object : SimpleFileVisitor<Path>() {
                        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                            runCatching { Files.deleteIfExists(file) }
                            return FileVisitResult.CONTINUE
                        }

                        override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                            runCatching { Files.deleteIfExists(file) }
                            return FileVisitResult.CONTINUE
                        }

                        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                            runCatching { Files.deleteIfExists(dir) }
                            return FileVisitResult.CONTINUE
                        }
                    },
                )
            }
        }

        /** Takes the picture of [plate] out of a print file (".gcode.3mf"). */
        fun extractThumbnail(printFile: File, plate: Int, target: File): Boolean {
            ZipFile(printFile).use { zip ->
                val entry = zip.getEntry("Metadata/plate_$plate.png") ?: return false
                if (entry.isDirectory || entry.size > MAX_THUMBNAIL_BYTES) return false
                writeAtomically(target) { out -> zip.getInputStream(entry).use { copyAtMost(it, out, MAX_THUMBNAIL_BYTES) } }
                return true
            }
        }

        private fun copyAtMost(input: InputStream, out: FileOutputStream, limit: Long) {
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > limit) throw IOException("larger than $limit bytes")
                out.write(buffer, 0, n)
            }
        }
    }
}
