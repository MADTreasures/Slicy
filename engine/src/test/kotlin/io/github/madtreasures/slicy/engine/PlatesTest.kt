package io.github.madtreasures.slicy.engine

import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * Several plates in one project: adding, removing and choosing plates, moving objects between them, arranging all of
 * them, projects imported with their plates, a change of the printer and slicing the current plate. Runs the real
 * engine like [EngineTest] and is skipped unless the engine is given, see build.gradle.kts.
 */
class PlatesTest {
    companion object {
        private val hostLib: String? = System.getProperty("slicy.hostLib")
        private val resources: String? = System.getProperty("slicy.resources")
        private lateinit var work: File

        private const val H2D = "Bambu Lab H2D 0.4 nozzle"
        private const val A1_MINI = "Bambu Lab A1 mini 0.4 nozzle"
        private const val PROCESS_H2D = "0.20mm Standard @BBL H2D"
        private const val PLA_H2D = "Bambu PLA Basic @BBL H2D"
        private const val PETG_H2D = "Bambu PETG HF @BBL H2D 0.4 nozzle"

        /** The import options that the Kotlin classes of engine 1.0.0 sent (ImportOptions().toJson() of that version). */
        private const val OPTIONS_1_0_0 = """{"plate":0,"scale":1.0,"use_filaments":true,"use_settings":true}"""

        fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

        fun model(name: String): File {
            val target = File(work, name)
            if (!target.exists()) {
                PlatesTest::class.java.getResourceAsStream("/models/$name")!!.use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }
            return target
        }

        @BeforeClass
        @JvmStatic
        fun startEngine() {
            assumeTrue("engine library not given (-PslicyHostLib)", hostLib != null && resources != null)
            work = Files.createTempDirectory("slicy-plates-test").toFile()
            engine { initialize(File(resources!!), File(work, "data"), "en", logLevel = 1) }
        }
    }

    @Before
    fun cleanState() = engine { reset() }

    private fun EngineSession.reset() {
        clearScene()
        discardPending()
        selectPrinter(H2D)
        resetSettings(EngineSession.SCOPE_PRINTER)
        selectProcess(PROCESS_H2D)
        resetSettings(EngineSession.SCOPE_PROCESS)
        setFilaments(listOf(FilamentChoice(PLA_H2D, "#00AE42", 2)))
        resetSettings(EngineSession.filamentScope(0))
        setBedType("Textured PEI Plate")
    }

    /** Adds a cube of 20 mm (times [scale]) to the current plate. */
    private fun EngineSession.addCube(scale: Double = 1.0): Scene {
        openFile(model("cube20.stl"))
        return importPending(ImportOptions(scale = scale))
    }

    private fun threePlates(): File = File(work, "three-plates.3mf").also { if (!it.exists()) TestProjects.threePlates(it) }

    private fun assertNear(what: String, expected: Point2, actual: Vec3, tolerance: Double = 1e-3) =
        assertTrue("$what: expected $expected, found $actual", abs(expected.x - actual.x) <= tolerance && abs(expected.y - actual.y) <= tolerance)

    /** The copies of every plate lie on the plate and apart from each other. */
    private fun assertLaidOut(scene: Scene) {
        val bed = scene.bed
        for (plate in scene.plates.indices) {
            val copies = scene.objects.flatMap { obj -> obj.instances.filter { it.plate == plate }.map { obj.name to it } }
            for ((name, c) in copies)
                assertTrue(
                    "$name on plate $plate lies at x ${c.min.x}..${c.max.x}, y ${c.min.y}..${c.max.y}",
                    c.min.x >= bed.min.x - 1e-6 && c.max.x <= bed.max.x + 1e-6 && c.min.y >= bed.min.y - 1e-6 && c.max.y <= bed.max.y + 1e-6,
                )
            for (i in copies.indices)
                for (j in i + 1 until copies.size) {
                    val a = copies[i].second
                    val b = copies[j].second
                    assertFalse(
                        "${copies[i].first} and ${copies[j].first} overlap on plate $plate",
                        a.min.x < b.max.x && b.min.x < a.max.x && a.min.y < b.max.y && b.min.y < a.max.y,
                    )
                }
        }
    }

