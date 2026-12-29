package dev.glassworks.sendspin

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory
import javax.net.ssl.SSLSocketFactory

/** [WsClient.connect] fails with an [IOException] only, whatever goes wrong before the upgrade. */
class WsClientConnectTest {
    @Test fun aPortOutOfRangeIsAnIoException() {
        try { WsClient.connect("ws://127.0.0.1:65536/"); fail() } catch (_: IOException) {}
    }

    @Test fun anOpenerThatThrowsSomethingElseIsAnIoException() {
        val opener: (String, Int, Int) -> Socket = { _, _, _ -> throw IllegalStateException("no network") }
        try { WsClient.connect("ws://127.0.0.1:1/", 1_000, 1_000, opener); fail() } catch (_: IOException) {}
    }

    /** Notes who it's asked for, and makes no socket. */
    private class Asked : SSLSocketFactory() {
        val hosts = ArrayList<String>()
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket { hosts += "$host:$port"; throw IOException("asked") }
        override fun createSocket(host: String, port: Int) = error("not over its own connection")
        override fun createSocket(host: String, port: Int, from: InetAddress, fromPort: Int) = error("not over its own connection")
        override fun createSocket(host: InetAddress, port: Int) = error("not over its own connection")
        override fun createSocket(host: InetAddress, port: Int, from: InetAddress, fromPort: Int) = error("not over its own connection")
        override fun getDefaultCipherSuites() = emptyArray<String>()
        override fun getSupportedCipherSuites() = emptyArray<String>()
    }

    @Test fun tlsComesFromTheFactoryItWasGivenAndPlainAsksNone() {
        val tls = Asked()
        try { WsClient.connect("wss://ha.example/", 1_000, 1_000, tls) { _, _, _ -> SocketFactory.getDefault().createSocket() }; fail() } catch (_: IOException) {}
        assertEquals(listOf("ha.example:443"), tls.hosts)
        try { WsClient.connect("ws://ha.example/", 1_000, 1_000, tls) { _, _, _ -> SocketFactory.getDefault().createSocket() }; fail() } catch (_: IOException) {}
        assertEquals("not for ws://", 1, tls.hosts.size)
    }
}
