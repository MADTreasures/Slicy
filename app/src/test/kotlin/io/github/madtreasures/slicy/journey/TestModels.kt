package io.github.madtreasures.slicy.journey

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object TestModels {
    private fun corners(s: Float) = arrayOf(
        floatArrayOf(0f, 0f, 0f), floatArrayOf(s, 0f, 0f), floatArrayOf(s, s, 0f), floatArrayOf(0f, s, 0f),
        floatArrayOf(0f, 0f, s), floatArrayOf(s, 0f, s), floatArrayOf(s, s, s), floatArrayOf(0f, s, s),
    )

    // two triangles per side, counter-clockwise when seen from outside
    private val triangles = arrayOf(
        intArrayOf(0, 2, 1), intArrayOf(0, 3, 2), intArrayOf(4, 5, 6), intArrayOf(4, 6, 7),
        intArrayOf(0, 1, 5), intArrayOf(0, 5, 4), intArrayOf(1, 2, 6), intArrayOf(1, 6, 5),
        intArrayOf(2, 3, 7), intArrayOf(2, 7, 6), intArrayOf(3, 0, 4), intArrayOf(3, 4, 7),
    )

    /** Writes a cube with the given edge length (mm) as a binary STL file. */
    fun cube(file: File, size: Float) {
        val corners = corners(size)
        val buffer = ByteBuffer.allocate(84 + triangles.size * 50).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(ByteArray(80))
        buffer.putInt(triangles.size)
        for (triangle in triangles) {
            repeat(3) { buffer.putFloat(0f) } // the normal: readers work it out themselves
            for (corner in triangle) for (value in corners[corner]) buffer.putFloat(value)
            buffer.putShort(0)
        }
        file.writeBytes(buffer.array())
    }

    /** Writes the cube as a 3MF file of the plain kind that CAD programs export: geometry, nothing else. */
    fun cube3mf(file: File, size: Float, name: String = "Teil") {
        val model = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<model unit=\"millimeter\" xml:lang=\"en-US\" xmlns=\"http://schemas.microsoft.com/3dmanufacturing/core/2015/02\">\n")
            append(" <resources>\n  <object id=\"1\" type=\"model\" name=\"$name\">\n   <mesh>\n    <vertices>\n")
            for (c in corners(size)) append("     <vertex x=\"${c[0]}\" y=\"${c[1]}\" z=\"${c[2]}\"/>\n")
            append("    </vertices>\n    <triangles>\n")
            for (t in triangles) append("     <triangle v1=\"${t[0]}\" v2=\"${t[1]}\" v3=\"${t[2]}\"/>\n")
            append("    </triangles>\n   </mesh>\n  </object>\n </resources>\n")
            append(" <build>\n  <item objectid=\"1\"/>\n </build>\n</model>\n")
        }
        val types = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">\n" +
            " <Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>\n" +
            " <Default Extension=\"model\" ContentType=\"application/vnd.ms-package.3dmanufacturing-3dmodel+xml\"/>\n</Types>\n"
        val relations = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">\n" +
            " <Relationship Target=\"/3D/3dmodel.model\" Id=\"rel0\" Type=\"http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel\"/>\n" +
            "</Relationships>\n"
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, content) in listOf("[Content_Types].xml" to types, "_rels/.rels" to relations, "3D/3dmodel.model" to model)) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }
}
