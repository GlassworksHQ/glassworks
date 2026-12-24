/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ezsp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream

class EzspCoordinatorBackupTest {

    /** Minimal fake EZSP v8 NCP over ASH pipes, covering the read-only backup commands. */
    private class FakeEzspV8Ncp(
        private val formed: Boolean = true,
        private val protocolVersion: Int = 8,
    ) {
        val hostIn = PipedInputStream(4096)
        private val ncpOut = PipedOutputStream(hostIn)
        private val ncpIn = PipedInputStream(4096)
        val hostOut = PipedOutputStream(ncpIn)

        val transport = object : EzspTransport {
            override val input = hostIn
            override val output = hostOut
            override fun close() {
                runCatching { hostIn.close() }
                runCatching { hostOut.close() }
                runCatching { ncpIn.close() }
                runCatching { ncpOut.close() }
            }
        }

        private var ncpFrm = 0
        private var ncpAck = 0
        private var networkUp = false

        val eui64Le = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)
        val extPanLe = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88.toByte())
        val nwkKey = ByteArray(16) { (0xA0 + it).toByte() }
        val tcKey = ByteArray(16) { (0xB0 + it).toByte() }
        val devEuiLe = byteArrayOf(0x10, 0x20, 0x30, 0x40, 0x50, 0x60, 0x70, 0x80.toByte())
        val devKey = ByteArray(16) { (0xC0 + it).toByte() }

        fun start(): Thread = Thread {
            val dec = Ash.Decoder()
            val buf = ByteArray(512)
            try {
                while (true) {
                    val n = ncpIn.read(buf)
                    if (n < 0) break
                    dec.feed(buf, n) { f ->
                        when (f) {
                            Ash.Frame.Rst -> {
                                ncpFrm = 0; ncpAck = 0
                                send(Ash.Frame.RstAck(2, Ash.RESET_SOFTWARE))
                            }
                            is Ash.Frame.Data -> {
                                ncpAck = (f.frm + 1) and 7
                                send(Ash.Frame.Ack(ncpAck))
                                handleEzsp(f.data)
                            }
                            else -> Unit
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        private fun send(f: Ash.Frame) = synchronized(ncpOut) {
            ncpOut.write(Ash.encode(f))
            ncpOut.flush()
        }

        private fun sendEzsp(payload: ByteArray) {
            val frm = ncpFrm
            ncpFrm = (ncpFrm + 1) and 7
            send(Ash.Frame.Data(frm, ncpAck, false, payload))
        }

        private fun sendResponse(seq: Int, frameId: Int, params: ByteArray) {
            sendEzsp(byteArrayOf(seq.toByte(), 0x80.toByte(), 0x01, frameId.toByte(), (frameId shr 8).toByte()) + params)
        }

        private fun sendCallback(frameId: Int, params: ByteArray) {
            // fcLo = 0x88 (response + async callback type 1)
            sendEzsp(byteArrayOf(0x00, 0x88.toByte(), 0x01, frameId.toByte(), (frameId shr 8).toByte()) + params)
        }

        private fun writeKeyStruct(
            bitmask: Int, type: Int, key: ByteArray, outFc: Long, inFc: Long, seqNum: Int, partner: ByteArray,
        ): ByteArray = Ezsp.Writer()
            .u16(bitmask).u8(type).bytes(key)
            .u32(outFc.toInt()).u32(inFc.toInt()).u8(seqNum).bytes(partner)
            .build()

        private fun handleEzsp(b: ByteArray) {
            val seq = b[0].toInt() and 0xFF
            // Legacy version request: seq, 0x00, 0x00, desired
            if (b.size == 4 && b[1].toInt() == 0 && b[2].toInt() == 0) {
                sendEzsp(byteArrayOf(
                    seq.toByte(), 0x80.toByte(), 0x00,
                    protocolVersion.toByte(), Ezsp.STACK_TYPE_MESH.toByte(), 0x10, 0x6A,
                ))
                return
            }
            val parsed = Ezsp.parse(b) ?: return
            when (parsed.frameId) {
                Ezsp.GET_EUI64 -> sendResponse(seq, parsed.frameId, eui64Le)
                Ezsp.NETWORK_STATE -> sendResponse(seq, parsed.frameId, byteArrayOf((if (networkUp) Ezsp.JOINED_NETWORK else Ezsp.NO_NETWORK).toByte()))
                Ezsp.NETWORK_INIT -> {
                    if (formed) {
                        networkUp = true
                        sendResponse(seq, parsed.frameId, byteArrayOf(Ezsp.SUCCESS.toByte()))
                        sendCallback(Ezsp.STACK_STATUS_HANDLER, byteArrayOf(Ezsp.NETWORK_UP.toByte()))
                    } else {
                        sendResponse(seq, parsed.frameId, if (protocolVersion == 14) Ezsp.Writer().u32(0x17).build() else byteArrayOf(Ezsp.NOT_JOINED.toByte()))
                    }
                }
                Ezsp.GET_NODE_ID -> sendResponse(seq, parsed.frameId, Ezsp.Writer().u16(0x0000).build())
                Ezsp.GET_NETWORK_PARAMETERS -> {
                    val np = Ezsp.NetworkParameters(
                        extendedPanId = extPanLe, panId = 0x1A2B, radioTxPower = 8, radioChannel = 15,
                        joinMethod = 0, nwkManagerId = 0, nwkUpdateId = 2, channels = (1 shl 15) or (1 shl 20),
                    )
                    val w = Ezsp.Writer().u8(Ezsp.SUCCESS).u8(Ezsp.COORDINATOR)
                    np.write(w)
                    sendResponse(seq, parsed.frameId, w.build())
                }
                Ezsp.GET_CONFIGURATION_VALUE -> {
                    val cid = parsed.params[0].toInt() and 0xFF
                    when (cid) {
                        Ezsp.CONFIG_SECURITY_LEVEL -> sendResponse(seq, parsed.frameId, Ezsp.Writer().u8(Ezsp.SUCCESS).u16(5).build())
                        Ezsp.CONFIG_KEY_TABLE_SIZE -> sendResponse(seq, parsed.frameId, Ezsp.Writer().u8(Ezsp.SUCCESS).u16(3).build())
                        else -> sendResponse(seq, parsed.frameId, Ezsp.Writer().u8(0x35).u16(0).build())
                    }
                }
                Ezsp.GET_CURRENT_SECURITY_STATE -> {
                    sendResponse(seq, parsed.frameId, Ezsp.Writer().u8(Ezsp.SUCCESS).u16(0x0010).bytes(eui64Le).build())
                }
                Ezsp.GET_KEY -> {
                    val kt = parsed.params[0].toInt() and 0xFF
                    when (kt) {
                        Ezsp.KEY_CURRENT_NETWORK -> sendResponse(
                            seq, parsed.frameId,
                            byteArrayOf(Ezsp.SUCCESS.toByte()) + writeKeyStruct(
                                Ezsp.KEY_HAS_SEQUENCE_NUMBER or Ezsp.KEY_HAS_OUTGOING_FRAME_COUNTER,
                                Ezsp.KEY_CURRENT_NETWORK, nwkKey, 0x90001234L, 0L, 4, ByteArray(8),
                            ),
                        )
                        Ezsp.KEY_TRUST_CENTER_LINK -> sendResponse(
                            seq, parsed.frameId,
                            byteArrayOf(Ezsp.SUCCESS.toByte()) + writeKeyStruct(
                                Ezsp.KEY_HAS_OUTGOING_FRAME_COUNTER or Ezsp.KEY_HAS_INCOMING_FRAME_COUNTER,
                                Ezsp.KEY_TRUST_CENTER_LINK, tcKey, 42L, 7L, 0, eui64Le,
                            ),
                        )
                        else -> sendResponse(seq, parsed.frameId, byteArrayOf(0x70))
                    }
                }
                Ezsp.GET_KEY_TABLE_ENTRY -> {
                    when (parsed.params[0].toInt() and 0xFF) {
                        0 -> sendResponse(
                            seq, parsed.frameId,
                            byteArrayOf(Ezsp.SUCCESS.toByte()) + writeKeyStruct(
                                Ezsp.KEY_HAS_PARTNER_EUI64 or Ezsp.KEY_HAS_OUTGOING_FRAME_COUNTER or Ezsp.KEY_HAS_INCOMING_FRAME_COUNTER,
                                5, devKey, 10098L, 6L, 0, devEuiLe,
                            ),
                        )
                        1 -> sendResponse(seq, parsed.frameId, byteArrayOf(Ezsp.TABLE_ENTRY_ERASED.toByte()) + ByteArray(36))
                        else -> sendResponse(seq, parsed.frameId, byteArrayOf(Ezsp.INDEX_OUT_OF_RANGE.toByte()) + ByteArray(36))
                    }
                }
                Ezsp.LOOKUP_NODE_ID_BY_EUI64 -> sendResponse(seq, parsed.frameId, Ezsp.Writer().u16(0x1AD9).build())
                else -> sendResponse(seq, Ezsp.INVALID_COMMAND, byteArrayOf(0x35))
            }
        }
    }

    @Test fun capturesFullFormedNetworkAsOpenCoordinatorBackup() {
        val ncp = FakeEzspV8Ncp(formed = true)
        ncp.start()
        val logs = mutableListOf<String>()
        val raw = EzspCoordinatorBackup.capture({ ncp.transport }, log = { logs += it }, nowMs = { 1700000000000L })

        val json = JSONObject(raw)
        val meta = json.getJSONObject("metadata")
        assertEquals("zigpy/open-coordinator-backup", meta.getString("format"))
        assertEquals(1, meta.getInt("version"))
        assertFalse(meta.optBoolean("no_network", false))

        assertEquals("0807060504030201", json.getString("coordinator_ieee"))
        assertEquals("1a2b", json.getString("pan_id"))
        assertEquals("8877665544332211", json.getString("extended_pan_id"))
        assertEquals(15, json.getInt("channel"))
        assertEquals(5, json.getInt("security_level"))
        assertEquals(2, json.getInt("nwk_update_id"))

        val mask = json.getJSONArray("channel_mask")
        assertEquals(listOf(15, 20), (0 until mask.length()).map(mask::getInt))

        val nwk = json.getJSONObject("network_key")
        assertEquals("a0a1a2a3a4a5a6a7a8a9aaabacadaeaf", nwk.getString("key"))
        assertEquals(4, nwk.getInt("sequence_number"))
        // Unsigned 32-bit frame counter >= 2^31 stays positive!
        assertEquals(0x90001234L, nwk.getLong("frame_counter"))

        val tc = json.getJSONObject("tc_link_key")
        assertEquals("b0b1b2b3b4b5b6b7b8b9babbbcbdbebf", tc.getString("key"))
        assertEquals(42L, tc.getLong("tx_counter"))
        assertEquals(7L, tc.getLong("rx_counter"))

        val devs = json.getJSONArray("devices")
        assertEquals(1, devs.length())
        val d0 = devs.getJSONObject(0)
        assertEquals("8070605040302010", d0.getString("ieee_address"))
        assertEquals("1ad9", d0.getString("nwk_address"))
        assertEquals("c0c1c2c3c4c5c6c7c8c9cacbcccdcecf", d0.getJSONObject("link_key").getString("key"))

        // No secrets or device-unique identifiers ever logged.
        val allLogs = logs.joinToString("\n").lowercase()
        assertFalse(allLogs.contains("a0a1a2"))
        assertFalse(allLogs.contains("08070605"))
        assertFalse(allLogs.contains("1a2b"))
        assertTrue(allLogs.contains("channel 15"))
    }

    @Test fun recordsEmptyBackupWhenRadioHasNoNetworkFormed() {
        val ncp = FakeEzspV8Ncp(formed = false)
        ncp.start()
        val raw = EzspCoordinatorBackup.capture({ ncp.transport }, nowMs = { 1700000000000L })
        val json = JSONObject(raw)
        assertEquals("zigpy/open-coordinator-backup", json.getJSONObject("metadata").getString("format"))
        assertTrue(json.getJSONObject("metadata").getBoolean("no_network"))
        assertEquals("0807060504030201", json.getString("coordinator_ieee"))
        assertEquals(0, json.getJSONArray("devices").length())
    }

    @Test fun recognizesUncommissionedEzsp14() {
        val ncp = FakeEzspV8Ncp(formed = false, protocolVersion = 14)
        ncp.start()
        val backup = JSONObject(EzspCoordinatorBackup.capture({ ncp.transport }))
        assertTrue(backup.getJSONObject("metadata").getBoolean("no_network"))
    }

    @Test fun negotiatesHigherEzspVersionAutomatically() {
        val ncp = FakeEzspV8Ncp(formed = false, protocolVersion = 12)
        ncp.start()
        val raw = EzspCoordinatorBackup.capture({ ncp.transport })
        val json = JSONObject(raw)
        assertEquals(12, json.getJSONObject("stack_specific").getJSONObject("ezsp").getInt("protocol_version"))
    }
}
