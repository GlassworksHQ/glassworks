package dev.glassworks.voice

import dev.glassworks.esphome.ApiServer
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.Msg
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.esphome.WakeWordInfo
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.InetAddress
import java.net.Socket

/** Home Assistant's end of the voice protocol, on a real loopback connection: raw frames, as they came. */
internal class HaClient(port: Int) : AutoCloseable {
    class Frame(val type: Int, val data: ByteArray) {
        val message get() = ProtoMessage(data)
        override fun toString() = "$type:" + data.joinToString("") { "%02x".format(it) }
    }

    private val socket = Socket(InetAddress.getLoopbackAddress(), port).apply { soTimeout = 10_000 }
    private val out = socket.getOutputStream()
    private val inp = DataInputStream(socket.getInputStream().buffered())

    init {
        send(Msg.HELLO_REQUEST, ProtoWriter().string(1, "test").uint32(2, 1).uint32(3, 10))
        while (read().type != Msg.HELLO_RESPONSE) Unit
    }

    fun send(type: Int, w: ProtoWriter = ProtoWriter()) {
        val p = w.toByteArray()
        val o = ByteArrayOutputStream()
        o.write(0); varint(o, p.size); varint(o, type); o.write(p)
        out.write(o.toByteArray()); out.flush()
    }

    private fun read(): Frame {
        check(inp.read() == 0) { "not plaintext" }
        val size = varint(); val type = varint()
        return Frame(type, ByteArray(size).also { inp.readFully(it) })
    }

    /** Everything the panel sent so far. It has handled everything sent to it before this, too. */
    fun received(): List<Frame> {
        send(Msg.PING_REQUEST)
        return generateSequence { read().takeIf { it.type != Msg.PING_RESPONSE } }.toList()
    }

    /** 4 asks for audio over this connection, 8 for the wake word's too. As aioesphomeapi sends them. */
    fun subscribe(flags: Int) = send(Msg.SUBSCRIBE_VOICE_ASSISTANT_REQUEST, ProtoWriter().bool(1, true).uint32(2, flags))
    fun unsubscribe() = send(Msg.SUBSCRIBE_VOICE_ASSISTANT_REQUEST)
    fun startResponse(error: Boolean = false) = send(Msg.VOICE_ASSISTANT_RESPONSE, ProtoWriter().bool(2, error))
    fun event(type: Int, vararg data: Pair<String, String>) = send(
        Msg.VOICE_ASSISTANT_EVENT_RESPONSE,
        ProtoWriter().uint32(1, type).also { w -> data.forEach { (k, v) -> w.message(2, ProtoWriter().string(1, k).string(2, v)) } },
    )

    private fun varint(o: ByteArrayOutputStream, v: Int) {
        var x = v
        while (x >= 0x80) { o.write((x and 0x7F) or 0x80); x = x ushr 7 }
        o.write(x)
    }

    private fun varint(): Int {
        var v = 0; var shift = 0
        while (true) {
            val b = inp.readUnsignedByte()
            v = v or ((b and 0x7F) shl shift)
            if (b < 0x80) return v
            shift += 7
        }
    }

    override fun close() = socket.close()
}

/** A panel with nothing but its voice assistant, for [HaClient] to connect to. [words]: none, unless the test has some. */
internal class VoicePanel(words: WakeWordCatalog = NoWords) : AutoCloseable {
    private object NoWords : WakeWordCatalog {
        override fun available() = emptyList<WakeWordInfo>()
        override fun activeIds() = emptyList<String>()
        override fun setActive(ids: List<String>) = Unit
    }

    val events = java.util.Collections.synchronizedList(ArrayList<VoiceEvent>())
    val played = java.util.Collections.synchronizedList(ArrayList<List<String>>())
    @Volatile var finishPlayback: ((Boolean) -> Unit)? = null
    /** Replies sound on a speaker that never says when it is quiet. */
    @Volatile var elsewhere = false
    @Volatile var now = 0L
    private val identity = DeviceIdentity("test-panel", "Test Panel", "", "2026.12.3", "test", "Test", "JVM", 0)
    val server = ApiServer(0, { identity }, emptyList(), keys = null, bindAddress = InetAddress.getLoopbackAddress())
    val controller = VoiceAssistantController(
        send = server::sendVoice,
        player = object : UrlPlayer {
            override fun play(urls: List<String>, onDone: (Boolean) -> Unit) { played += urls; finishPlayback = onDone }
            override fun playReply(url: String, onDone: (ReplyEnd) -> Unit) =
                play(listOf(url)) { ok -> onDone(if (!ok) ReplyEnd.FAILED else if (elsewhere) ReplyEnd.UNSURE else ReplyEnd.QUIET) }
            override fun stop() = Unit
        },
        wakeWords = words,
        emit = { events += it },
        clock = { now },
    )

    init {
        server.voice = controller
        server.start()
    }

    fun connect() = HaClient(server.localPort)
    override fun close() = server.stop()
}
