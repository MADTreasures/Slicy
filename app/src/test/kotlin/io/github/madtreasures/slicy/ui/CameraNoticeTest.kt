package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.printerlink.CameraKind
import io.github.madtreasures.slicy.printerlink.CertificateInfo
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.camera.CameraCodec
import io.github.madtreasures.slicy.printerlink.camera.CameraState
import io.github.madtreasures.slicy.printerlink.camera.UnreachableCause
import io.github.madtreasures.slicy.printerlink.camera.UnsupportedCause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal val cameraCertificate = CertificateInfo("ab".repeat(32), "0948AB000000001", "CN=unknown", 0L)
internal val cameraVideo = CameraState.Streaming(CameraKind.RTSPS, CameraCodec.H265, 1920, 1080)
internal val cameraNotices = listOf(
    CameraState.Connecting(CameraKind.JPEG_STREAM) to CameraNotice.CONNECTING,
    CameraState.NoCamera to CameraNotice.ABSENT,
    CameraState.DisabledOnPrinter to CameraNotice.DISABLED,
    CameraState.WrongAccessCode to CameraNotice.ACCESS_CODE,
    CameraState.Refused to CameraNotice.REFUSED,
    CameraState.CertificateProblem(LinkProblem.CERTIFICATE_UNKNOWN, cameraCertificate) to CameraNotice.CERT_UNKNOWN,
    CameraState.CertificateProblem(LinkProblem.CERTIFICATE_CHANGED, cameraCertificate) to CameraNotice.CERT_CHANGED,
    CameraState.CertificateProblem(LinkProblem.SERIAL_MISMATCH, cameraCertificate) to CameraNotice.SERIAL_MISMATCH,
    CameraState.Unreachable(UnreachableCause.NO_ANSWER) to CameraNotice.UNREACHABLE,
    CameraState.Unsupported(UnsupportedCause.CODEC) to CameraNotice.UNSUPPORTED,
    CameraState.NotLocal to CameraNotice.NOT_LOCAL,
    CameraState.Closed to CameraNotice.STOPPED,
)

class CameraNoticeTest {
    @Test
    fun aPreviousImageOrDecoderErrorCannotHideAConnectionProblem() {
        assertEquals(CameraNotice.entries.toSet() - CameraNotice.DECODER, cameraNotices.map { it.second }.toSet())
        for ((state, notice) in cameraNotices) {
            assertEquals(notice, cameraNotice(state, ready = false, failed = false))
            assertEquals(notice, cameraNotice(state, ready = true, failed = false))
            assertEquals(notice, cameraNotice(state, ready = true, failed = true))
        }
        for (cause in UnreachableCause.entries) {
            assertEquals(CameraNotice.UNREACHABLE, cameraNotice(CameraState.Unreachable(cause), false, false))
        }
        for (cause in UnsupportedCause.entries) {
            assertEquals(CameraNotice.UNSUPPORTED, cameraNotice(CameraState.Unsupported(cause), false, false))
        }
    }

    @Test
    fun onlyDecodedImagesCanBeLive() {
        for (codec in CameraCodec.entries) {
            val kind = if (codec == CameraCodec.JPEG) CameraKind.JPEG_STREAM else CameraKind.RTSPS
            val stream = CameraState.Streaming(kind, codec, 0, 0)
            assertEquals(CameraNotice.CONNECTING, cameraNotice(stream, ready = false, failed = false))
            assertEquals(CameraNotice.DECODER, cameraNotice(stream, ready = false, failed = true))
            assertEquals(CameraNotice.DECODER, cameraNotice(stream, ready = true, failed = true))
            assertNull(cameraNotice(stream, ready = true, failed = false))
        }
    }
}
