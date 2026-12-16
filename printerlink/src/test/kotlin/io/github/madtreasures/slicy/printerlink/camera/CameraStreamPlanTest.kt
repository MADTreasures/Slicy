package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.CameraInfo
import io.github.madtreasures.slicy.printerlink.CameraKind
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which stream a [CameraStream] chooses; nothing is started or contacted here. */
class CameraStreamPlanTest {
    private val listener = object : CameraListener {}

    private fun plan(camera: CameraInfo?, ip: String = "192.168.1.20", model: String = "", serial: String = "") =
        CameraStream(PrinterEndpoint(ip, serial, "12345678", model = model), listener).plan(camera)

    // never port 6000 for an RTSP printer: there it can be a file transfer service
    private val rtsps = listOf(CameraKind.RTSPS)
    private val jpeg = listOf(CameraKind.JPEG_STREAM, CameraKind.RTSPS)
    private val defaultPath = "/streaming/live/1"

    @Test
    fun theStatusComesFirst() {
        assertEquals(CameraStream.Plan.Connect(rtsps, defaultPath), plan(CameraInfo(present = true, kind = CameraKind.RTSPS), model = "C11"))
        assertEquals(CameraStream.Plan.Connect(jpeg, defaultPath), plan(CameraInfo(present = true, kind = CameraKind.JPEG_STREAM), model = "BL-P001"))
        assertEquals(CameraStream.Plan.Blocked(CameraState.NoCamera), plan(CameraInfo(present = true, kind = CameraKind.NONE)))
        assertEquals(
            CameraStream.Plan.Blocked(CameraState.Unsupported(UnsupportedCause.PLAIN_RTSP)),
            plan(CameraInfo(present = true, kind = CameraKind.RTSP, rtspUrl = "rtsp://192.168.1.20/streaming/live/1")),
        )
        // "ipcam_dev" other than "1", and live view switched off on the printer
        assertEquals(CameraStream.Plan.Blocked(CameraState.NoCamera), plan(CameraInfo(present = false, kind = CameraKind.RTSPS)))
        assertEquals(
            CameraStream.Plan.Blocked(CameraState.DisabledOnPrinter),
            plan(CameraInfo(present = true, kind = CameraKind.RTSPS, rtspUrl = "disable", liveViewDisabled = true)),
        )
    }

    @Test
    fun withoutAStatusTheModelDecides() {
        assertEquals(CameraStream.Plan.Connect(jpeg, defaultPath), plan(null, model = "C11")) // P1P
        assertEquals(CameraStream.Plan.Connect(rtsps, defaultPath), plan(null, model = "BL-P001")) // X1C
        assertEquals(CameraStream.Plan.Connect(rtsps, defaultPath), plan(CameraInfo(), model = "BL-P001"))
        // by the serial number (X1C: 00M)
        assertEquals(CameraStream.Plan.Connect(rtsps, defaultPath), plan(null, serial = "00M00A000000000"))
        // H2D, P2S and X2D: their port 6000 can be a file transfer service
        for (model in listOf("O1D", "N7", "N6")) assertEquals(model, CameraStream.Plan.Connect(rtsps, defaultPath), plan(null, model = model))
        // nothing known: the JPEG stream first, RTSP after it
        assertEquals(CameraStream.Plan.Connect(jpeg, defaultPath), plan(null))
    }

    @Test
    fun onlyThePathOfAnAddressOfTheConfiguredPrinterIsTaken() {
        fun path(url: String) = (plan(CameraInfo(present = true, kind = CameraKind.RTSPS, rtspUrl = url)) as CameraStream.Plan.Connect).path
        assertEquals("/streaming/live/2", path("rtsps://192.168.1.20:322/streaming/live/2"))
        assertEquals("/streaming/live/2", path("rtsps://192.168.1.20/streaming/live/2"))
        for (other in listOf(
            "rtsps://192.168.1.21:322/streaming/live/2",
            "rtsps://203.0.113.9:322/streaming/live/2",
            "rtsps://printer.local:322/streaming/live/2",
            "rtsps://127.0.0.1:322/streaming/live/2",
            "rtsps://bblp:x@10.0.0.1:322/streaming/live/2",
            "rtsps://192.168.1.20:322/a b",
            "",
        )) {
            assertEquals(other, defaultPath, path(other))
        }
    }

    @Test
    fun anAddressOutsideTheLocalNetworkIsBlockedBeforeAnything() {
        for (ip in listOf("203.0.113.5", "8.8.8.8", "printer.local", "", "fd00::1", "192.168.1.300")) {
            assertEquals(ip, CameraStream.Plan.Blocked(CameraState.NotLocal), plan(CameraInfo(present = true, kind = CameraKind.RTSPS), ip = ip))
        }
    }

    @Test
    fun theStateTextsNameNoSecret() {
        val stream = CameraStream(PrinterEndpoint("192.168.1.20", "SERIAL", "SeCrEt12"), listener)
        assertFalse(stream.toString().contains("SeCrEt12"))
        assertFalse(stream.endpoint.toString().contains("SeCrEt12"))
        assertTrue(stream.endpoint.toString().contains("accessCode=****"))
        stream.close()
    }
}
