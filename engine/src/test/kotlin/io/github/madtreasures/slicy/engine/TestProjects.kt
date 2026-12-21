package io.github.madtreasures.slicy.engine

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Project files for the tests, written the way Bambu Studio stores them. */
object TestProjects {
    private const val NAMESPACES =
        "xmlns=\"http://schemas.microsoft.com/3dmanufacturing/core/2015/02\" " +
            "xmlns:BambuStudio=\"http://schemas.bambulab.com/package/2021\" " +
            "xmlns:p=\"http://schemas.microsoft.com/3dmanufacturing/production/2015/06\" requiredextensions=\"p\""
    private const val RELATIONSHIP = "http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"

    /** Size of the plate that the project of [twoPlates] was made for (the H2D). */
    const val PLATE_WIDTH = 350.0
    const val PLATE_DEPTH = 320.0

    /**
     * A cube of a project: [size] mm, standing on the plate with its middle at ([x], [y]) in the coordinates of the
     * file, printed with [filament] (1-based). [settings] are its own settings, as Bambu Studio stores them. It is
     * turned by [rotation] degrees about the vertical axis; [copies] are further copies of it, [ranges] height ranges
     * with a layer height of their own. [parts] are further parts of the object.
     */
    data class Cube(
        val name: String,
        val size: Double,
        val x: Double,
        val y: Double,
        val filament: Int = 1,
        val plate: Int = 1,
        val settings: Map<String, String> = emptyMap(),
        val rotation: Double = 0.0,
        val copies: List<Copy> = emptyList(),
        val ranges: List<Range> = emptyList(),
        val parts: List<Part> = emptyList(),
    )

    /** A further copy of a cube, with its middle at ([x], [y]) in the coordinates of the file, on [plate] (1-based). */
    data class Copy(val x: Double, val y: Double, val plate: Int)

    /** A further part of an object: a cube of the size of the [Cube], with its middle ([dx], [dy]) from that of the cube. */
    data class Part(val dx: Double, val dy: Double)

    /**
     * A height range of an object from [minZ] to [maxZ] mm with layers of [layerHeight] mm (none: the range does not
     * say, which Bambu Studio never writes), printed with [filament] (1-based, 0: that of the object), and with further
     * [options] of its own.
     */
    data class Range(
        val minZ: Double,
        val maxZ: Double,
        val layerHeight: Double?,
        val filament: Int = 0,
        val options: Map<String, String> = emptyMap(),
    )

    /**
     * What a project plans at a layer of a plate, as Bambu Studio's layer slider stores it in
     * Metadata/custom_gcode_per_layer.xml: at the layer whose top is at [z] mm a pause ([PAUSE]), a change to
     * [filament] (1-based, [FILAMENT_CHANGE]) or the G-code [text] ([GCODE]); [COLOR_CHANGE] is what other slicers
     * write for a change of the filament by hand.
     */
    data class LayerChange(val z: Double, val type: Int, val filament: Int = 1, val text: String = "") {
        companion object {
            const val COLOR_CHANGE = 0
            const val PAUSE = 1
            const val FILAMENT_CHANGE = 2
            const val GCODE = 4
        }
    }

    /** A filament of a project file. */
    data class Filament(val preset: String, val type: String, val color: String, val extruder: Int = 1)

    /** The printer that a project was made for, as the project file names it. */
    data class Printer(
        val preset: String,
        val model: String,
        val nozzle: String,
        val nozzles: Int,
        val process: String,
        val layerHeight: String,
        val width: Double,
        val depth: Double,
        val height: Double,
    )

    /**
     * A project for the H2D with two plates: "first" with a cube of 20 mm printed with filament 1 (PLA, right nozzle),
     * "second" with a cube of 30 mm printed with filament 2 (PETG, left nozzle). The process is the one with 0.16 mm
     * layers, with the infill changed to 30 %.
     */
    fun twoPlates(target: File) {
        val cubes = listOf(
            Cube("cube20", 20.0, PLATE_WIDTH / 2, PLATE_DEPTH / 2, filament = 1, plate = 1),
            // Bambu Studio lays the plates out in a row, a fifth of their width apart
            Cube("cube30", 30.0, PLATE_WIDTH * 1.2 + PLATE_WIDTH / 2, PLATE_DEPTH / 2, filament = 2, plate = 2),
        )
        write(target, cubes, listOf("first", "second"), h2dProjectSettings())
    }