    private fun expectError(code: String, block: () -> Unit) {
        try {
            block()
            fail("expected an error with the code $code")
        } catch (e: EngineException) {
            assertEquals(e.message, code, e.code)
        }
    }

    /** Pixels of a picture that show something. */
    private fun covered(picture: PlateThumbnail) = (3 until picture.rgba.size step 4).count { picture.rgba[it] != 0.toByte() }

    /** Pixels of a picture whose colour is clearly more red than blue ([reddish]) or the other way round. */
    private fun tinted(picture: PlateThumbnail, reddish: Boolean) = (0 until picture.rgba.size step 4).count {
        val r = picture.rgba[it].toInt() and 0xFF
        val b = picture.rgba[it + 2].toInt() and 0xFF
        picture.rgba[it + 3] != 0.toByte() && (if (reddish) r > b + 40 else b > r + 40)
    }

    @Test
    fun platesAreAddedRenamedChosenAndRemoved() {
        engine {
            // a new project has one empty plate
            var plates = plates()
            assertEquals(0, plates.currentPlate)
            assertEquals(EngineSession.MAX_PLATES, plates.maxPlates)
            assertEquals(listOf(ScenePlate(0, "", 0, 0, emptyList(), true, null, false)), plates.plates)
            assertEquals(plates.plates, scene().plates)

            addCube()
            assertEquals(1, addPlate())
            var scene = scene()
            assertEquals(1, scene.currentPlate)
            assertEquals(listOf(1, 0), scene.plates.map { it.instances })
            // what is added goes onto the current plate, in the coordinates of that plate
            addCube()
            assertEquals(2, addPlate())
            scene = addCube()
            assertEquals(2, scene.currentPlate)
            assertEquals(listOf(0, 1, 2), scene.objects.map { it.instances.single().plate })
            assertEquals(listOf(listOf(0), listOf(1), listOf(2)), scene.objects.map { it.plates })
            assertEquals(listOf(1, 1, 1), scene.plates.map { it.objects })
            val middle = scene.objects[0].instances.single().offset
            for (obj in scene.objects)
                assertNear(obj.name, Point2(middle.x, middle.y), obj.instances.single().offset)
            assertTrue(scene.allInside)
            assertEquals(listOf(1), scene.filamentsUsed)
            assertTrue(scene.plates.all { it.allInside && it.filaments == listOf(1) && it.wipeTower == null && !it.sliced })

            renamePlate(0, "first")
            renamePlate(2, "third")
            assertEquals(listOf("first", "", "third"), plates().plates.map { it.name })
            selectPlate(1)
            assertEquals(1, plates().currentPlate)
            assertEquals(1, scene().currentPlate)
            for (bad in listOf(-1, 3)) {
                expectError(EngineException.ERROR) { selectPlate(bad) }
                expectError(EngineException.ERROR) { renamePlate(bad, "x") }
                expectError(EngineException.ERROR) { removePlate(bad) }
                expectError(EngineException.ERROR) { plateThumbnail(bad, 16, 16) }
            }
            assertEquals(1, plates().currentPlate)

            // a plate goes with its copies; the current plate stays the same plate
            removePlate(0)
            plates = plates()
            assertEquals(listOf("", "third"), plates.plates.map { it.name })
            assertEquals(0, plates.currentPlate)
            scene = scene()
            assertEquals(2, scene.objects.size)
            assertEquals(listOf(0, 1), scene.objects.map { it.instances.single().plate })
            // if the current plate goes, the one before it becomes the current one ...
            selectPlate(1)
            removePlate(1)
            assertEquals(0, plates().currentPlate)
            assertEquals(1, scene().objects.size)
            // ... or, for the first plate, the new first plate
            addPlate()
            selectPlate(0)
            removePlate(0)
            plates = plates()
            assertEquals(0, plates.currentPlate)
            assertEquals(listOf(0), plates.plates.map { it.instances })
            assertTrue(scene().isEmpty)
            // the last plate stays
            expectError(EngineException.LAST_PLATE) { removePlate(0) }

            // no more than 36 plates
            while (plates().plates.size < EngineSession.MAX_PLATES) addPlate()
            expectError(EngineException.TOO_MANY_PLATES) { addPlate() }
            plates = plates()
            assertEquals(EngineSession.MAX_PLATES, plates.plates.size)
            assertEquals(EngineSession.MAX_PLATES - 1, plates.currentPlate)
            // clearing the scene leaves one empty plate
            clearScene()
            plates = plates()
            assertEquals(listOf(ScenePlate(0, "", 0, 0, emptyList(), true, null, false)), plates.plates)
            assertEquals(0, plates.currentPlate)
        }
    }

