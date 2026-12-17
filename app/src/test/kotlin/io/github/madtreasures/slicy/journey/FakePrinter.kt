package io.github.madtreasures.slicy.journey

import io.github.madtreasures.slicy.printerlink.FtpsClient
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.MqttClient
import io.github.madtreasures.slicy.printerlink.MqttListener
import io.github.madtreasures.slicy.printerlink.NozzleMapping
import io.github.madtreasures.slicy.printerlink.PrinterTrustManager
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.util.Properties
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Plays the part of the printer at the MQTT broker that scripts/lan-testserver.sh starts: it
 * answers as an H2D by default, a single-nozzle A1 mini with an AMS lite or an H2C with a rack.
 */
class FakePrinter(config: Properties) : Closeable {
    val host: String = config.getProperty("host")
    val serial: String = config.getProperty("serial")
    val accessCode: String = config.getProperty("accessCode")
    val certificate: String = config.getProperty("certSha256")
    val storage = File(config.getProperty("ftpRoot"))
    private val ftpPort = config.getProperty("ftpPort", "990").toInt()

    // A single broker, identity and certificate stand in for each model. Set this before
    // connecting the app so get_version and subsequent status reports describe the same model.
    @Volatile
    var a1Mini = false

    /** The test controls when (and whether) this H2C answers a mapping request. */
    @Volatile
    var h2c = false

    /** everything the app has asked for, in order */
    val requests = CopyOnWriteArrayList<JsonObject>()

    @Volatile
    var gcodeState = "IDLE"

    @Volatile
    var jobName = ""

    /** the error code of the last job, as the printer reports it ("print_error") */
    @Volatile
    var printError = 0L

    /**
     * Whether the printer reports the number that a job was started under as the id of its job.
     * Without it, it reports the id of the job in its status template, whatever was started.
     */
    @Volatile
    var echoesJobId = false

    @Volatile
    private var jobId = ""

    /** A subsequent full-status request (e.g. after rotation) must repeat the last layer. */
    @Volatile
    private var progress: JsonObject? = null

    @Volatile
    private var cameraReport: JsonElement? = null

    /** The camera report is merged across updates. Explicit null restores the model default. */
    var cameraUrl: String?
        get() = (cameraReport as? JsonObject)?.text("rtsp_url")
        set(value) {
            cameraReport = if (value == null) JsonNull else buildJsonObject {
                put("ipcam_dev", "1")
                put("rtsp_url", value)
            }
        }

