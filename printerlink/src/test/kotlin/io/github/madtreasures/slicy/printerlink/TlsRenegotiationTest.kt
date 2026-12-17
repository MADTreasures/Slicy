package io.github.madtreasures.slicy.printerlink

import io.github.madtreasures.slicy.printerlink.camera.CameraItBase
import io.github.madtreasures.slicy.printerlink.camera.standin.TlsStandIn
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Exercise the actual MQTT (SSLSocket) and FTPS (SSLEngine) clients on the same TLS connection. */
@RunWith(Parameterized::class)
class TlsRenegotiationTest(tls: String) : CameraItBase(tls) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun providers() = listOf(arrayOf("platform"), arrayOf("conscrypt"))
    }

    private fun context() = PrinterTls.context(PrinterTrustManager(config.serial, config.certSha256))

    private fun server(exchange: (InputStream, OutputStream) -> ByteArray) =
        track(object : TlsStandIn(printerTls, bind) {
            init { startAccepting() }

            override fun serve(socket: SSLSocket, input: InputStream, output: OutputStream) {
                val reply = exchange(input, output)
                // JSSE processes the client's handshake in the reader. Hold the application reply
                // until the handshake finishes, then keep the connection until the client closes.
                val reader = thread(isDaemon = true, name = "test-renegotiation-reader") {
                    runCatching { input.read() }
                }
                check(renegotiate(socket, Renegotiation.QUIET))
                output.write(reply)
                output.flush()
                reader.join(5_000)
            }
        })

    @Test
    fun mqttAcknowledgesPublishAfterRenegotiation() {
        val broker = server { input, output ->
            val data = DataInputStream(input)
            fun packet(header: Int): ByteArray {
                check(data.readUnsignedByte() == header)
                val size = data.readUnsignedByte()
                check(size < 128)
                return ByteArray(size).also(data::readFully)
            }
            packet(0x10)
            output.write(byteArrayOf(0x20, 2, 0, 0))
            output.flush()
            val publish = packet(0x32)
            val id = 2 + (publish[0].toInt() and 255) * 256 + (publish[1].toInt() and 255)
            byteArrayOf(0x40, 2, publish[id], publish[id + 1])
        }
        val listener = object : MqttListener {
            override fun onMessage(topic: String, payload: ByteArray) = Unit
            override fun onDisconnected(cause: Throwable?) = Unit
        }
        MqttClient(bind, context(), listener, broker.port).use {
            it.connect("test", "bblp", CODE)
            assertTrue(it.publish("test", byteArrayOf(1), qos = 1, ackTimeoutMs = 12_000))
            assertEquals(1, broker.renegotiationsCompleted.get())
            assertEquals(1, broker.connections.get())
        }
    }

    @Test
    fun ftpsReadsSizeAfterRenegotiation() {
        val ftp = server { input, output ->
            val reader = input.bufferedReader()
            fun reply(code: Int) {
                output.write("$code OK\r\n".toByteArray())
                output.flush()
            }
            reply(220)
            for ((command, status) in listOf("USER" to 230, "PBSZ" to 200, "PROT" to 200, "TYPE" to 200)) {
                check(reader.readLine().substringBefore(' ') == command)
                reply(status)
            }
            check(reader.readLine().startsWith("SIZE "))
            "213 12345\r\n".toByteArray()
        }
        FtpsClient(bind, context(), ftp.port).use {
            it.connect("bblp", CODE)
            assertEquals(12345L, it.size("sample.3mf"))
            assertEquals(1, ftp.renegotiationsCompleted.get())
            assertEquals(1, ftp.connections.get())
        }
    }
}