    @Test
    fun objectsAndSingleCopiesMoveToOtherPlates() {
        engine {
            addCube()
            assertEquals(3, setInstanceCount(0, 3))
            // one copy onto a new plate; the current plate stays
            assertEquals(1, moveToPlate(0, 1))
            var scene = scene()
            assertEquals(0, scene.currentPlate)
            assertEquals(listOf(0, 1, 0), scene.objects[0].instances.map { it.plate })
            assertEquals(listOf(0, 1), scene.objects[0].plates)
            assertEquals(listOf(1, 1), scene.plates.map { it.objects })
            assertEquals(listOf(2, 1), scene.plates.map { it.instances })
            assertTrue(scene.plates.all { it.allInside })
            assertLaidOut(scene)

            // the number of copies is that of the current plate
            assertEquals(1, setInstanceCount(0, 1))
            assertEquals(listOf(0, 1), scene().objects[0].instances.map { it.plate })
            selectPlate(1)
            assertEquals(3, setInstanceCount(0, 3))
            scene = scene()
            assertEquals(listOf(0, 1, 1, 1), scene.objects[0].instances.map { it.plate })
            assertEquals(listOf(1, 3), scene.plates.map { it.instances })
            assertLaidOut(scene)

            // all copies of an object onto a plate: those that are there already keep their places
            selectPlate(0)
            addCube()
            val kept = scene().objects[0].instances.drop(1).map { it.offset }
            assertEquals(1, moveToPlate(0, EngineSession.ALL_COPIES, 1))
            scene = scene()
            assertEquals(0, scene.currentPlate)
            assertEquals(listOf(1, 1, 1, 1), scene.objects[0].instances.map { it.plate })
            assertEquals(kept, scene.objects[0].instances.drop(1).map { it.offset })
            assertEquals(listOf(listOf(1), listOf(0)), scene.objects.map { it.plates })
            assertEquals(listOf(1, 4), scene.plates.map { it.instances })
            assertTrue(scene.plates.all { it.allInside })
            assertLaidOut(scene)
            // ... or onto a new plate, which leaves the plate empty that they came from
            assertEquals(2, moveToPlate(1))
            scene = scene()
            assertEquals(0, scene.currentPlate)
            assertEquals(listOf(0, 4, 1), scene.plates.map { it.instances })
            assertEquals(listOf(2), scene.objects[1].plates)
            assertLaidOut(scene)

            expectError(EngineException.ERROR) { moveToPlate(2, 0, 0) }
            expectError(EngineException.ERROR) { moveToPlate(0, 4, 0) }
            expectError(EngineException.ERROR) { moveToPlate(0, 0, 3) }
            assertEquals(listOf(0, 4, 1), plates().plates.map { it.instances })
            // an object goes with its copies on all plates; the plates stay
            removeObject(0)
            assertEquals(listOf(0, 0, 1), plates().plates.map { it.instances })
        }
    }