    /**
     * A project for the H2D (settings as in [twoPlates]) with three plates in a grid of two columns:
     * - "first": "shared", a cube of 20 mm at (100, 160), and "cube20" at (250, 160), both printed with filament 1;
     * - "second" (printed by object): "cube30" at (175, 160), printed with filament 2;
     * - "third" (on the cool plate, with its own order of the filaments from layer 2 on and its own assignment of the
     *   filaments to the nozzles: filament 1 to the left nozzle, filament 2 to the right one, a high flow nozzle): a copy
     *   of "shared" at (100, 160) and "small", a cube of 10 mm at (250, 160) printed with filament 2.
     * The places are those on the plate.
     */
    fun threePlates(target: File) {
        val row = PLATE_DEPTH * 1.2
        val column = PLATE_WIDTH * 1.2
        val cubes = listOf(
            Cube("shared", 20.0, 100.0, 160.0, filament = 1, plate = 1, copies = listOf(Copy(100.0, 160.0 - row, 3))),
            Cube("cube20", 20.0, 250.0, 160.0, filament = 1, plate = 1),
            Cube("cube30", 30.0, column + 175.0, 160.0, filament = 2, plate = 2),
            Cube("small", 10.0, 250.0, 160.0 - row, filament = 2, plate = 3),
        )
        write(
            target, cubes, listOf("first", "second", "third"), h2dProjectSettings(),
            plateSettings = listOf(
                emptyMap(),
                mapOf("print_sequence" to "by object"),
                // as Bambu Studio writes them (lists separated by spaces)
                mapOf(
                    "bed_type" to "Cool Plate",
                    "other_layers_print_sequence" to "2 10 2 1",
                    "other_layers_print_sequence_nums" to "1",
                    "filament_map_mode" to "Manual",
                    "filament_maps" to "1 2",
                    "filament_volume_maps" to "0 1",
                ),
            ),
        )
    }

    private fun h2dProjectSettings() =
        """{
    "from": "project",
    "name": "project_settings",
    "version": "02.09.02.65",
    "printer_settings_id": "Bambu Lab H2D 0.4 nozzle",
    "printer_model": "Bambu Lab H2D",
    "printer_variant": "0.4",
    "print_settings_id": "0.16mm Standard @BBL H2D",
    "layer_height": "0.16",
    "filament_settings_id": ["Bambu PLA Basic @BBL H2D", "Bambu PETG HF @BBL H2D 0.4 nozzle"],
    "filament_colour": ["#FF8000", "#0080FF"],
    "filament_type": ["PLA", "PETG"],
    "filament_map": ["2", "1"],
    "nozzle_diameter": ["0.4", "0.4"],
    "printable_area": ["0x0", "${PLATE_WIDTH.toInt()}x0", "${PLATE_WIDTH.toInt()}x${PLATE_DEPTH.toInt()}", "0x${PLATE_DEPTH.toInt()}"],
    "printable_height": "325",
    "sparse_infill_density": "30%",
    "different_settings_to_system": ["sparse_infill_density", "", "", ""]
}
"""

    /** A project with one plate, made for [printer], with [cubes] on it. */
    fun onePlate(target: File, printer: Printer, filaments: List<Filament>, cubes: List<Cube>) =
        project(target, printer, filaments, cubes)

