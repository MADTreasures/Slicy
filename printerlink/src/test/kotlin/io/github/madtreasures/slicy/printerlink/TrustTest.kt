package io.github.madtreasures.slicy.printerlink

import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TrustTest {
    private val ca = TestData.certificate("test_ca.pem")
    private val printer = TestData.certificate("test_printer.pem")
    private val other = TestData.certificate("test_other.pem")
    private val selfSigned = TestData.certificate("test_selfsigned.pem")
    private val expired = TestData.certificate("test_expired.pem")

    private fun refused(manager: PrinterTrustManager, certificate: X509Certificate, expected: TrustFailure) {
        try {
            manager.checkServerTrusted(arrayOf(certificate), "ECDHE_RSA")
            fail("The certificate must be refused")
        } catch (e: PrinterCertificateException) {
            assertEquals(expected, e.failure)
            assertEquals(expected, manager.lastFailure)
            assertSame(certificate, manager.lastCertificate)
        }
    }

    @Test
    fun bundledAuthorities() {
        val names = BblCa.certificates.map { PrinterTrustManager.commonName(it) }
        assertEquals(9, names.size)
        assertTrue(names.toString(), names.contains("BBL CA"))
        assertTrue(names.all { it.startsWith("BBL ") })
    }

    @Test
    fun certificateOfTheExpectedPrinterIsAccepted() {
        val manager = PrinterTrustManager(TestData.SERIAL, null, listOf(ca))
        manager.checkServerTrusted(arrayOf(printer), "ECDHE_RSA")
        assertNull(manager.lastFailure)
        assertSame(printer, manager.lastCertificate)
        // the printer may send the authority's certificate along
        manager.checkServerTrusted(arrayOf(printer, ca), "ECDHE_RSA")
        // without an expected serial number any printer of the authority is accepted
        PrinterTrustManager(null, null, listOf(ca)).checkServerTrusted(arrayOf(other), "ECDHE_RSA")
    }

    @Test
    fun certificateOfAnotherPrinterIsRefused() {
        refused(PrinterTrustManager(TestData.SERIAL, null, listOf(ca)), other, TrustFailure.SERIAL_MISMATCH)
    }

    @Test
    fun unknownIssuersAreRefused() {
        // signed by the test authority, which the app does not know
        refused(PrinterTrustManager(TestData.SERIAL, null), printer, TrustFailure.UNKNOWN_ISSUER)
        // anybody can make a certificate with the printer's serial number
        refused(PrinterTrustManager(TestData.SERIAL, null, listOf(ca)), selfSigned, TrustFailure.UNKNOWN_ISSUER)
        refused(PrinterTrustManager(null, null), selfSigned, TrustFailure.UNKNOWN_ISSUER)
    }

    @Test
    fun expiredCertificatesAreRefused() {
        refused(PrinterTrustManager(TestData.SERIAL, null, listOf(ca)), expired, TrustFailure.EXPIRED)
    }

    @Test
    fun confirmedCertificateIsAcceptedExactly() {
        val pin = PrinterTrustManager.sha256(selfSigned)
        assertTrue(pin.matches(Regex("[0-9a-f]{64}")))
        PrinterTrustManager(TestData.SERIAL, pin).checkServerTrusted(arrayOf(selfSigned), "ECDHE_RSA")
        PrinterTrustManager(TestData.SERIAL, pin.uppercase()).checkServerTrusted(arrayOf(selfSigned), "ECDHE_RSA")
        // any other certificate is refused, even a valid one for the same printer
        refused(PrinterTrustManager(TestData.SERIAL, pin, listOf(ca)), printer, TrustFailure.PIN_MISMATCH)
    }

    @Test
    fun emptyChainsAndClientCertificatesAreRefused() {
        val manager = PrinterTrustManager(TestData.SERIAL, null, listOf(ca))
        try {
            manager.checkServerTrusted(emptyArray(), "ECDHE_RSA")
            fail()
        } catch (e: PrinterCertificateException) {
            assertEquals(TrustFailure.UNKNOWN_ISSUER, e.failure)
        }
        try {
            manager.checkClientTrusted(arrayOf(printer), "RSA")
            fail()
        } catch (e: CertificateException) {
            // expected
        }
        assertEquals(0, manager.acceptedIssuers.size)
    }

    @Test
    fun certificateDetails() {
        assertEquals(TestData.SERIAL, PrinterTrustManager.commonName(printer))
        val info = CertificateInfo.of(printer)
        assertEquals(TestData.SERIAL, info.commonName)
        assertTrue(info.issuer.contains("Slicy Unit Test CA"))
        assertEquals(printer.notAfter.time, info.validUntilMillis)
    }
}