    @Test
    fun arrangingAllPlatesFillsThemInTurn() {
        engine {
            selectPrinter(A1_MINI)
            resetSettings(EngineSession.SCOPE_PROCESS)
            // cubes of 100 mm: one fits onto the plate of the A1 mini (180 mm), the others lie beside it
            repeat(3) { addCube(scale = 5.0) }
            var scene = scene()
            assertEquals(1, scene.plates.size)
            assertFalse(scene.allInside)
            assertEquals(1, scene.objects.count { it.instances.single().inside })
            // an empty plate, and a plate with a cube of 20 mm
            addPlate()
            addPlate()
            addCube()
            assertEquals(2, scene().currentPlate)

            assertTrue(arrangeAll())
            scene = scene()
            // the first plate is filled first, the empty plate is gone
            assertEquals(listOf(2, 1, 1), scene.plates.map { it.instances })
            assertTrue(scene.plates.all { it.allInside })
            assertTrue(scene.allInside)
            assertLaidOut(scene)
            assertEquals(0, scene.objects.last().instances.single().plate)
            assertEquals(2, scene.currentPlate)

            // what fits on no plate lies beside its plate, and arranging all plates says so
            addCube(scale = 10.0)
            assertFalse(arrangeAll())
            scene = scene()
            assertEquals(listOf(2, 1, 2), scene.plates.map { it.instances })
            val huge = scene.objects.last().instances.single()
            assertEquals(2, huge.plate)
            assertTrue("the cube of 200 mm lies at x ${huge.min.x}", huge.min.x > scene.bed.max.x)
            assertEquals(listOf(true, true, false), scene.plates.map { it.allInside })

            // 36 plates at most: with room for one cube per plate, a 37th cube lies beside its plate
            clearScene()
            addCube(scale = 5.0)
            while (plates().plates.size < EngineSession.MAX_PLATES) {
                addPlate()
                assertEquals(1, setInstanceCount(0, 1))
            }
            selectPlate(0)
            addCube(scale = 5.0)
            assertFalse(arrangeAll())
            scene = scene()
            assertEquals(EngineSession.MAX_PLATES, scene.plates.size)
            assertEquals(37, scene.objects.sumOf { it.instances.size })
            assertEquals(1, scene.objects.sumOf { obj -> obj.instances.count { !it.inside } })
            assertEquals(EngineSession.MAX_PLATES - 1, scene.plates.count { it.allInside })
        }
    }

    @Test
    fun whatFindsNoPlaceOnTheCurrentPlateGoesOntoNewPlates() {
        engine {
            selectPrinter(A1_MINI)
            resetSettings(EngineSession.SCOPE_PROCESS)
            addCube(scale = 5.0)
            addPlate()
            // as before: what finds no place on the plate lies beside it
            repeat(3) { addCube(scale = 5.0) }
            var scene = scene()
            assertEquals(listOf(1, 3), scene.plates.map { it.instances })
            assertEquals(listOf(true, false), scene.plates.map { it.allInside })

            assertEquals(2, moveOutsideToNewPlates())
            scene = scene()
            assertEquals(1, scene.currentPlate)
            assertEquals(listOf(1, 1, 1, 1), scene.plates.map { it.instances })
            assertTrue(scene.plates.all { it.allInside })
            assertLaidOut(scene)
            assertEquals(0, moveOutsideToNewPlates())
            assertEquals(4, plates().plates.size)
        }
    }

