package io.github.madtreasures.slicy.engine

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * The size that the scene reports for an object with copies on several plates, and projects with the clumping
 * detection of the printers that have it (they need a prime tower clear of its area). Runs the real engine like
 * [EngineTest] and is skipped unless the engine is given, see build.gradle.kts.
 */
class CopiesAndPrimeTowerTest {
    companion object {
        private val hostLib: String? = System.getProperty("slicy.hostLib")
        private val resources: String? = System.getProperty("slicy.resources")
        private lateinit var work: File

        private const val H2D = "Bambu Lab H2D 0.4 nozzle"
        private const val A1_MINI = "Bambu Lab A1 mini 0.4 nozzle"
        private const val X1C = "Bambu Lab X1 Carbon 0.4 nozzle"

        fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

        fun model(name: String): File {
            val target = File(work, name)
            if (!target.exists()) {
                CopiesAndPrimeTowerTest::class.java.getResourceAsStream("/models/$name")!!.use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }
            return target
        }

        @AfterClass
        @JvmStatic
        fun removeFiles() {
            if (::work.isInitialized) TestFiles.removeWorkDirectory(work.toPath())
        }

        @BeforeClass
        @JvmStatic
        fun startEngine() {
            assumeTrue("engine library not given (-PslicyHostLib)", hostLib != null && resources != null)
            work = Files.createTempDirectory("slicy-copies-tower-test").toFile()
            File(work, "out").mkdirs()
            engine { initialize(File(resources!!), File(work, "data"), "en", logLevel = 1) }
        }
    }

    @Before
    fun cleanState() = engine {
        clearScene()
        discardPending()
        selectPrinter(H2D)
        resetSettings(EngineSession.SCOPE_PRINTER)
        resetSettings(EngineSession.SCOPE_PROCESS)
    }

    private fun size(c: SceneInstance) = Vec3(c.max.x - c.min.x, c.max.y - c.min.y, c.max.z - c.min.z)

    private fun assertSize(what: String, expected: Vec3, actual: Vec3) {
        assertEquals("$what x", expected.x, actual.x, 1e-6)
        assertEquals("$what y", expected.y, actual.y, 1e-6)
        assertEquals("$what z", expected.z, actual.z, 1e-6)
    }

    @Test
    fun theSizeOfAnObjectIsThatOfItsFirstCopyOnTheCurrentPlate() {
        engine {
            selectPrinter(A1_MINI)
            // the T shape (40 x 10 x 35 mm) twice, the second copy on a plate of its own, laid down there
            openFile(model("tshape.stl"))
            importPending()
            assertEquals(2, setInstanceCount(0, 2))
            assertEquals(1, moveToPlate(0, 1, EngineSession.NEW_PLATE))
            selectPlate(1)
            rotateObject(0, 0, Math.PI / 2)
            var scene = scene()
            val copies = scene.objects[0].instances
            assertEquals(listOf(0, 1), copies.map { it.plate })
            assertSize("copy on plate 0", Vec3(40.0, 10.0, 35.0), size(copies[0]))
            // (the arranger may have turned the moved copy about the vertical axis as well)
            assertTrue("copy on plate 1: ${size(copies[1])}", Math.abs(size(copies[1]).z - 35.0) > 1.0)
            // the object's size is that of the copy on the current plate
            assertSize("object on plate 1", size(copies[1]), scene.objects[0].size)
            // back on the first plate it is that of the first copy
            selectPlate(0)
            scene = scene()
            assertSize("object on plate 0", size(scene.objects[0].instances[0]), scene.objects[0].size)
            // without a copy on the current plate it is that of the first copy (as with one plate)
            addPlate()
            scene = scene()
            assertEquals(2, scene.currentPlate)
            assertSize("object on the empty plate", size(scene.objects[0].instances[0]), scene.objects[0].size)
            // the first copy on the current plate counts: a third copy on plate 1, turned back
            selectPlate(1)
            assertEquals(2, setInstanceCount(0, 2))
            scene = scene()
            val onPlate1 = scene.objects[0].instances.filter { it.plate == 1 }
            assertEquals(2, onPlate1.size)
            assertSize("object with two copies on plate 1", size(onPlate1[0]), scene.objects[0].size)
        }
    }

    /** A printer with clumping detection, the area of that check in its profile and the filaments of the test. */
    private class ClumpingPrinter(
        val printer: TestProjects.Printer,
        val area: Pair<Point2, Point2>,
        val filament: TestProjects.Filament,
        val secondExtruder: Int,
    )

