package io.github.madtreasures.slicy.printerlink.camera

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** One challenge of a "WWW-Authenticate" header: the scheme and its parameters (names in lower case). */
internal class AuthChallenge(val scheme: String, val params: Map<String, String>) {
    override fun toString(): String = "AuthChallenge($scheme)"

    companion object {
        /** All challenges in the values of the "WWW-Authenticate" headers of a response (RFC 7235 section 4.1). */
        fun parse(values: List<String>): List<AuthChallenge> = values.flatMap { parseOne(it) }

        private fun parseOne(value: String): List<AuthChallenge> {
            val result = ArrayList<Pair<String, MutableMap<String, String>>>()
            var i = 0
            val n = value.length
            while (i < n) {
                while (i < n && (value[i] == ' ' || value[i] == '\t' || value[i] == ',')) i++
                if (i >= n) break
                val tokenStart = i
                while (i < n && value[i] != ' ' && value[i] != '\t' && value[i] != ',' && value[i] != '=') i++
                val token = value.substring(tokenStart, i)
                var j = i
                while (j < n && (value[j] == ' ' || value[j] == '\t')) j++
                if (j < n && value[j] == '=' && result.isNotEmpty()) {
                    i = j + 1
                    while (i < n && (value[i] == ' ' || value[i] == '\t')) i++
                    val parameter: String
                    if (i < n && value[i] == '"') {
                        val text = StringBuilder()
                        i++
                        while (i < n && value[i] != '"') {
                            if (value[i] == '\\' && i + 1 < n) i++
                            text.append(value[i])
                            i++
                        }
                        i++ // closing quote
                        parameter = text.toString()
                    } else {
                        val valueStart = i
                        while (i < n && value[i] != ',' && value[i] != ' ' && value[i] != '\t') i++
                        parameter = value.substring(valueStart, i)
                    }
                    result.last().second[token.lowercase()] = parameter
                } else if (j < n && value[j] == '=') {
                    // a parameter before any scheme: not a challenge
                    i = j + 1
                } else if (token.isNotEmpty()) {
                    result.add(token to HashMap())
                }
            }
            return result.map { AuthChallenge(it.first, it.second) }
        }
    }
}

/**
 * Signs RTSP requests once the server has asked for it: Digest (RFC 2617, RFC 7616: MD5,
 * MD5-sess, SHA-256, SHA-256-sess; with qop "auth", "auth-int" or without qop) when offered,
 * else Basic (RFC 7617). Credentials are only sent after a challenge, never ahead of one.
 *
 * Neither this class nor its output ever holds the password in readable form, except the Basic
 * header, which goes into the TLS connection to the printer and nowhere else.
 */
internal class RtspAuthenticator(private val user: String, private val password: String, private val random: SecureRandom = SecureRandom()) {
    private var digest: DigestChallenge? = null
    private var basic = false
    private var nonceCount = 0

    private class DigestChallenge(
        val realm: String,
        val nonce: String,
        val opaque: String?,
        val algorithm: String?,
        val qop: String?,
    )

    /** True as soon as requests get an "Authorization" header. */
    val active: Boolean get() = digest != null || basic

    /**
     * Takes the challenges of a 401 response.
     * @return false if none of them can be answered
     */
    fun accept(challenges: List<AuthChallenge>): Boolean {
        val chosen = challenges.firstOrNull { it.scheme.equals("Digest", ignoreCase = true) && usableDigest(it) }
        if (chosen != null) {
            val qops = chosen.params["qop"]?.split(',')?.map { it.trim().lowercase() }.orEmpty()
            val newNonce = chosen.params.getValue("nonce")
            if (digest?.nonce != newNonce) nonceCount = 0
            digest = DigestChallenge(
                realm = chosen.params["realm"].orEmpty(),
                nonce = newNonce,
                opaque = chosen.params["opaque"],
                algorithm = chosen.params["algorithm"],
                qop = when {
                    "auth" in qops -> "auth"
                    "auth-int" in qops -> "auth-int"
                    else -> null
                },
            )
            basic = false
            return true
        }
        if (challenges.any { it.scheme.equals("Basic", ignoreCase = true) }) {
            digest = null
            basic = true
            return true
        }
        return false
    }

