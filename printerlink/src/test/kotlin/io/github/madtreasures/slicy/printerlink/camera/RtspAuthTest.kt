package io.github.madtreasures.slicy.printerlink.camera

import java.security.SecureRandom
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RtspAuthTest {
    @Test
    fun rfc2617Example() {
        // RFC 2617 section 3.5
        assertEquals(
            "6629fae49393a05397450978507c4ef1",
            RtspAuthenticator.digestResponse(
                algorithm = null, user = "Mufasa", realm = "testrealm@host.com", password = "Circle Of Life",
                method = "GET", uri = "/dir/index.html", nonce = "dcd98b7102dd2f0e8b11d0f600bfb0c093",
                qop = "auth", nc = "00000001", cnonce = "0a4f113b",
            ),
        )
    }

    @Test
    fun rfc7616Examples() {
        // RFC 7616 section 3.9.1, MD5 and SHA-256
        val expected = mapOf("MD5" to "8ca523f5e9506fed4657c9700eebdbec", "SHA-256" to "753927fa0e85d155564e2e272a28d1802ca10daf4496794697cf8db5856cb6c1")
        for ((algorithm, response) in expected) {
            assertEquals(
                response,
                RtspAuthenticator.digestResponse(
                    algorithm = algorithm, user = "Mufasa", realm = "http-auth@example.org", password = "Circle of Life",
                    method = "GET", uri = "/dir/index.html", nonce = "7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v",
                    qop = "auth", nc = "00000001", cnonce = "f2/wE4q74E6zIJEtWaHKaf5wv/H5QzzpXusqGemxURZJ",
                ),
            )
        }
    }

    @Test
    fun withoutQop() {
        // RFC 2069 style, as live555 asks for it: MD5(HA1:nonce:HA2); value computed with Python's hashlib
        assertEquals(
            "1949323746fe6a43ef61f9606e7febea",
            RtspAuthenticator.digestResponse(
                algorithm = null, user = "Mufasa", realm = "testrealm@host.com", password = "CircleOfLife",
                method = "GET", uri = "/dir/index.html", nonce = "dcd98b7102dd2f0e8b11d0f600bfb0c093",
                qop = null, nc = "", cnonce = "",
            ),
        )
    }

    @Test
    fun challengesAreRead() {
        val live555 = AuthChallenge.parse(listOf("Digest realm=\"LIVE555 Streaming Media\", nonce=\"a1b2c3\""))
        assertEquals(1, live555.size)
        assertEquals("Digest", live555[0].scheme)
        assertEquals("LIVE555 Streaming Media", live555[0].params["realm"])
        assertEquals("a1b2c3", live555[0].params["nonce"])

        // two challenges in one header, quoted commas and escaped quotes, token values
        val both = AuthChallenge.parse(listOf("Basic realm=\"a, \\\"b\\\"\", Digest realm=\"x\", qop=\"auth,auth-int\", algorithm=MD5, nonce=n1, stale=TRUE"))
        assertEquals(listOf("Basic", "Digest"), both.map { it.scheme })
        assertEquals("a, \"b\"", both[0].params["realm"])
        assertEquals("auth,auth-int", both[1].params["qop"])
        assertEquals("MD5", both[1].params["algorithm"])
        assertEquals("n1", both[1].params["nonce"])
        assertEquals("TRUE", both[1].params["stale"])

        // garbage does not throw
        for (text in listOf("", ",,,", "=", "Digest", "Digest realm", "Digest realm=\"unterminated", "\"Digest\" a=b")) AuthChallenge.parse(listOf(text))
    }

    @Test
    fun credentialsGoOnlyAfterAChallengeAndDigestIsPreferred() {
        val auth = RtspAuthenticator("bblp", "12345678", SecureRandom())
        assertNull(auth.header("DESCRIBE", "rtsps://192.168.1.5:322/streaming/live/1"))
        assertFalse(auth.active)

        assertTrue(auth.accept(AuthChallenge.parse(listOf("Basic realm=\"x\"", "Digest realm=\"x\", nonce=\"abc\""))))
        val header = auth.header("DESCRIBE", "rtsps://192.168.1.5:322/streaming/live/1")!!
        assertTrue(header.startsWith("Digest "))
        assertFalse(header.contains("12345678"))
        assertTrue(header.contains("uri=\"rtsps://192.168.1.5:322/streaming/live/1\""))
        val expected = RtspAuthenticator.digestResponse(null, "bblp", "x", "12345678", "DESCRIBE", "rtsps://192.168.1.5:322/streaming/live/1", "abc", null, "", "")
        assertTrue(header.contains("response=\"$expected\""))
        assertFalse(header.contains("qop="))

        val basicOnly = RtspAuthenticator("bblp", "12345678")
        assertTrue(basicOnly.accept(AuthChallenge.parse(listOf("Basic realm=\"x\""))))
        assertEquals("Basic " + Base64.getEncoder().encodeToString("bblp:12345678".toByteArray()), basicOnly.header("PLAY", "u"))
    }

    @Test
    fun qopAuthCountsTheNonceUses() {
        val auth = RtspAuthenticator("bblp", "secret99")
        assertTrue(auth.accept(AuthChallenge.parse(listOf("Digest realm=\"r\", nonce=\"n\", qop=\"auth-int,auth\", opaque=\"o\", algorithm=MD5"))))
        val first = auth.header("SETUP", "rtsps://h/t")!!
        val second = auth.header("PLAY", "rtsps://h")!!
        assertTrue(first.contains("qop=auth,") && first.contains("nc=00000001"))
        assertTrue(second.contains("nc=00000002"))
        assertTrue(first.contains("opaque=\"o\"") && first.contains("algorithm=MD5"))
        val cnonce = Regex("cnonce=\"([0-9a-f]+)\"").find(first)!!.groupValues[1]
        assertNotEquals(cnonce, Regex("cnonce=\"([0-9a-f]+)\"").find(second)!!.groupValues[1])
        val response = Regex("response=\"([0-9a-f]+)\"").find(first)!!.groupValues[1]
        assertEquals(RtspAuthenticator.digestResponse("MD5", "bblp", "r", "secret99", "SETUP", "rtsps://h/t", "n", "auth", "00000001", cnonce), response)
        // a new nonce starts counting again
        assertTrue(auth.accept(AuthChallenge.parse(listOf("Digest realm=\"r\", nonce=\"m\", qop=\"auth\", stale=true"))))
        assertTrue(auth.header("PLAY", "rtsps://h")!!.contains("nc=00000001"))
        assertFalse(auth.toString().contains("secret99"))
    }

    @Test
    fun challengesThatCannotBeAnsweredSafelyAreRefused() {
        val auth = RtspAuthenticator("bblp", "12345678")
        assertFalse(auth.accept(AuthChallenge.parse(listOf("Digest realm=\"r\", nonce=\"n\", algorithm=SHA-512-256"))))
        assertFalse(auth.accept(AuthChallenge.parse(listOf("Digest realm=\"r\""))))
        assertFalse(auth.accept(AuthChallenge.parse(listOf("Negotiate abc"))))
        assertFalse(auth.accept(AuthChallenge.parse(listOf("Digest realm=\"r\", nonce=\"n\", algorithm=\"MD5\r\nX: y\""))))
        assertFalse(auth.active)
        // quotes in what is sent back are escaped
        assertTrue(auth.accept(AuthChallenge.parse(listOf("Digest realm=\"a\\\"b\", nonce=\"n\""))))
        assertTrue(auth.header("GET_PARAMETER", "u")!!.contains("realm=\"a\\\"b\""))
        assertTrue(auth.isStale(AuthChallenge.parse(listOf("Digest realm=\"r\", nonce=\"n2\", stale=TRUE"))))
        assertFalse(auth.isStale(AuthChallenge.parse(listOf("Digest realm=\"r\", nonce=\"n2\""))))
    }
}
