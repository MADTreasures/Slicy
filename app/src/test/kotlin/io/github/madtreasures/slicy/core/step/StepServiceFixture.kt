package io.github.madtreasures.slicy.core.step

import android.app.Application
import android.content.Intent
import android.os.IBinder
import android.os.Looper
import android.os.Process
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowProcess

/** Robolectric has a single process. Bind only the STEP intent to this service's actual Messenger. */
internal object StepServiceFixture {
    fun bind(application: Application): AutoCloseable {
        val intent = Intent(application, StepService::class.java)
        val controller = Robolectric.buildService(StepService::class.java, intent).create()
        val uid = Process.myUid()
        val binder = try {
            // Android checks isIsolated() from the process UID. Limit the change to onBind.
            ShadowProcess.setIsolatedUid()
            check(Process.isIsolated())
            checkNotNull(controller.get().onBind(intent))
        } finally {
            ShadowProcess.setUid(uid)
        }
        route(application, binder)
        return AutoCloseable { controller.destroy() }
    }

    fun route(application: Application, binder: IBinder) {
        val intent = Intent(application, StepService::class.java)
        shadowOf(application).setComponentNameAndServiceForBindServiceForIntent(intent, checkNotNull(intent.component), binder)
    }

    fun samples(): File {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val path = System.getProperty("slicy.stepSamples")
        assumeTrue("needs -PslicyStepSamples", !path.isNullOrBlank())
        return File(checkNotNull(path))
    }

    /** Messenger runs on Robolectric's paused looper, the converter and IPC deadlines use real threads. */
    fun await(description: String, seconds: Long = 10, ready: () -> Boolean) {
        val start = System.nanoTime()
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ready()) return
            check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(seconds)) { "Timed out waiting for $description" }
            Thread.sleep(2)
        }
    }

    /** Same valid assembly as E4's StepImportTest.cancelDuringTessellationReturnsWithinTwoSeconds. */
    fun largeAssembly(samples: File, target: File): File {
        val source = File(samples, "assembly-colors.step").readText()
        val ids = (0 until 1024).map { 300 + 7 * it }
        val placements = ids.joinToString(",") { "#$it" }
        val copies = buildString {
            ids.forEachIndexed { i, id ->
                appendLine("#$id = AXIS2_PLACEMENT_3D('',#${id + 1},#21,#22);")
                appendLine("#${id + 1} = CARTESIAN_POINT('',(${i % 32 * 10 + 50}.,${i / 32 * 10}.,5.));")
                appendLine("#${id + 2} = CONTEXT_DEPENDENT_SHAPE_REPRESENTATION(#${id + 3},#${id + 5});")
                appendLine("#${id + 3} = ( REPRESENTATION_RELATIONSHIP('','',#198,#10)")
                appendLine("REPRESENTATION_RELATIONSHIP_WITH_TRANSFORMATION(#${id + 4}) SHAPE_REPRESENTATION_RELATIONSHIP() );")
                appendLine("#${id + 4} = ITEM_DEFINED_TRANSFORMATION('','',#11,#$id);")
                appendLine("#${id + 5} = PRODUCT_DEFINITION_SHAPE('Placement','',#${id + 6});")
                appendLine("#${id + 6} = NEXT_ASSEMBLY_USAGE_OCCURRENCE('$id','pin$id','',#5,#259,$);")
            }
        }
        target.writeText(source.replace("#15,#19)", "#15,#19,$placements)").replace("#269 =", copies + "#269 ="))
        return target
    }
}
