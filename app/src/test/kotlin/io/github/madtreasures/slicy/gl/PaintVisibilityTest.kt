package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.core.ObjectMesh
import io.github.madtreasures.slicy.core.PaintSurface
import io.github.madtreasures.slicy.core.Painting
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.MeshData
import io.github.madtreasures.slicy.engine.PaintSessionInfo
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaintVisibilityTest {
    private val meshes = List(2) { index -> ObjectMesh(index.toLong(), MeshData(FloatArray(9), intArrayOf(0, 1, 2), intArrayOf(0, 3, 1))) }
    private val painting = Painting(
        session = PaintSessionInfo.parse("""{"object":1,"kind":"support"}""")!!,
        instanceIndex = 1,
        brush = Brush(PaintTool.CIRCLE, 1.0, 1),
        surface = PaintSurface(),
    )

    @Test
    fun onlyTheCopyThatReceivesStrokesIsShownUntilLeavingPaintMode() {
        val scene = Scene.parse(
            """
            {"plates":[{"index":0}],"wipe_tower":{"width":16,"depth":8,"height":10},
             "objects":[{"index":0,"instances":[{"index":0}]},{"index":1,"instances":[{"index":0},{"index":1}]}]}
            """.trimIndent(),
        )
        val active = RenderInput(scene, meshes, paint = painting)
        assertTrue(active.visibleCopies[0].isEmpty())
        assertEquals(1, active.visibleCopies[1].single().index)
        assertEquals(listOf(meshes[1]), active.visibleMeshes)
        assertNull(active.visibleTower)
        val normal = RenderInput(scene, meshes)
        assertEquals(listOf(1, 2), normal.visibleCopies.map { it.size })
        assertEquals(meshes, normal.visibleMeshes)
        assertNotNull(normal.visibleTower)
    }

    @Test
    fun copyNumbersStayGlobalAndNoOtherPlateIsShown() {
        val scene = Scene.parse(
            """
            {"plates":[{"index":0},{"index":1}],"current_plate":1,
             "objects":[{"index":0,"instances":[{"index":0,"plate":1}]},
                        {"index":1,"instances":[{"index":0,"plate":0},{"index":1,"plate":1},{"index":2,"plate":1}]}]}
            """.trimIndent(),
        )
        val active = RenderInput(scene, meshes, paint = painting)
        assertTrue(active.visibleCopies[0].isEmpty())
        assertEquals(1, active.visibleCopies[1].single().index)
        val hidden = RenderInput(scene, meshes, paint = painting.copy(instanceIndex = 0))
        assertTrue(hidden.visibleMeshes.isEmpty())
        assertTrue(hidden.visibleCopies.all { it.isEmpty() })
        val normal = RenderInput(scene, meshes)
        assertEquals(listOf(1, 2), normal.visibleCopies[1].map { it.index })
    }
}