    @Test
    fun aProjectGoesOntoTheCurrentPlateAsWithEngine100() {
        val project = threePlates()
        engine {
            val info = openFile(project)
            assertEquals(listOf(1, 2, 3), info.plates.map { it.index })
            assertEquals(listOf("first", "second", "third"), info.plates.map { it.name })
            assertEquals(listOf(2, 1, 2), info.plates.map { it.objects })
            // what the plates of the file have set for themselves, which the engine does not take over
            assertEquals(emptyList<ImportSetting>(), info.plates[0].settings)
            assertEquals(listOf("print_sequence" to "by object"), info.plates[1].settings.map { it.key to it.value })
            assertEquals(listOf("curr_bed_type" to "Cool Plate"), info.plates[2].settings.map { it.key to it.value })

            // the options of engine 1.0.0: everything onto the current plate
            val old = NativeEngine.nativeImportPending(OPTIONS_1_0_0)
            val scene = Scene.parse(old)
            assertEquals(1, scene.plates.size)
            assertEquals(0, scene.currentPlate)
            assertEquals(listOf("shared", "cube20", "cube30", "small"), scene.objects.map { it.name })
            assertEquals(listOf(2, 1, 1, 1), scene.objects.map { it.instances.size })
            assertTrue(scene.objects.all { obj -> obj.plates == listOf(0) && obj.instances.all { it.plate == 0 } })
            assertTrue(scene.allInside)
            assertLaidOut(scene)
            assertEquals(emptyList<LayerRangeChange>(), scene.rangeChanges)
            // exactly the same with the options of now
            reset()
            openFile(project)
            assertEquals(old, NativeEngine.nativeImportPending(ImportOptions().toJson()))
            reset()
            openFile(project)
            assertEquals(old, NativeEngine.nativeImportPending(ImportOptions(keepPlates = false).toJson()))
        }
    }

    @Test
    fun aProjectKeepsItsPlatesOnRequest() {
        val project = threePlates()
        engine {
            openFile(project)
            val scene = importPending(ImportOptions(keepPlates = true))
            assertEquals(listOf("first", "second", "third"), scene.plates.map { it.name })
            assertEquals(0, scene.currentPlate)
            assertEquals(listOf("shared", "cube20", "cube30", "small"), scene.objects.map { it.name })
            assertEquals(listOf(listOf(0, 2), listOf(0), listOf(1), listOf(2)), scene.objects.map { it.plates })
            assertEquals(listOf(0, 2), scene.objects[0].instances.map { it.plate })
            // on a plate of the same size everything keeps its place on its plate
            assertNear("shared on the first plate", Point2(100.0, 160.0), scene.objects[0].instances[0].offset)
            assertNear("shared on the third plate", Point2(100.0, 160.0), scene.objects[0].instances[1].offset)
            assertNear("cube20", Point2(250.0, 160.0), scene.objects[1].instances[0].offset)
            assertNear("cube30", Point2(175.0, 160.0), scene.objects[2].instances[0].offset)
            assertNear("small", Point2(250.0, 160.0), scene.objects[3].instances[0].offset)
            assertEquals(listOf(2, 1, 2), scene.plates.map { it.objects })
            assertEquals(listOf(2, 1, 2), scene.plates.map { it.instances })
            assertEquals(listOf(listOf(1), listOf(2), listOf(1, 2)), scene.plates.map { it.filaments })
            assertTrue(scene.plates.all { it.allInside })
            // the plate with two filaments needs a prime tower, the others do not
            assertEquals(listOf(false, false, true), scene.plates.map { it.wipeTower != null })
            assertEquals(listOf(1), scene.filamentsUsed)
            assertNull(scene.wipeTower)
            // the filaments and settings of the project, as for every project on an empty scene
            val catalog = catalog()
            assertEquals(listOf(PLA_H2D, PETG_H2D), catalog.projectFilaments.map { it.preset })
            assertEquals(listOf("#FF8000", "#0080FF"), catalog.projectFilaments.map { it.color })
            assertEquals(listOf(2, 1), catalog.projectFilaments.map { it.extruder })
            assertEquals("0.16mm Standard @BBL H2D", catalog.process)
            assertEquals(scene.plates, plates().plates)

            // the current plate is the one of the scene
            selectPlate(2)
            val third = scene()
            assertEquals(2, third.currentPlate)
            assertEquals(listOf(1, 2), third.filamentsUsed)
            assertEquals(third.plates[2].wipeTower, third.wipeTower)
            assertNotNull(third.wipeTower)
        }
    }