    private val h2d = ClumpingPrinter(
        TestProjects.Printer(H2D, "Bambu Lab H2D", "0.4", 2, "0.20mm Standard @BBL H2D", "0.2", 350.0, 320.0, 325.0),
        Point2(145.0, 310.0) to Point2(256.0, 326.0),
        TestProjects.Filament("Bambu PLA Basic @BBL H2D", "PLA", "#FF8000", 2),
        secondExtruder = 1,
    )
    private val p2s = ClumpingPrinter(
        TestProjects.Printer("Bambu Lab P2S 0.4 nozzle", "Bambu Lab P2S", "0.4", 1, "0.20mm Standard @BBL P2S", "0.2", 256.0, 256.0, 256.0),
        Point2(153.0, 235.0) to Point2(216.0, 256.0),
        TestProjects.Filament("Bambu PLA Basic @BBL P2S", "PLA", "#FF8000", 1),
        secondExtruder = 1,
    )
    private val h2s = ClumpingPrinter(
        TestProjects.Printer("Bambu Lab H2S 0.4 nozzle", "Bambu Lab H2S", "0.4", 1, "0.20mm Standard @BBL H2S", "0.2", 340.0, 320.0, 340.0),
        Point2(172.3, 302.0) to Point2(232.5, 322.0),
        TestProjects.Filament("Bambu PLA Basic @BBL H2S", "PLA", "#FF8000", 1),
        secondExtruder = 1,
    )

    /** A project for [p] with the clumping detection on (if [check]) and two cubes, printed with [filaments] filaments. */
    private fun clumpingProject(p: ClumpingPrinter, filaments: Int, check: Boolean = true): File {
        val file = File(work, "clumping-${p.printer.model.substringAfter("Bambu Lab ").replace(' ', '-')}-$filaments-$check.3mf")
        val second = TestProjects.Filament(p.filament.preset, p.filament.type, "#0080FF", p.secondExtruder)
        TestProjects.project(
            file,
            p.printer,
            if (filaments == 2) listOf(p.filament, second) else listOf(p.filament),
            listOf(
                TestProjects.Cube("left", 20.0, p.printer.width / 2 - 30.0, p.printer.depth / 2, filament = 1),
                TestProjects.Cube("right", 20.0, p.printer.width / 2 + 30.0, p.printer.depth / 2, filament = filaments),
            ),
            settings = if (check) mapOf("enable_wrapping_detection" to "1") else emptyMap(),
        )
        return file
    }

    private fun EngineSession.clumpingCheckIsOn() =
        describeSettings(EngineSession.SCOPE_PROCESS, listOf("enable_wrapping_detection")).single().value == "1"

    /** Points of the prime tower in the tool paths of the last slice: how many lie in [tower] (with its brim), how many in [area]. */
    private fun EngineSession.towerPoints(result: SliceResult, tower: WipeTower, area: Pair<Point2, Point2>): Pair<Int, Int> {
        val ids = result.roles.filter { it.name == "Prime tower" }.map { it.id }.toSet()
        assertTrue(result.roles.toString(), ids.isNotEmpty())
        val paths = toolpaths()
        var inTower = 0
        var inArea = 0
        for (v in 0 until paths.vertexCount) {
            if (paths.roles[v].toInt() !in ids) continue
            val x = paths.positions[3 * v]
            val y = paths.positions[3 * v + 1]
            if (x >= tower.x - tower.brim - 1 && x <= tower.x + tower.width + tower.brim + 1 &&
                y >= tower.y - tower.brim - 1 && y <= tower.y + tower.depth + tower.brim + 1
            ) inTower++
            if (x > area.first.x && x < area.second.x && y > area.first.y && y < area.second.y) inArea++
        }
        releaseToolpaths()
        return inTower to inArea
    }