    /**
     * A project made for [printer] with the plates [plateNames] (in Bambu Studio's grid, see [threePlates]) and [cubes]
     * on them. [settings] are process settings that the author changed; [towers] are the places of the prime tower of
     * the plates (lower left corner on the plate), as Bambu Studio keeps them (none: the file does not say).
     * [layerChanges] is what the plates (1-based) plan at their layers, [layerChangeMode] what Bambu Studio notes with
     * it: "SingleExtruder" for a project with one filament, "MultiAsSingle" where the objects of the plate print with
     * one filament of several (only then it changes the filament at a layer), "MultiExtruder" otherwise.
     */
    fun project(
        target: File,
        printer: Printer,
        filaments: List<Filament>,
        cubes: List<Cube>,
        plateNames: List<String> = listOf(""),
        settings: Map<String, String> = emptyMap(),
        towers: List<Pair<Double, Double>> = emptyList(),
        layerChanges: Map<Int, List<LayerChange>> = emptyMap(),
        layerChangeMode: String = "MultiAsSingle",
    ) {
        fun list(values: List<String>) = values.joinToString(", ", "[", "]") { "\"$it\"" }
        val w = printer.width.toInt()
        val d = printer.depth.toInt()
        val changed = settings.entries.joinToString("") { (key, value) -> "    \"$key\": \"$value\",\n" }
        val placed = if (towers.isEmpty()) "" else
            "    \"wipe_tower_x\": ${list(towers.map { it.first.toString() })},\n    \"wipe_tower_y\": ${list(towers.map { it.second.toString() })},\n"
        write(
            target, cubes, plateNames,
            """{
    "from": "project",
    "name": "project_settings",
    "version": "02.09.02.65",
    "printer_settings_id": "${printer.preset}",
    "printer_model": "${printer.model}",
    "printer_variant": "${printer.nozzle}",
    "print_settings_id": "${printer.process}",
    "layer_height": "${printer.layerHeight}",
    "filament_settings_id": ${list(filaments.map { it.preset })},
    "filament_colour": ${list(filaments.map { it.color })},
    "filament_type": ${list(filaments.map { it.type })},
    "filament_map": ${list(filaments.map { it.extruder.toString() })},
    "nozzle_diameter": ${list(List(printer.nozzles) { printer.nozzle })},
    "printable_area": ["0x0", "${w}x0", "${w}x$d", "0x$d"],
    "printable_height": "${printer.height.toInt()}",
$changed$placed    "different_settings_to_system": ["${settings.keys.joinToString(";")}", "", "", ""]
}
""",
            layerChanges = layerChanges.entries.joinToString("") { (plate, changes) ->
                val layers = changes.joinToString("") {
                    val gcode = when (it.type) {
                        LayerChange.PAUSE -> "M400 U1"
                        LayerChange.FILAMENT_CHANGE -> "tool_change"
                        else -> it.text
                    }
                    val extra = if (it.type == LayerChange.GCODE || it.type == LayerChange.COLOR_CHANGE) it.text else ""
                    "<layer top_z=\"${it.z}\" type=\"${it.type}\" extruder=\"${it.filament}\" color=\"\" extra=\"$extra\" gcode=\"$gcode\"/>\n"
                }
                "<plate>\n<plate_info id=\"$plate\"/>\n$layers<mode value=\"$layerChangeMode\"/>\n</plate>\n"
            },
        )
    }

