package io.github.madtreasures.slicy.journey

import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.MqttClient
import io.github.madtreasures.slicy.printerlink.MqttListener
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Plays the part of the printer at the MQTT broker that scripts/lan-testserver.sh starts: it
 * answers the app's questions with what an H2D reports and accepts its commands.
 */
class FakePrinter(config: Properties) : Closeable {
    val host: String = config.getProperty("host")
    val serial: String = config.getProperty("serial")
    val accessCode: String = config.getProperty("accessCode")
    val certificate: String = config.getProperty("certSha256")
    val storage = File(config.getProperty("ftpRoot"))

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
            info?.text("command") == "get_version" -> publish(versionTemplate)
            root["pushing"] is JsonObject -> publishStatus()
            print != null -> {
                val command = print.text("command").orEmpty()
                when (command) {
                    "project_file" -> {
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
        publish(JsonObject(mapOf("print" to report(gcodeState, jobName, jobId.takeIf { echoesJobId }, printError))))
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
        fun report(gcodeState: String, jobName: String, jobId: String? = null, printError: Long = 0, hms: List<Pair<Long, Long>> = emptyList()): JsonObject {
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
            return JsonObject(statusTemplate + changes)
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