    @Test
    fun thePlatesOfAProjectAreAddedAfterThoseOfTheScene() {
        val project = threePlates()
        engine {
            addCube()
            openFile(project)
            var scene = importPending(ImportOptions(keepPlates = true))
            assertEquals(listOf("", "first", "second", "third"), scene.plates.map { it.name })
            assertEquals(1, scene.currentPlate)
            assertEquals(listOf("cube20.stl", "shared", "cube20", "cube30", "small"), scene.objects.map { it.name })
            assertEquals(listOf(listOf(0), listOf(1, 3), listOf(1), listOf(2), listOf(3)), scene.objects.map { it.plates })
            assertEquals(listOf(1, 2, 1, 2), scene.plates.map { it.instances })
            assertTrue(scene.plates.all { it.allInside })
            assertLaidOut(scene)
            // the filaments of the scene stay
            assertEquals(Pair(PLA_H2D, "#00AE42"), catalog().projectFilaments.first().let { it.preset to it.color })

            // more plates than a project can have: nothing is imported, the file stays open
            while (plates().plates.size < 34) addPlate()
            val before = scene()
            openFile(project)
            expectError(EngineException.TOO_MANY_PLATES) { importPending(ImportOptions(keepPlates = true)) }
            scene = scene()
            assertEquals(34, scene.plates.size)
            assertEquals(33, scene.currentPlate)
            assertEquals(before.objects.map { it.name }, scene.objects.map { it.name })
            // without the option everything goes onto the current plate
            scene = importPending()
            assertEquals(34, scene.plates.size)
            assertEquals(5, scene.plates[33].instances)
            assertEquals(4, scene.plates[33].objects)
            assertTrue(scene.plates[33].allInside)

            // one plate of a project goes onto the current plate, with the option as well
            addPlate()
            openFile(project)
            scene = importPending(ImportOptions(plate = 3, keepPlates = true))
            assertEquals(35, scene.plates.size)
            val added = scene.objects.filter { obj -> obj.instances.any { it.plate == 34 } }
            assertEquals(listOf("shared", "small"), added.map { it.name })
            assertEquals(listOf(1, 1), added.map { it.instances.size })
            assertNear("shared", Point2(100.0, 160.0), added[0].instances[0].offset)
            assertNear("small", Point2(250.0, 160.0), added[1].instances[0].offset)

            // plain geometry as well
            addPlate()
            openFile(model("cube20.stl"))
            scene = importPending(ImportOptions(keepPlates = true))
            assertEquals(EngineSession.MAX_PLATES, scene.plates.size)
            assertEquals(35, scene.objects.last().instances.single().plate)
            assertEquals(1, scene.plates[35].instances)
        }
    }

    @Test
    fun aPrinterChangeRefitsEveryPlate() {
        val project = threePlates()
        engine {
            openFile(project)
            importPending(ImportOptions(keepPlates = true))
            selectPlate(1)
            // the A1 mini has a plate of 180 mm and one nozzle
            selectPrinter(A1_MINI)
            assertFitted(scene(), 1)

            // the same project opened for the A1 mini
            reset()
            selectPrinter(A1_MINI)
            resetSettings(EngineSession.SCOPE_PROCESS)
            openFile(project)
            assertFitted(importPending(ImportOptions(keepPlates = true)), 0)
            for (plate in 0..2) {
                selectPlate(plate)
                val result = slice(File(work, "out/a1mini-plate${plate + 1}.gcode.3mf"))
                assertTrue(result.errors.toString(), result.printable)
                assertEquals(plate == 2, result.wipeTower)
                assertEquals(if (plate == 2) 2 else 1, result.filaments.size)
            }
        }
    }

    /** The three plates of [TestProjects.threePlates] on the A1 mini: each with its objects, on it. */
    private fun assertFitted(scene: Scene, current: Int) {
        assertEquals(current, scene.currentPlate)
        assertEquals(listOf("first", "second", "third"), scene.plates.map { it.name })
        assertEquals(180.0, scene.bed.width, 1e-6)
        assertEquals(listOf(listOf(0, 2), listOf(0), listOf(1), listOf(2)), scene.objects.map { it.plates })
        assertTrue(scene.plates.toString(), scene.plates.all { it.allInside })
        assertLaidOut(scene)
        // one prime tower, on the plate with two filaments, clear of its objects
        assertEquals(listOf(false, false, true), scene.plates.map { it.wipeTower != null })
        val tower = scene.plates[2].wipeTower!!
        for (obj in scene.objects)
            for (c in obj.instances.filter { it.plate == 2 })
                assertFalse(
                    "${obj.name} lies on the prime tower",
                    c.min.x < tower.x + tower.width + tower.brim && c.max.x > tower.x - tower.brim &&
                        c.min.y < tower.y + tower.depth + tower.brim && c.max.y > tower.y - tower.brim,
                )
    }

