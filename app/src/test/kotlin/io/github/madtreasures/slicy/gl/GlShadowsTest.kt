package io.github.madtreasures.slicy.gl

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.TreeSet
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Implementation

/**
 * The rig only draws what reaches it: an OpenGL function of Android without a stand-in in
 * [RigGles20] or [RigGles30] would do nothing in the tests and nobody would notice. So the
 * compiled classes of the 3D views are read here, and every function they call has to have one.
 */
class GlShadowsTest {
    private class Call(val owner: String, val name: String, val descriptor: String) {
        override fun toString() = "${owner.substringAfterLast('/')}.$name$descriptor"
    }

    /** The methods that a compiled class calls, from its table of constants. */
    private fun calls(bytes: ByteArray): List<Call> {
        val data = DataInputStream(ByteArrayInputStream(bytes))
        check(data.readInt() == 0xCAFEBABE.toInt()) { "not a class file" }
        data.readUnsignedShort()
        data.readUnsignedShort()
        val count = data.readUnsignedShort()
        val texts = arrayOfNulls<String>(count)
        val classNames = IntArray(count)
        val namesAndTypes = arrayOfNulls<IntArray>(count)
        val methods = ArrayList<IntArray>()
        var i = 1
        while (i < count) {
            when (val tag = data.readUnsignedByte()) {
                1 -> texts[i] = data.readUTF()
                3, 4 -> data.skipBytes(4)
                5, 6 -> {
                    // long and double take two places
                    data.skipBytes(8)
                    i++
                }
                7 -> classNames[i] = data.readUnsignedShort()
                8, 16, 19, 20 -> data.skipBytes(2)
                9 -> data.skipBytes(4)
                10, 11 -> methods.add(intArrayOf(data.readUnsignedShort(), data.readUnsignedShort()))
                12 -> namesAndTypes[i] = intArrayOf(data.readUnsignedShort(), data.readUnsignedShort())
                15 -> data.skipBytes(3)
                17, 18 -> data.skipBytes(4)
                else -> throw IllegalStateException("unknown constant $tag")
            }
            i++
        }
        return methods.map { (owner, nameAndType) ->
            val pair = namesAndTypes[nameAndType]!!
            Call(texts[classNames[owner]]!!, texts[pair[0]]!!, texts[pair[1]]!!)
        }
    }

    /** The compiled classes of the package of the 3D views (the app's, not the tests'). */
    private fun classesOfTheViews(): Map<String, ByteArray> {
        val folder = "io/github/madtreasures/slicy/gl/"
        val source = checkNotNull(PlateRenderer::class.java.protectionDomain?.codeSource) {
            "Cannot locate the compiled OpenGL views"
        }
        val location = File(source.location.toURI())
        val found = HashMap<String, ByteArray>()
        if (location.isDirectory) {
            File(location, folder).listFiles().orEmpty().filter { it.name.endsWith(".class") }.forEach { found[it.name] = it.readBytes() }
        } else {
            ZipFile(location).use { zip ->
                for (entry in zip.entries()) {
                    if (entry.name.startsWith(folder) && entry.name.endsWith(".class") && !entry.name.substring(folder.length).contains('/')) {
                        found[entry.name.substring(folder.length)] = zip.getInputStream(entry).readBytes()
                    }
                }
            }
        }
        return found
    }

    private fun descriptor(type: Class<*>): String = when {
        type == Void.TYPE -> "V"
        type == Int::class.javaPrimitiveType -> "I"
        type == Float::class.javaPrimitiveType -> "F"
        type == Boolean::class.javaPrimitiveType -> "Z"
        type == Long::class.javaPrimitiveType -> "J"
        type == Short::class.javaPrimitiveType -> "S"
        type == Byte::class.javaPrimitiveType -> "B"
        type == Char::class.javaPrimitiveType -> "C"
        type == Double::class.javaPrimitiveType -> "D"
        type.isArray -> "[" + descriptor(checkNotNull(type.componentType))
        else -> "L" + type.name.replace('.', '/') + ";"
    }

    private fun signature(method: Method): String = method.name + method.parameterTypes.joinToString("", "(", ")") { descriptor(it) } + descriptor(method.returnType)

    private fun standIns(shadow: Class<*>): Set<String> = shadow.declaredMethods
        .filter { Modifier.isStatic(it.modifiers) && Modifier.isPublic(it.modifiers) && it.isAnnotationPresent(Implementation::class.java) }
        .map { signature(it) }.toSet()

    @Test
    fun everyOpenGlFunctionThatTheViewsCallReachesTheRig() {
        val classes = classesOfTheViews()
        for (name in listOf("PlateRenderer.class", "JobRenderer.class", "Stage.class", "Program.class", "LineSet.class", "Body.class", "PathSet.class", "Gl.class")) {
            assertTrue("$name was not read", classes.containsKey(name))
        }
        // by the class that declares a function: what stands in for it
        val shadows = mapOf(
            Class.forName("android.opengl.GLES20") to standIns(RigGles20::class.java),
            Class.forName("android.opengl.GLES30") to standIns(RigGles30::class.java),
        )
        val used = TreeSet<String>()
        val missing = TreeSet<String>()
        for ((file, bytes) in classes) {
            for (call in calls(bytes)) {
                if (!call.owner.startsWith("android/opengl/") || call.owner.startsWith("android/opengl/GLSurfaceView")) continue
                used.add(call.toString())
                // GLES30 inherits the functions of GLES20: the stand-in belongs to the class that declares the function
                val declaring = shadows.keys.firstOrNull { type ->
                    type.name.replace('.', '/').let { it == call.owner || call.owner == "android/opengl/GLES30" } &&
                        type.declaredMethods.any { signature(it) == call.name + call.descriptor }
                }
                if (declaring == null || call.name + call.descriptor !in shadows.getValue(declaring)) missing.add("$call (in $file)")
            }
        }
        assertTrue("only ${used.size} functions were found: $used", used.size >= 45)
        for (expected in listOf("glDrawArraysInstanced", "glVertexAttribDivisor", "glStencilFunc", "glBindVertexArray", "glUniformMatrix4fv", "glLineWidth")) {
            assertTrue("$expected is called by the views and was not found", used.any { it.contains(".$expected(") })
        }
        assertEquals("OpenGL functions without a stand-in in GlShadows.kt", emptyList<String>(), missing.toList())
    }

    @Test
    fun theStandInsHaveTheSignaturesOfAndroid() {
        // a stand-in that Android has no function for is never called: a misspelt name or a wrong parameter
        for ((android, shadow) in listOf("android.opengl.GLES20" to RigGles20::class.java, "android.opengl.GLES30" to RigGles30::class.java)) {
            val real = Class.forName(android).declaredMethods.filter { Modifier.isStatic(it.modifiers) }.map { signature(it) }.toSet()
            val strange = standIns(shadow).filter { it !in real }
            assertEquals("stand-ins of $android without a function of Android", emptyList<String>(), strange)
            assertTrue(standIns(shadow).size >= 10)
        }
    }
}