    private fun write(
        target: File,
        cubes: List<Cube>,
        plateNames: List<String>,
        projectSettings: String,
        plateSettings: List<Map<String, String>> = emptyList(),
        layerChanges: String = "",
    ) {
        val objects = StringBuilder()
        val build = StringBuilder()
        val settings = StringBuilder()
        val plates = StringBuilder()
        val relations = StringBuilder()
        val ranges = StringBuilder()

        ZipOutputStream(target.outputStream()).use { zip ->
            fun entry(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            entry(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
 <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
 <Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/>
</Types>
""",
            )
            entry(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
 <Relationship Target="/3D/3dmodel.model" Id="rel-1" Type="$RELATIONSHIP"/>
</Relationships>
""",
            )
            for ((i, cube) in cubes.withIndex()) {
                val meshId = 2 * i + 1
                val objectId = 2 * i + 2
                val path = "/3D/Objects/object_${i + 1}.model"
                // the meshes of the further parts, numbered after those of all objects
                val partIds = cube.parts.indices.map { k -> 1000 + 10 * i + k }
                val partMeshes = partIds.withIndex().joinToString("") { (k, id) ->
                    """  <object id="$id" p:UUID="0002${k}00$i-81cb-4c03-9d28-80fed5dfa1dc" type="model">
   <mesh>
${cubeMesh(cube.size)}   </mesh>
  </object>
"""
                }
                entry(
                    path.drop(1),
                    """<?xml version="1.0" encoding="UTF-8"?>
<model unit="millimeter" xml:lang="en-US" $NAMESPACES>
 <metadata name="BambuStudio:3mfVersion">1</metadata>
 <resources>
  <object id="$meshId" p:UUID="0001000$i-81cb-4c03-9d28-80fed5dfa1dc" type="model">
   <mesh>
${cubeMesh(cube.size)}   </mesh>
  </object>
$partMeshes </resources>
 <build/>
</model>
""",
                )
                relations.append(" <Relationship Target=\"$path\" Id=\"rel-${i + 1}\" Type=\"$RELATIONSHIP\"/>\n")
                val partComponents = cube.parts.zip(partIds).withIndex().joinToString("") { (k, pair) ->
                    val (part, id) = pair
                    "    <component p:path=\"$path\" objectid=\"$id\" p:UUID=\"0002${k}00$i-b206-40ff-9872-83e8017abed1\" " +
                        "transform=\"1 0 0 0 1 0 0 0 1 ${part.dx} ${part.dy} 0\"/>\n"
                }
                objects.append(
                    """  <object id="$objectId" p:UUID="0000000${i + 1}-61cb-4c03-9d28-80fed5dfa1dc" type="model">
   <components>
    <component p:path="$path" objectid="$meshId" p:UUID="0001000$i-b206-40ff-9872-83e8017abed1" transform="1 0 0 0 1 0 0 0 1 0 0 0"/>
$partComponents   </components>
  </object>
"""
                )
                build.append(
                    "  <item objectid=\"$objectId\" p:UUID=\"0000000${i + 2}-b1ec-4553-aec9-835e5b724bb4\" " +
                        "transform=\"${turn(cube.rotation)} ${cube.x} ${cube.y} ${cube.size / 2}\" printable=\"1\"/>\n"
                )
                for ((k, copy) in cube.copies.withIndex())
                    build.append(
                        "  <item objectid=\"$objectId\" p:UUID=\"00${i + 1}0000${k + 1}-b1ec-4553-aec9-835e5b724bb4\" " +
                            "transform=\"${turn(cube.rotation)} ${copy.x} ${copy.y} ${cube.size / 2}\" printable=\"1\"/>\n"
                    )
                if (cube.ranges.isNotEmpty()) {
                    // numbered like the objects of the model, from 1
                    ranges.append(" <object id=\"${i + 1}\">\n")
                    for (range in cube.ranges) {
                        val options = buildMap {
                            range.layerHeight?.let { put("layer_height", it.toString()) }
                            if (range.filament > 0) put("extruder", range.filament.toString())
                            putAll(range.options)
                        }
                        ranges.append(
                            "  <range min_z=\"${range.minZ}\" max_z=\"${range.maxZ}\">\n" +
                                options.entries.joinToString("") { (key, value) -> "   <option opt_key=\"$key\">$value</option>\n" } +
                                "  </range>\n"
                        )
                    }
                    ranges.append(" </object>\n")
                }
                val own = cube.settings.entries.joinToString("") { (key, value) -> "    <metadata key=\"$key\" value=\"$value\"/>\n" }
                settings.append(
                    """  <object id="$objectId">
    <metadata key="name" value="${cube.name}"/>
    <metadata key="extruder" value="${cube.filament}"/>
$own    <part id="$meshId" subtype="normal_part">
      <metadata key="name" value="${cube.name}"/>
      <metadata key="matrix" value="1 0 0 0 0 1 0 0 0 0 1 0 0 0 0 1"/>
    </part>
${partIds.withIndex().joinToString("") { (k, id) ->
                        """    <part id="$id" subtype="normal_part">
      <metadata key="name" value="${cube.name} ${k + 2}"/>
      <metadata key="matrix" value="1 0 0 ${cube.parts[k].dx} 0 1 0 ${cube.parts[k].dy} 0 0 1 0 0 0 0 1"/>
    </part>
"""
                    }}  </object>
"""
                )
            }
            for ((p, name) in plateNames.withIndex()) {
                // the first copy of every cube on the plate (Bambu Studio lists one copy of an object per plate)
                val instances = cubes.withIndex().mapNotNull { (i, cube) ->
                    val copy = (listOf(cube.plate) + cube.copies.map { it.plate }).indexOf(p + 1)
                    if (copy < 0) null else Triple(i, copy, if (copy == 0) 100 + i else 1000 + 10 * i + copy)
                }.joinToString("") { (i, copy, identify) ->
                    """    <model_instance>
      <metadata key="object_id" value="${2 * i + 2}"/>
      <metadata key="instance_id" value="$copy"/>
      <metadata key="identify_id" value="$identify"/>
    </model_instance>
"""
                }
                val own = plateSettings.getOrElse(p) { emptyMap() }.entries.joinToString("") { (key, value) ->
                    "    <metadata key=\"$key\" value=\"$value\"/>\n"
                }
                plates.append(
                    """  <plate>
    <metadata key="plater_id" value="${p + 1}"/>
    <metadata key="plater_name" value="$name"/>
    <metadata key="locked" value="false"/>
$own$instances  </plate>
"""
                )
            }
            entry(
                "3D/3dmodel.model",
                """<?xml version="1.0" encoding="UTF-8"?>
<model unit="millimeter" xml:lang="en-US" $NAMESPACES>
 <metadata name="Application">BambuStudio-02.09.02.65</metadata>
 <metadata name="BambuStudio:3mfVersion">1</metadata>
 <resources>
$objects </resources>
 <build p:UUID="2c7c17d8-22b5-4d84-8835-1976022ea369">
$build </build>
</model>
""",
            )
            entry(
                "3D/_rels/3dmodel.model.rels",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                    "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">\n$relations</Relationships>\n",
            )
            entry("Metadata/model_settings.config", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<config>\n$settings$plates</config>\n")
            entry("Metadata/project_settings.config", projectSettings)
            if (ranges.isNotEmpty())
                entry("Metadata/layer_config_ranges.xml", "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<objects>\n$ranges</objects>\n")
            if (layerChanges.isNotEmpty())
                entry(
                    "Metadata/custom_gcode_per_layer.xml",
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<custom_gcodes_per_layer>\n$layerChanges</custom_gcodes_per_layer>\n",
                )
        }
    }

    /** The rotation part of the transformation of a build item: turned by [degrees] about the vertical axis. */
    private fun turn(degrees: Double): String {
        if (degrees == 0.0) return "1 0 0 0 1 0 0 0 1"
        val a = Math.toRadians(degrees)
        val c = Math.cos(a)
        val s = Math.sin(a)
        return "$c $s 0 ${-s} $c 0 0 0 1"
    }

    /** Vertices and triangles of a cube around the origin, as the elements of a 3MF mesh. */
    private fun cubeMesh(size: Double): String {
        val h = size / 2
        val vertices = listOf(
            Triple(-h, -h, -h), Triple(h, -h, -h), Triple(h, h, -h), Triple(-h, h, -h),
            Triple(-h, -h, h), Triple(h, -h, h), Triple(h, h, h), Triple(-h, h, h),
        )
        val triangles = listOf(
            Triple(0, 2, 1), Triple(0, 3, 2), Triple(4, 5, 6), Triple(4, 6, 7), Triple(0, 1, 5), Triple(0, 5, 4),
            Triple(1, 2, 6), Triple(1, 6, 5), Triple(2, 3, 7), Triple(2, 7, 6), Triple(3, 0, 4), Triple(3, 4, 7),
        )
        return buildString {
            append("    <vertices>\n")
            for ((x, y, z) in vertices) append("     <vertex x=\"$x\" y=\"$y\" z=\"$z\"/>\n")
            append("    </vertices>\n    <triangles>\n")
            for ((a, b, c) in triangles) append("     <triangle v1=\"$a\" v2=\"$b\" v3=\"$c\"/>\n")
            append("    </triangles>\n")
        }
    }
}