    private val reportTopic = "device/$serial/report"
    private val versionTemplate = resource("h2d_version.json")
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "fake-printer").apply { isDaemon = true } }
    private val client: MqttClient

    init {
        val context = SSLContext.getInstance("TLSv1.2")
        context.init(null, arrayOf<TrustManager>(PrinterTrustManager(serial, certificate)), SecureRandom())
        val listener = object : MqttListener {
            override fun onMessage(topic: String, payload: ByteArray) {
                // answers are sent from another thread: this one has to stay free for receiving
                worker.execute { runCatching { handle(Json.parseToJsonElement(String(payload, Charsets.UTF_8)) as JsonObject) } }
            }

            override fun onDisconnected(cause: Throwable?) {}
        }
        client = MqttClient(LanGuard.resolve(host), context, listener, config.getProperty("mqttPort").toInt())
        client.connect("fake-printer", "bblp", accessCode)
        client.subscribe("device/$serial/request")
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.content

    fun commands(group: String, command: String): List<JsonObject> =
        requests.mapNotNull { it[group] as? JsonObject }.filter { it.text("command") == command }

    private fun handle(root: JsonObject) {
        requests.add(root)
        val info = root["info"] as? JsonObject
        val print = root["print"] as? JsonObject
        when {
            info?.text("command") == "get_version" -> publish(
                when {
                    h2c -> rackVersion
                    a1Mini -> miniVersion
                    else -> versionTemplate
                },
            )
            root["pushing"] is JsonObject -> publishStatus()
            print != null -> {
                val command = print.text("command").orEmpty()
                when (command) {
                    NozzleMapping.COMMAND -> if (h2c) return // answered explicitly by answerMapping
                    "project_file" -> {
                        progress = null
                        gcodeState = "PREPARE"
                        jobName = print.text("subtask_name").orEmpty()
                        jobId = print.text("subtask_id").orEmpty()
                        printError = 0
                    }
                    "pause" -> gcodeState = "PAUSE"
                    "resume" -> gcodeState = "RUNNING"
                    "stop" -> gcodeState = "FAILED"
                }
                val answer = mapOf<String, JsonElement>(
                    "command" to JsonPrimitive(command),
                    "sequence_id" to JsonPrimitive(print.text("sequence_id").orEmpty()),
                    "result" to JsonPrimitive("success"),
                    "reason" to JsonPrimitive(""),
                )
                publish(JsonObject(mapOf("print" to JsonObject(answer))))
                publishStatus()
            }
        }
    }

    /** Sends a complete status report, as the printer does when asked and whenever something changes. */
    fun publishStatus() {
        val status = report(gcodeState, jobName, jobId.takeIf { echoesJobId }, printError, template = if (h2c) rackStatus else statusTemplate)
        cameraReport?.let {
            val current = if (a1Mini) miniStatus(status) else status
            publish(JsonObject(mapOf("print" to JsonObject(current + progress.orEmpty() + ("ipcam" to it)))))
            return
        }
        progress?.let {
            publish(JsonObject(mapOf("print" to JsonObject(status + it))))
            return
        }
        publish(JsonObject(mapOf("print" to if (a1Mini) miniStatus(status) else status)))
    }

    /** A complete H2D report. Let the app derive the plate number from the printer's G-code path. */
    fun publishLayer(state: String, layer: Int, total: Int, minutes: Int, fan: Int, plate: Int = 1) {
        check(!a1Mini && !h2c)
        gcodeState = state
        progress = buildJsonObject {
            put("layer_num", layer)
            put("total_layer_num", total)
            put("mc_percent", layer * 100 / total)
            put("mc_remaining_time", minutes)
            put("gcode_file", "Metadata/plate_${plate}.gcode")
            put("fan_gear", fan * 255 / 100)
        }
        publishStatus()
    }

    /** A job started elsewhere. Its identity and file survive requests for a fresh report. */
    fun publishForeign(
        name: String,
        id: String,
        layer: Int,
        total: Int,
        plate: Int = 1,
        state: String = "RUNNING",
        gcode: String = "Metadata/plate_${plate}.gcode",
    ) {
        check(!a1Mini && !h2c)
        jobName = name
        jobId = id
        echoesJobId = true
        gcodeState = state
        progress = buildJsonObject {
            put("layer_num", layer)
            put("total_layer_num", total)
            put("mc_percent", layer * 100 / total)
            put("mc_remaining_time", total - layer)
            put("gcode_file", gcode)
            put("fan_gear", 204)
        }
        publishStatus()
    }

    /** Put a file on the stand-in's storage independently of the app and its print history. */
    fun withPrintFile(file: File, remoteName: String, body: () -> Unit) {
        require(remoteName.isNotBlank() && remoteName.none { it.isISOControl() || it == '/' || it == '\\' })
        val path = "/$remoteName"
        fun transfer(block: (FtpsClient) -> Unit) {
            val tls = SSLContext.getInstance("TLSv1.2")
            tls.init(null, arrayOf<TrustManager>(PrinterTrustManager(serial, certificate)), SecureRandom())
            FtpsClient(LanGuard.resolve(host), tls, ftpPort).use {
                it.connect("bblp", accessCode)
                block(it)
            }
        }
        transfer { ftp ->
            check(ftp.size(path) == null) { "The stand-in already has $remoteName" }
            file.inputStream().use { ftp.upload(path, it, file.length()) }
        }
        try {
            body()
        } finally {
            transfer { check(it.delete(path)) { "Could not remove $remoteName from the stand-in" } }
        }
    }

    /** Reply to this particular V0 request, even if the user has moved on to another plate. */
    fun answerMapping(request: JsonObject, vararg positions: Int) {
        require(h2c && request.text("command") == NozzleMapping.COMMAND && "fila_info" in request)
        val answer = buildJsonObject {
            put("command", NozzleMapping.COMMAND)
            put("sequence_id", request.getValue("sequence_id"))
            put("result", "success")
            put("type", "auto")
            put("version", 0)
            put("mapping", JsonArray(positions.map { JsonPrimitive(it) }))
        }
        publish(JsonObject(mapOf("print" to answer)))
    }

    /** The printer ends the job it works on, and says so. */
    fun finishJob(error: Long = 0) {
        gcodeState = if (error == 0L) "FINISH" else "FAILED"
        printError = error
        publishStatus()
    }

    /**
     * The job is cancelled at the printer (on its screen, or from another app): it reports the job
     * failed with the code of a cancel, and a moment later the code is gone again, as printers do.
     */
    fun cancelAtPrinter(code: Long) {
        gcodeState = "FAILED"
        printError = code
        publishStatus()
        printError = 0
        publishStatus()
    }

    private val miniVersion by lazy {
        Json.parseToJsonElement(
            """{"info":{"command":"get_version","sequence_id":"1002","module":[
                {"name":"ota","product_name":"Bambu Lab A1 mini","project_name":"N1","sn":"$serial","sw_ver":"01.05.00.00"},
                {"name":"ams/0","product_name":"AMS lite","sw_ver":"00.00.07.00"}]}}""",
        ) as JsonObject
    }

    private val rackVersion by lazy {
        Json.parseToJsonElement(
            """{"info":{"command":"get_version","sequence_id":"1003","module":[
                {"name":"ota","product_name":"Bambu Lab H2C","project_name":"O1C2","sn":"$serial","sw_ver":"01.01.00.00"}]}}""",
        ).jsonObject
    }

    // Reuse printerlink's H2C fixture, loading a second PLA colour in place of the PETG.
    // The user can then change spools without choosing a material incompatible with the slice.
    private val rackStatus by lazy {
        val status = resource("h2c_status.json").getValue("print").jsonObject
        val ams = status.getValue("ams").jsonObject
        val unit = ams.getValue("ams").jsonArray.single().jsonObject
        val trays = unit.getValue("tray").jsonArray.toMutableList()
        trays[1] = JsonObject(trays[0].jsonObject + mapOf("id" to JsonPrimitive("1"), "tray_color" to JsonPrimitive("00AE42FF")))
        val loaded = JsonObject(unit + ("tray" to JsonArray(trays)))
        JsonObject(status + ("ams" to JsonObject(ams + ("ams" to JsonArray(listOf(loaded))))))
    }

    // Earlier families report one nozzle in the top-level fields, without the H2D's device
    // tree or capability bitsets. Only slot 2 is loaded, so the start must include its number.
    private fun miniStatus(status: JsonObject): JsonObject {
        val hardware = Json.parseToJsonElement(
            """{"nozzle_diameter":"0.6","nozzle_type":"stainless_steel","flag3":0,
                "ams":{"ams":[{"id":"0","tray":[{"id":"0"},{"id":"1"},
                {"id":"2","tray_type":"PLA","tray_info_idx":"GFA00","tray_color":"00AE42FF"},{"id":"3"}]}],
                "tray_exist_bits":"4","tray_now":"2"}}""",
        ) as JsonObject
        return JsonObject(status - setOf("device", "fun", "aux", "cfg", "stat", "vir_slot", "chamber_temper") + hardware)
    }

    companion object {
        private fun resource(name: String): JsonObject {
            val stream = FakePrinter::class.java.getResourceAsStream("/io/github/madtreasures/slicy/printerlink/$name") ?: error("$name is missing")
            return Json.parseToJsonElement(stream.use { it.readBytes().toString(Charsets.UTF_8) }) as JsonObject
        }

        private val statusTemplate by lazy { resource("h2d_status.json")["print"] as JsonObject }

        /**
         * The status report of the stand-in in a state: what an H2D reports, with the state, the job
         * and its id (null: the id of the template), the error code of the job and the entries of the
         * printer's list of messages ([hms]: attr and code each).
         */
        fun report(
            gcodeState: String,
            jobName: String,
            jobId: String? = null,
            printError: Long = 0,
            hms: List<Pair<Long, Long>> = emptyList(),
            template: JsonObject = statusTemplate,
        ): JsonObject {
            val idle = gcodeState == "IDLE"
            val changes = mutableMapOf<String, JsonElement>(
                "command" to JsonPrimitive("push_status"),
                "gcode_state" to JsonPrimitive(gcodeState),
                "subtask_name" to JsonPrimitive(jobName),
                "mc_percent" to JsonPrimitive(if (idle) 0 else 3),
                "mc_remaining_time" to JsonPrimitive(if (idle) 0 else 17),
                "layer_num" to JsonPrimitive(if (idle) 0 else 2),
                "print_error" to JsonPrimitive(printError),
            )
            if (jobId != null) {
                changes["subtask_id"] = JsonPrimitive(jobId)
                changes["task_id"] = JsonPrimitive(jobId)
            }
            if (hms.isNotEmpty()) {
                changes["hms"] = JsonArray(hms.map { (attr, code) -> JsonObject(mapOf("attr" to JsonPrimitive(attr), "code" to JsonPrimitive(code))) })
            }
            return JsonObject(template + changes)
        }
    }

    private fun publish(message: JsonObject) {
        client.publish(reportTopic, message.toString().toByteArray(Charsets.UTF_8), 0)
    }

    override fun close() {
        worker.shutdownNow()
        client.close()
    }
}
