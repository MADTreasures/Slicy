package io.github.madtreasures.slicy.printerlink

import java.security.cert.X509Certificate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal object TestData {
    const val SERIAL = "094TEST000000001"

    fun text(name: String): String =
        (TestData::class.java.getResourceAsStream(name) ?: error("missing test resource $name")).use { it.readBytes().toString(Charsets.UTF_8) }

    fun json(name: String): JsonObject = Json.parseToJsonElement(text(name)) as JsonObject

    fun certificate(name: String): X509Certificate = BblCa.parsePem(text(name)).single()

    /** The "print" object of a complete status report as an H2D sends it. */
    fun h2dPrint(): JsonObject = json("h2d_status.json").obj("print")!!

    fun h2dVersion(): JsonObject = json("h2d_version.json").obj("info")!!

    fun parse(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject
}
