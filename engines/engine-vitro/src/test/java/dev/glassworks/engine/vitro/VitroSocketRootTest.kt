/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaWsTransport
import dev.glassworks.platform.HttpsTrust
import dev.glassworks.platform.PlatformApi
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory
import javax.net.ssl.SSLSocketFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Vitro's websocket trusts what the app added for Android 6 and 7.0 ([HttpsTrust.sockets]). What that is: the core's WebSocketRootTest. */
class VitroSocketRootTest {
    private val asked = ArrayList<String>()
    private val tls = object : SSLSocketFactory() {
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket { asked += "$host:$port"; throw IOException("asked") }
        override fun createSocket(host: String, port: Int) = error("not over its own connection")
        override fun createSocket(host: String, port: Int, from: InetAddress, fromPort: Int) = error("not over its own connection")
        override fun createSocket(host: InetAddress, port: Int) = error("not over its own connection")
        override fun createSocket(host: InetAddress, port: Int, from: InetAddress, fromPort: Int) = error("not over its own connection")
        override fun getDefaultCipherSuites() = emptyArray<String>()
        override fun getSupportedCipherSuites() = emptyArray<String>()
    }

    @After fun tearDown() { HttpsTrust.install(PlatformApi(34)) }

    private fun connect() = assertThrows(IOException::class.java) { HaWsTransport.connectLongLived("wss://homeassistant.local:8123/api/websocket", 5_000) { _, _, _ -> SocketFactory.getDefault().createSocket() } }

    @Test fun itsSocketComesFromWhatTheAppAdded() {
        HttpsTrust.install(PlatformApi(23), set = {}, factory = { tls })
        connect()
        assertEquals(listOf("homeassistant.local:8123"), asked)
        HttpsTrust.install(PlatformApi(34), set = {}, factory = { tls })
        connect()
        assertEquals("only where Android lacks the root", 1, asked.size)
    }
}
