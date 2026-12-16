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
     * A project for the H2D with two plates: "first" with a cube of 20 mm printed with filament 1 (PLA, right nozzle),
     * "second" with a cube of 30 mm printed with filament 2 (PETG, left nozzle). The process is the one with 0.16 mm
     * layers, with the infill changed to 30 %.
     */
    fun twoPlates(target: File) {
        val sizes = listOf(20.0, 30.0)
        // Bambu Studio lays the plates out in a row, a fifth of their width apart
        val origins = listOf(0.0, PLATE_WIDTH * 1.2)
        val objects = StringBuilder()
        val build = StringBuilder()
        val settings = StringBuilder()
        val plates = StringBuilder()
        val relations = StringBuilder()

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
            for ((i, size) in sizes.withIndex()) {
                val meshId = 2 * i + 1
                val objectId = 2 * i + 2
                val path = "/3D/Objects/object_${i + 1}.model"
                entry(
                    path.drop(1),
                    """<?xml version="1.0" encoding="UTF-8"?>
<model unit="millimeter" xml:lang="en-US" $NAMESPACES>
 <metadata name="BambuStudio:3mfVersion">1</metadata>
 <resources>
  <object id="$meshId" p:UUID="0001000$i-81cb-4c03-9d28-80fed5dfa1dc" type="model">
   <mesh>
${cubeMesh(size)}   </mesh>
  </object>
 </resources>
 <build/>
</model>
""",
                )
                relations.append(" <Relationship Target=\"$path\" Id=\"rel-${i + 1}\" Type=\"$RELATIONSHIP\"/>\n")
                objects.append(
                    """  <object id="$objectId" p:UUID="0000000${i + 1}-61cb-4c03-9d28-80fed5dfa1dc" type="model">
   <components>
    <component p:path="$path" objectid="$meshId" p:UUID="0001000$i-b206-40ff-9872-83e8017abed1" transform="1 0 0 0 1 0 0 0 1 0 0 0"/>
   </components>
  </object>
"""
                )
                // in the middle of its plate, standing on it
                val x = origins[i] + PLATE_WIDTH / 2
                val y = PLATE_DEPTH / 2
                build.append(
                    "  <item objectid=\"$objectId\" p:UUID=\"0000000${i + 2}-b1ec-4553-aec9-835e5b724bb4\" " +
                        "transform=\"1 0 0 0 1 0 0 0 1 $x $y ${size / 2}\" printable=\"1\"/>\n"
                )
                settings.append(
                    """  <object id="$objectId">
    <metadata key="name" value="cube${size.toInt()}"/>
    <metadata key="extruder" value="${i + 1}"/>
    <part id="$meshId" subtype="normal_part">
      <metadata key="name" value="cube${size.toInt()}"/>
      <metadata key="matrix" value="1 0 0 0 0 1 0 0 0 0 1 0 0 0 0 1"/>
    </part>
  </object>
"""
                )
                plates.append(
                    """  <plate>
    <metadata key="plater_id" value="${i + 1}"/>
    <metadata key="plater_name" value="${if (i == 0) "first" else "second"}"/>
    <metadata key="locked" value="false"/>
    <model_instance>
      <metadata key="object_id" value="$objectId"/>
      <metadata key="instance_id" value="0"/>
      <metadata key="identify_id" value="${100 + i}"/>
    </model_instance>
  </plate>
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
            entry(
                "Metadata/project_settings.config",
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
""",
            )
        }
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
