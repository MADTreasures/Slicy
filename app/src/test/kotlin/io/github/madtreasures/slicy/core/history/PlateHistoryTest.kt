package io.github.madtreasures.slicy.core.history

import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.ObjectMesh
import io.github.madtreasures.slicy.core.SliceOutcome
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.MeshData
import io.github.madtreasures.slicy.engine.NozzleGrouping
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.SliceNozzle
import io.github.madtreasures.slicy.engine.SliceResult
import io.github.madtreasures.slicy.ui.SendJob
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlateHistoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val root: File get() = File(folder.root, "history")
    private val printer = JobPrinter("p1", "Werkstatt", "O1C", "TEST001")
    private val left = SliceNozzle("0.4", 0, 0, 1)
    private val right = SliceNozzle("0.6", 1, 1, 4)
    private val grouping = NozzleGrouping(listOf(left, right), mapOf(0 to listOf(left), 1 to listOf(right, left)), listOf(0, 1, 0), true)

    /** Plate 1 in the editor, 2 chosen for sending, 3 unprintable, 4 sliced, 5 unsliced. */
    private fun project(): EngineState {
        val file = folder.newFile("Block.gcode.3mf")
        ZipOutputStream(file.outputStream()).use { zip ->
            for (plate in listOf(1, 2, 4)) {
                zip.putNextEntry(ZipEntry("Metadata/plate_$plate.png"))
                zip.write("picture $plate".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("Metadata/plate_$plate.gcode"))
                zip.write("G-code $plate".toByteArray())
                zip.closeEntry()
            }
        }
        val scene = Scene.parse(
            """
            {"current_plate":0,"plates":[{"index":0},{"index":1},{"index":2},{"index":3},{"index":4}],
             "objects":[
                {"index":0,"instances":[{"plate":0}]},
                {"index":1,"filament":2,"instances":[{"plate":0},{"plate":1},{"plate":1},{"plate":3}]},
                {"index":2,"instances":[{"plate":2},{"plate":4}]},
                {"index":3,"instances":[{"plate":1,"matrix":[1,0,0,0,0,1,0,0,0,0,1,0,12,13,14,1]}]}
             ]}
            """.trimIndent(),
        )
        val meshes = scene.objects.map { obj ->
            val triangle = floatArrayOf(obj.index.toFloat(), 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f)
            ObjectMesh(obj.index.toLong(), MeshData(triangle, intArrayOf(0, 1, 2), intArrayOf(0, 3, obj.filament)))
        }
        val slices = (0..3).associateWith { index ->
            val plate = index + 1
            val result = SliceResult.parse("""{"printable":true,"filaments":[{"index":1,"type":"PLA","used_g":3.5}]}""").copy(
                size = file.length(),
                printable = plate != 3,
                timeSeconds = plate * 100L,
                weightGrams = plate * 1.5,
                layers = plate,
                height = plate * 0.25,
                nozzleGrouping = grouping.takeIf { plate == 2 },
            )
            SliceOutcome(result, null, file, "Block", 1, index, FloatArray(plate) { (it + 1) * 0.25f })
        }
        return EngineState(
            catalog = Catalog.parse("""{"project_filaments":[{"color":"#112233"},{"color":"#445566"}]}"""),
            scene = scene, meshes = meshes, slice = slices.getValue(0), slices = slices,
        )
    }

    private fun JobHistory.send(state: EngineState, index: Int): JobEntry {
        val plate = state.slices.getValue(index)
        recordSent(JobDetails.of(state, plate), printer, plate.file, plate.file.name, "job-$index")
        runBlocking { idle() }
        return this.state.value.jobs.first()
    }

    @Test
    fun selectedPlateAndEachOtherPrintablePlateKeepOnlyTheirOwnCopiesMeshesAndHeights() {
        val state = project()
        val details = JobDetails.of(state, state.slices.getValue(1))
        assertEquals(0, state.scene.currentPlate)
        assertEquals(2, details.plate)
        assertEquals(200L, details.estimate.timeSeconds)
        assertEquals(3.0, details.estimate.weightGrams, 0.0)
        assertEquals(2, details.estimate.layers)
        assertEquals(2, details.estimate.filamentCount)
        assertEquals("PLA", details.estimate.filaments.single().type)
        assertEquals(grouping, details.estimate.nozzleGrouping)
        assertEquals(setOf(1, 4), details.otherSnapshots.keys)

        val sent = JobHistory(root).send(state, 1)
        val read = JobStore(root).load().single()
        assertEquals(sent.record, read.record)
        assertEquals(details.estimate, read.record.estimate)
        assertEquals(2, read.record.plate)
        assertEquals("picture 2", read.thumbnail!!.readText())
        assertEquals(details.snapshot!!.byteSize!!, read.snapshot!!.length())
        assertEquals(mapOf(1 to details.otherSnapshots[1]!!.byteSize, 4 to details.otherSnapshots[4]!!.byteSize), read.record.otherSnapshotBytes)
        assertEquals(setOf(1, 4), read.otherSnapshots.keys)
        assertNull(read.snapshotForPlate(0))
        assertNull(read.snapshotForPlate(3))
        assertNull(read.snapshotForPlate(5))
        val selected = JobSnapshot.read(read.snapshotForPlate(2)!!)!!
        assertEquals(listOf(1f, 3f), selected.meshes.map { it.positions.first() })
        assertEquals(listOf(0, 0, 1), selected.copies.map { it.mesh })
        assertEquals(0xFF445566.toInt(), selected.copies.first().color)
        assertArrayEquals(state.scene.objects[3].instances.single().matrix, selected.copies.last().matrix, 0f)
        val first = JobSnapshot.read(read.snapshotForPlate(1)!!)!!
        val fourth = JobSnapshot.read(read.snapshotForPlate(4)!!)!!
        assertEquals(listOf(0f, 1f), first.meshes.map { it.positions.first() })
        assertEquals(listOf(1f), fourth.meshes.map { it.positions.first() })
        for ((plate, snapshot) in mapOf(1 to first, 2 to selected, 4 to fourth)) {
            assertEquals(plate, snapshot.header.plate)
            assertEquals(plate * 0.25f, snapshot.header.totalHeight, 0f)
            assertArrayEquals(state.slices.getValue(plate - 1).layerHeights!!, snapshot.header.layerHeights, 0f)
        }
    }

    @Test
    fun reprintAfterRestartUsesTheSamePlateAndKeepsAllSnapshotsEvenIfOriginalIsDeletedDuringUpload() {
        JobHistory(root).send(project(), 1)
        val history = JobHistory(root)
        runBlocking { history.idle() }
        val first = history.state.value.jobs.single()
        val again = SendJob.again(first)!!
        assertEquals(2, again.plate)
        assertEquals(200L, again.timeSeconds)
        assertEquals(grouping, again.details.estimate.nozzleGrouping)
        val pending = history.prepare(again.file, again.details.earlier)
        history.delete(first.record.id)
        history.recordSent(pending, again.details, printer, again.fileName, "again")
        runBlocking { history.idle() }
        val reprint = JobStore(root).load().single()
        assertEquals("again", reprint.record.jobId)
        assertEquals(2, reprint.record.plate)
        assertEquals("picture 2", reprint.thumbnail!!.readText())
        assertEquals(first.record.estimate, reprint.record.estimate)
        assertEquals(first.record.otherSnapshotBytes, reprint.record.otherSnapshotBytes)
        for (plate in listOf(1, 2, 4)) assertEquals(plate, JobSnapshot.read(reprint.snapshotForPlate(plate)!!)!!.header.plate)
        history.clear()
        runBlocking { history.idle() }
        assertTrue(root.listFiles()!!.isEmpty())
    }

    @Test
    fun sharedCapFavorsNewestJobAndItsStartedPlateBeforeTheOtherPlates() {
        val state = project()
        val source = JobDetails.of(state, state.slices.getValue(1))
        val cap = source.snapshot!!.byteSize!! + source.otherSnapshots.getValue(1).byteSize!!
        val limits = JobStore.Limits(snapshotBytes = cap)
        val history = JobHistory(root, limits)
        val old = history.send(state, 0)
        assertNotNull(old.snapshot)
        assertEquals("picture 1", old.thumbnail!!.readText())
        history.send(state, 1)
        val jobs = JobStore(root, limits).load()
        assertEquals(2, jobs.size)
        val latest = jobs.first()
        assertEquals(2, latest.record.plate)
        assertEquals(setOf(1), latest.otherSnapshots.keys)
        val selectedBytes = latest.snapshot!!.length()
        assertEquals(cap, selectedBytes + latest.snapshotForPlate(1)!!.length())
        assertFalse(old.snapshot!!.exists())
        assertNull(jobs.last().snapshot)
        assertTrue(jobs.last().otherSnapshots.isEmpty())
        assertNotNull(jobs.last().thumbnail)
        // Loading with a tighter limit applies the same order to existing files.
        val tight = JobStore(root, JobStore.Limits(snapshotBytes = selectedBytes)).load().first()
        assertNotNull(tight.snapshot)
        assertTrue(tight.otherSnapshots.isEmpty())
        assertFalse(latest.snapshotForPlate(1)!!.exists())
    }

    @Test
    fun corruptSecondarySnapshotDoesNotAffectTheSelectedPlateAndOldRecordsStillLoad() {
        val entry = JobHistory(root).send(project(), 1)
        entry.snapshotForPlate(4)!!.writeText("incomplete")
        val read = JobStore(root).load().single()
        assertNotNull(read.snapshot)
        assertNotNull(read.snapshotForPlate(1))
        assertNull(read.snapshotForPlate(4))
        val old = JobRecord.parse("""{"format":1,"id":"old","sent_at":10,"printer":{},"plate":1,"outcome":"FINISHED"}""")!!
        assertTrue(old.otherSnapshotBytes.isEmpty())
        assertNull(old.estimate.nozzleGrouping)
    }

    @Test
    fun unreadableOrOversizedGroupingKeepsTheJobWithoutAPartialRackRequest() {
        val entry = JobHistory(root).send(project(), 1)
        val record = entry.record
        val damaged = record.toJson().replace("\"support_dynamic_nozzle_map\":true", "\"support_dynamic_nozzle_map\":null")
        assertNull(JobRecord.parse(damaged)!!.estimate.nozzleGrouping)

        val store = JobStore(root)
        store.load()
        val oversized = grouping.copy(filamentChangeSequence = List(JobStore.MAX_RECORD_BYTES.toInt() / 2) { it % 2 })
        val saved = store.update(record.copy(estimate = record.estimate.copy(nozzleGrouping = oversized))).single()
        assertEquals(record.estimate.copy(nozzleGrouping = null), saved.record.estimate)
        val restored = JobStore(root).load().single()
        assertEquals(saved.record, restored.record)
        assertNotNull(restored.snapshot)
    }
}