    @Test
    fun aProjectWithTheClumpingCheckSlicesWithAPrimeTowerOutsideItsArea() {
        for (p in listOf(h2d, p2s, h2s)) {
            for (filaments in listOf(1, 2)) {
                // the H2S is only checked with one filament
                if (p === h2s && filaments == 2) continue
                val what = "${p.printer.model}, $filaments filament(s)"
                engine {
                    clearScene()
                    selectPrinter(p.printer.preset)
                    resetSettings(EngineSession.SCOPE_PROCESS)
                    val info = openFile(clumpingProject(p, filaments))
                    assertTrue(what, info.settings.any { it.key == "enable_wrapping_detection" && it.value == "1" })
                    val scene = importPending(ImportOptions())
                    assertTrue(what, clumpingCheckIsOn())
                    assertEquals(what, (1..filaments).toList(), scene.filamentsUsed)
                    assertTrue(what, scene.allInside)
                    // a prime tower is needed even for one filament; with its brim it keeps clear of the area of the check
                    assertNotNull(what, scene.wipeTower)
                    val tower = scene.wipeTower!!
                    val x0 = scene.bed.min.x + tower.x - 2 * tower.brim
                    val x1 = scene.bed.min.x + tower.x + tower.width + 2 * tower.brim
                    val y0 = scene.bed.min.y + tower.y - 2 * tower.brim
                    val y1 = scene.bed.min.y + tower.y + tower.depth + 2 * tower.brim
                    assertFalse(
                        "$what: the prime tower ($x0..$x1, $y0..$y1) lies on the area of the check ${p.area}",
                        x0 < p.area.second.x && x1 > p.area.first.x && y0 < p.area.second.y && y1 > p.area.first.y,
                    )
                    assertEquals(what, scene.wipeTower, scene.plates[0].wipeTower)
                    // no object lies on the area or on the tower
                    for (obj in scene.objects) {
                        val c = obj.instances.single()
                        assertFalse(
                            "$what: ${obj.name} lies on the area of the check",
                            c.min.x < p.area.second.x && c.max.x > p.area.first.x && c.min.y < p.area.second.y && c.max.y > p.area.first.y,
                        )
                        assertFalse(
                            "$what: ${obj.name} lies on the prime tower",
                            c.min.x < x1 && c.max.x > x0 && c.min.y < y1 && c.max.y > y0,
                        )
                    }
                    val result = slice(File(work, "out/clumping-${p.printer.model.substringAfter("Bambu Lab ")}-$filaments.gcode.3mf"))
                    assertTrue("$what: ${result.errors}", result.printable)
                    assertTrue(what, result.wipeTower)
                    val (inTower, inArea) = towerPoints(result, tower, p.area)
                    assertTrue("$what: points of the prime tower in its place: $inTower", inTower > 100)
                    assertEquals("$what: points of the prime tower on the area of the check", 0, inArea)
                }
            }
        }
    }