    /** True if the server only says that the nonce of the last request was outdated (RFC 7616 3.3 "stale"). */
    fun isStale(challenges: List<AuthChallenge>): Boolean = challenges.any {
        it.scheme.equals("Digest", ignoreCase = true) && it.params["stale"].equals("true", ignoreCase = true) && usableDigest(it)
    }

    /** The "Authorization" header value for a request, or null before the first challenge. */
    fun header(method: String, uri: String): String? {
        val challenge = digest
        if (challenge != null) return digestHeader(challenge, method, uri)
        if (basic) return "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
        return null
    }

    private fun digestHeader(challenge: DigestChallenge, method: String, uri: String): String {
        val cnonce = ByteArray(8).also { random.nextBytes(it) }.toHex()
        val nc = "%08x".format(++nonceCount)
        val response = digestResponse(
            algorithm = challenge.algorithm,
            user = user,
            realm = challenge.realm,
            password = password,
            method = method,
            uri = uri,
            nonce = challenge.nonce,
            qop = challenge.qop,
            nc = nc,
            cnonce = cnonce,
        )
        val parts = ArrayList<String>()
        parts.add("username=${quote(user)}")
        parts.add("realm=${quote(challenge.realm)}")
        parts.add("nonce=${quote(challenge.nonce)}")
        parts.add("uri=${quote(uri)}")
        parts.add("response=${quote(response)}")
        challenge.algorithm?.let { parts.add("algorithm=$it") }
        challenge.opaque?.let { parts.add("opaque=${quote(it)}") }
        if (challenge.qop != null) {
            parts.add("qop=${challenge.qop}")
            parts.add("nc=$nc")
            parts.add("cnonce=${quote(cnonce)}")
        }
        return "Digest " + parts.joinToString(", ")
    }

    private fun usableDigest(challenge: AuthChallenge): Boolean {
        val params = challenge.params
        val nonce = params["nonce"] ?: return false
        if (hashName(params["algorithm"]) == null) return false
        // what is sent back must not be able to break the header
        val algorithm = params["algorithm"].orEmpty()
        if (!algorithm.all { it.isLetterOrDigit() || it == '-' }) return false
        return listOfNotNull(nonce, params["realm"], params["opaque"]).all { value -> value.length <= 1024 && value.none { it.code < 0x20 || it.code == 0x7F } }
    }

    companion object {
        /** The JDK name of the hash of a Digest algorithm, or null if not supported. */
        fun hashName(algorithm: String?): String? = when (algorithm?.uppercase()?.removeSuffix("-SESS")) {
            null, "MD5" -> "MD5"
            "SHA-256" -> "SHA-256"
            else -> null
        }

        /** The Digest "response" value (RFC 2617 section 3.2.2, RFC 7616 section 3.4.1). */
        fun digestResponse(
            algorithm: String?,
            user: String,
            realm: String,
            password: String,
            method: String,
            uri: String,
            nonce: String,
            qop: String?,
            nc: String,
            cnonce: String,
            body: ByteArray = ByteArray(0),
        ): String {
            val hashName = hashName(algorithm) ?: throw IllegalArgumentException("unsupported algorithm")
            fun h(data: ByteArray): String = MessageDigest.getInstance(hashName).digest(data).toHex()
            fun h(text: String): String = h(text.toByteArray(Charsets.UTF_8))
            var ha1 = h("$user:$realm:$password")
            if (algorithm != null && algorithm.endsWith("-sess", ignoreCase = true)) ha1 = h("$ha1:$nonce:$cnonce")
            val ha2 = if (qop == "auth-int") h("$method:$uri:${h(body)}") else h("$method:$uri")
            return if (qop == null) h("$ha1:$nonce:$ha2") else h("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
        }

        private fun quote(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        private fun ByteArray.toHex(): String {
            val digits = "0123456789abcdef"
            val out = StringBuilder(size * 2)
            for (b in this) {
                out.append(digits[(b.toInt() shr 4) and 0xF])
                out.append(digits[b.toInt() and 0xF])
            }
            return out.toString()
        }
    }

    override fun toString(): String = "RtspAuthenticator(${if (digest != null) "Digest" else if (basic) "Basic" else "none"})"
}
