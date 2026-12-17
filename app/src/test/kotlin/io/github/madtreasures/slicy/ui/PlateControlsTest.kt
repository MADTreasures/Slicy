package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateControlsTest {
    @Test
    fun marksDistinguishEmptyLoadedSlicedAndBothKindsOfProblem() {
        val scene = Scene.parse(
            """{"current_plate":0,"objects":[{"instances":[{"plate":1}]}],"plates":[
                {"index":0,"instances":0,"slice_error":{"code":"empty_plate"}},
                {"index":1,"instances":1},
                {"index":2,"instances":1,"sliced":true,"summary":{"printable":true,"warnings":["warning"]}},
                {"index":3,"instances":1,"all_inside":false,"slice_error":{"code":"outside_plate"}},
                {"index":4,"instances":1,"slice_error":{"code":"validation"}},
                {"index":5,"instances":1,"sliced":true,"summary":{"printable":false}}
            ]}""",
        )
        assertEquals(
            listOf(PlateMark.EMPTY, PlateMark.LOADED, PlateMark.SLICED, PlateMark.OUTSIDE, PlateMark.FAILED, PlateMark.FAILED),
            scene.plates.map { it.mark },
        )
        assertFalse(scene.isEmpty)
        assertTrue(scene.currentIsEmpty)
    }

    @Test
    fun aSceneWithoutPlateMetadataStillShowsItsObjects() {
        assertTrue(Scene.EMPTY.currentIsEmpty)
        assertFalse(Scene.parse("""{"objects":[{"instances":[{"index":0}]}]}""").currentIsEmpty)
    }

    @Test
    fun targetsDependOnWhichCopiesWillMove() {
        val obj = Scene.parse(
            """{"current_plate":2,"objects":[{"instances":[{"index":0,"plate":1},{"index":1,"plate":2}]}]}""",
        ).objects.single()
        assertFalse(obj.canMoveTo(target = 2, instance = 1))
        assertTrue(obj.canMoveTo(target = 1, instance = 1))
        assertTrue(obj.canMoveTo(target = 2, instance = EngineSession.ALL_COPIES))
        assertTrue(obj.canMoveTo(target = 0, instance = EngineSession.ALL_COPIES))
        assertFalse(obj.canMoveTo(target = 0, instance = 99))
    }
}