    @Test
    fun withoutTheClumpingCheckOneFilamentNeedsNoPrimeTower() {
        engine {
            // the same project without the check: as before, no tower for one filament
            openFile(clumpingProject(h2d, 1, check = false))
            val scene = importPending(ImportOptions())
            assertFalse(clumpingCheckIsOn())
            assertNull(scene.wipeTower)
            val result = slice(File(work, "out/no-clumping-check.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            assertFalse(result.wipeTower)
            releaseToolpaths()

            // a printer without that check does not take it over from a project, as Bambu Studio switches it off there
            clearScene()
            selectPrinter(X1C)
            resetSettings(EngineSession.SCOPE_PROCESS)
            openFile(clumpingProject(h2d, 1))
            val x1c = importPending(ImportOptions())
            assertFalse(clumpingCheckIsOn())
            assertNull(x1c.wipeTower)
        }
    }

    @Test
    fun theClumpingCheckGoesOffOnAPrinterWithoutIt() {
        engine {
            openFile(clumpingProject(h2d, 1))
            importPending(ImportOptions())
            assertTrue(clumpingCheckIsOn())

            // another printer without the check: Bambu Studio switches it off there, and it cannot be switched on
            selectPrinter(X1C)
            assertFalse(clumpingCheckIsOn())
            setSetting(EngineSession.SCOPE_PROCESS, "enable_wrapping_detection", "1")
            assertFalse(clumpingCheckIsOn())
            val scene = scene()
            assertNull("one filament without the check needs no prime tower", scene.wipeTower)
            // the slicer does not refuse to print several objects one by one, which it does with the check
            setSetting(EngineSession.SCOPE_PROCESS, "print_sequence", "by object")
            assertTrue(arrange())
            assertEquals(2, scene().objects.size)
            val result = slice(File(work, "out/clumping-off-by-object.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            releaseToolpaths()

            // back on a printer with the check, the user can switch it on again (it is not switched on by itself)
            selectPrinter(H2D)
            assertFalse(clumpingCheckIsOn())
            setSetting(EngineSession.SCOPE_PROCESS, "enable_wrapping_detection", "1")
            assertTrue(clumpingCheckIsOn())
            // (the printer settings of the H2D have the area: going back to them keeps it on)
            resetSettings(EngineSession.SCOPE_PRINTER)
            assertTrue(clumpingCheckIsOn())
        }
    }

    private val x1c = TestProjects.Printer(X1C, "Bambu Lab X1 Carbon", "0.4", 1, "0.20mm Standard @BBL X1C", "0.2", 256.0, 256.0, 250.0)

    /** A project for the X1C with two cubes in two filaments and the prime tower where the author put it. */
    private fun x1cProjectWithTower(name: String, tower: Pair<Double, Double>): File {
        val file = File(work, "$name.3mf")
        TestProjects.project(
            file,
            x1c,
            listOf(TestProjects.Filament("Bambu PLA Basic @BBL X1C", "PLA", "#FF8000"), TestProjects.Filament("Bambu PLA Basic @BBL X1C", "PLA", "#0080FF")),
            listOf(
                TestProjects.Cube("left", 20.0, 110.0, 150.0, filament = 1),
                TestProjects.Cube("right", 20.0, 160.0, 150.0, filament = 2),
            ),
            towers = listOf(tower),
        )
        return file
    }

    private fun overlaps(tower: WipeTower, bedMin: Point2, area: Pair<Point2, Point2>, margin: Double = 0.0): Boolean {
        val x0 = bedMin.x + tower.x - margin
        val y0 = bedMin.y + tower.y - margin
        return x0 < area.second.x && x0 + tower.width + 2 * margin > area.first.x && y0 < area.second.y && y0 + tower.depth + 2 * margin > area.first.y
    }

    @Test
    fun aPrimeTowerThatTheAuthorPlacedStaysUnlessTheSlicerWouldRefuseIt() {
        // the area that the X1C keeps free for itself, in its front left corner
        val excluded = Point2(0.0, 0.0) to Point2(18.0, 28.0)
        engine {
            selectPrinter(X1C)
            resetSettings(EngineSession.SCOPE_PROCESS)
            // beside that area: the tower stays where the author put it, although its brim comes close to the area
            openFile(x1cProjectWithTower("x1c-tower-beside", 22.0 to 5.0))
            var scene = importPending(ImportOptions(keepPlates = true))
            val beside = scene.plates[0].wipeTower!!
            assertEquals(22.0, beside.x, 1e-6)
            assertEquals(5.0, beside.y, 1e-6)
            assertTrue("brim close to the area: $beside", overlaps(beside, scene.bed.min, excluded, 2 * beside.brim + 1.0))
            val besideResult = slice(File(work, "out/x1c-tower-beside.gcode.3mf"))
            assertTrue(besideResult.errors.toString(), besideResult.printable)
            assertTrue(besideResult.wipeTower)
            val (besideInTower, besideInArea) = towerPoints(besideResult, beside, excluded)
            assertTrue("points of the prime tower in its place: $besideInTower", besideInTower > 100)
            assertEquals(0, besideInArea)

            // on that area the slicer would refuse it: it is pushed off, the shortest way, with room for its brim
            clearScene()
            openFile(x1cProjectWithTower("x1c-tower-on-area", 5.0 to 5.0))
            scene = importPending(ImportOptions(keepPlates = true))
            val pushed = scene.plates[0].wipeTower!!
            assertFalse("still on the area: $pushed", overlaps(pushed, scene.bed.min, excluded))
            assertEquals(5.0, pushed.y, 1e-6)
            assertTrue("$pushed", pushed.x >= excluded.second.x + 2 * pushed.brim + 1.0 - 1e-6)
            val pushedResult = slice(File(work, "out/x1c-tower-on-area.gcode.3mf"))
            assertTrue(pushedResult.errors.toString(), pushedResult.printable)
            val (pushedInTower, pushedInArea) = towerPoints(pushedResult, pushed, excluded)
            assertTrue("points of the prime tower in its place: $pushedInTower", pushedInTower > 100)
            assertEquals(0, pushedInArea)
        }

        // the same for the area of the clumping detection of the H2D
        engine {
            clearScene()
            selectPrinter(H2D)
            resetSettings(EngineSession.SCOPE_PROCESS)
            val file = File(work, "h2d-tower-on-clumping-area.3mf")
            TestProjects.project(
                file, h2d.printer, listOf(h2d.filament),
                listOf(TestProjects.Cube("cube", 20.0, 175.0, 160.0, filament = 1)),
                settings = mapOf("enable_wrapping_detection" to "1"),
                towers = listOf(180.0 to 300.0),
            )
            openFile(file)
            val scene = importPending(ImportOptions(keepPlates = true))
            assertTrue(clumpingCheckIsOn())
            val tower = scene.plates[0].wipeTower!!
            assertFalse("still on the area: $tower", overlaps(tower, scene.bed.min, h2d.area))
            // (pushed straight towards the front, out of the area behind it)
            assertEquals(180.0, tower.x, 1e-6)
            val result = slice(File(work, "out/h2d-tower-on-clumping-area.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            val (inTower, inArea) = towerPoints(result, tower, h2d.area)
            assertTrue("points of the prime tower in its place: $inTower", inTower > 100)
            assertEquals(0, inArea)
        }
    }
}