    @Test
    fun theCurrentPlateIsSliced() {
        val project = threePlates()
        engine {
            openFile(project)
            importPending(ImportOptions(keepPlates = true))
            assertEquals(listOf(false, false, false), plates().plates.map { it.sliced })
            selectPlate(1)
            val result = slice(File(work, "out/second-plate.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            // the cube of 30 mm, printed with filament 2 (PETG) by the left nozzle
            assertEquals(listOf(1), result.filaments.map { it.index })
            assertEquals("PETG", result.filaments.single().type)
            assertEquals(1, result.filaments.single().extruder)
            assertFalse(result.wipeTower)
            assertEquals(30.0, result.height, 0.1)
            val paths = toolpaths()
            var minX = Double.MAX_VALUE
            var maxX = -Double.MAX_VALUE
            var minY = Double.MAX_VALUE
            var maxY = -Double.MAX_VALUE
            for (v in 0 until paths.vertexCount) {
                if (paths.roles[v].toInt() == SliceResult.ROLE_CUSTOM) continue
                minX = minOf(minX, paths.positions[3 * v].toDouble())
                maxX = maxOf(maxX, paths.positions[3 * v].toDouble())
                minY = minOf(minY, paths.positions[3 * v + 1].toDouble())
                maxY = maxOf(maxY, paths.positions[3 * v + 1].toDouble())
            }
            releaseToolpaths()
            // (with room for a brim)
            assertTrue("x $minX..$maxX y $minY..$maxY", minX > 150.0 && maxX < 200.0 && minY > 135.0 && maxY < 185.0)
            assertEquals(listOf(false, true, false), plates().plates.map { it.sliced })
            // choosing another plate leaves the result as it is ...
            selectPlate(0)
            assertEquals(listOf(false, true, false), plates().plates.map { it.sliced })
            // ... a change on the sliced plate does not
            setInstanceTransform(2, 0, Vec3(150.0, 150.0, 15.0), Vec3.ZERO, Vec3.ONE)
            assertEquals(listOf(false, false, false), plates().plates.map { it.sliced })
            selectPlate(2)
            val third = slice(File(work, "out/third-plate.gcode.3mf"))
            assertTrue(third.errors.toString(), third.printable)
            assertTrue(third.wipeTower)
            assertEquals(listOf(0, 1), third.filaments.map { it.index })
            assertEquals(listOf(false, false, true), plates().plates.map { it.sliced })

            // pictures of the plates, in the colours of the filaments (orange and blue)
            val picture = plateThumbnail(2, 64, 48)
            assertEquals(64, picture.width)
            assertEquals(48, picture.height)
            assertEquals(64 * 48 * 4, picture.rgba.size)
            assertTrue(covered(picture) > 0)
            assertTrue(tinted(picture, reddish = true) > 0)
            assertTrue(tinted(picture, reddish = false) > 0)
            val second = plateThumbnail(1, 64, 48, EngineSession.VIEW_TOP)
            assertTrue(covered(second) > 0)
            assertEquals(0, tinted(second, reddish = true))
            expectError(EngineException.ERROR) { plateThumbnail(0, 0, 48) }
            expectError(EngineException.ERROR) { plateThumbnail(0, 64, 48, 2) }

            // an empty plate shows nothing and is not sliced
            addPlate()
            assertEquals(0, covered(plateThumbnail(3, 32, 32)))
            expectError(EngineException.EMPTY_PLATE) { slice(File(work, "out/empty-plate.gcode.3mf")) }
        }
    }
}
