/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ezsp

import dev.glassworks.radio.RadioReports
import dev.glassworks.radio.ZigbeeRouterHost
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Read-only backup of an EZSP v8+ Zigbee coordinator's network state over ASH/TCP (used on the NSPanel Pro 120
 * before the serial bridge opens beyond loopback, so SONOFF's original Zigbee network is preserved in root-only
 * storage before ZHA forms or takes over a network).
 *
 * Writes Open Coordinator Backup v1 JSON (`zigpy/open-coordinator-backup`), which zigpy / bellows can restore.
 * Never mutates the NCP (no `leaveNetwork`, no key writes, no configuration writes). Never logs keys, PAN IDs,
 * extended PAN IDs or IEEE addresses.
 */
object EzspCoordinatorBackup {
    private const val DESIRED_PROTOCOL = 8
    private const val MAX_KEY_TABLE = 256
    private const val UNKNOWN_NODE_ID = 0xFFFF

    /**
     * Connects to the NCP through [connect] (default: loopback TCP :6638), reads the active Zigbee network state
     * without modifying anything on the chip, and returns an Open Coordinator Backup v1 JSON string.
     */
    fun capture(
        connect: () -> EzspTransport = { ZigbeeRouterHost.tcp("127.0.0.1", RadioReports.ZIGBEE_TCP_PORT) },
        log: (String) -> Unit = {},
        nowMs: () -> Long = System::currentTimeMillis,
    ): String {
        val transport = connect()
        val link = AshLink(transport, log)
        try {
            val ezsp = EzspClient(link, log)
            var stackUp = false
            ezsp.onCallback = { id, p ->
                if (id == Ezsp.STACK_STATUS_HANDLER && p.isNotEmpty() && (p[0].toInt() and 0xFF) == Ezsp.NETWORK_UP) {
                    stackUp = true
                }
            }
            link.reset()
            var (proto, stackType, stackVer) = ezsp.version(desired = DESIRED_PROTOCOL)
            if (proto < 8) {
                throw EzspException("unsupported EZSP version $proto (need v8 or later)")
            }
            if (proto != DESIRED_PROTOCOL) {
                // Per UG100, a version mismatch leaves the NCP in legacy framing until a second `version(proto)` matches.
                val second = ezsp.version(desired = proto)
                proto = second.first; stackType = second.second; stackVer = second.third
            }
            if (stackType != Ezsp.STACK_TYPE_MESH) {
                throw EzspException("unexpected EZSP stack type $stackType")
            }

            val eui64 = ezsp.command(Ezsp.GET_EUI64)
            if (eui64.size < 8) throw EzspException("getEui64 returned ${eui64.size} bytes")
            val coordinatorIeee = eui64.copyOf(8).reversedArray().toHex()

            val stateBefore = ezsp.command(Ezsp.NETWORK_STATE).firstOrNull()?.toInt()?.and(0xFF) ?: Ezsp.NO_NETWORK
            var formed = stateBefore == Ezsp.JOINED_NETWORK
            if (!formed) {
                val result = ezsp.command(Ezsp.NETWORK_INIT, Ezsp.Writer().u16(0).build())
                // EZSP 14 migrated EmberStatus to a four-byte sl_status_t.
                val init = if (proto >= 14) {
                    if (result.size != 4) throw EzspException("truncated networkInit status")
                    when (Ezsp.Reader(result).u32()) {
                        0 -> Ezsp.SUCCESS
                        0x17 -> Ezsp.NOT_JOINED
                        else -> throw EzspException("networkInit failed")
                    }
                } else result.firstOrNull()?.toInt()?.and(0xFF) ?: -1
                when (init) {
                    Ezsp.SUCCESS -> {
                        val until = System.currentTimeMillis() + 10_000
                        while (!stackUp && System.currentTimeMillis() < until) {
                            ezsp.pollCallbacks(250)
                            if (!stackUp) {
                                val st = ezsp.command(Ezsp.NETWORK_STATE).firstOrNull()?.toInt()?.and(0xFF)
                                if (st == Ezsp.JOINED_NETWORK) stackUp = true
                            }
                        }
                        formed = stackUp
                        if (!formed) throw EzspException("networkInit succeeded but network did not come up")
                    }
                    Ezsp.NOT_JOINED -> formed = false
                    else -> throw EzspException("networkInit: ${Ezsp.statusName(init)}")
                }
            }

            val ezspMeta = JSONObject()
                .put("protocol_version", proto)
                .put("stack_version", "%04x".format(Locale.ROOT, stackVer))

            val metadata = JSONObject()
                .put("format", "zigpy/open-coordinator-backup")
                .put("version", 1)
                .put("source", "glassworks-ezsp-backup")
                .put("internal", JSONObject().put("creation_time", isoUtc(nowMs())))

            if (!formed) {
                metadata.put("no_network", true)
                log("radio backup: no Zigbee network formed on the chip (EZSP v$proto)")
                return JSONObject()
                    .put("metadata", metadata)
                    .put("stack_specific", JSONObject().put("ezsp", ezspMeta))
                    .put("coordinator_ieee", coordinatorIeee)
                    .put("devices", JSONArray())
                    .toString()
            }

            val nodeIdRaw = ezsp.command(Ezsp.GET_NODE_ID)
            val nodeId = if (nodeIdRaw.size >= 2) Ezsp.Reader(nodeIdRaw).u16() else 0

            val npRaw = ezsp.command(Ezsp.GET_NETWORK_PARAMETERS)
            val npReader = Ezsp.Reader(npRaw)
            val npStatus = npReader.u8()
            if (npStatus != Ezsp.SUCCESS) throw EzspException("getNetworkParameters: ${Ezsp.statusName(npStatus)}")
            val nodeType = npReader.u8()
            val params = Ezsp.NetworkParameters.read(npReader)

            ezspMeta.put("node_type", nodeType)
            ezspMeta.put("node_id", "%04x".format(Locale.ROOT, nodeId))
            ezspMeta.put("tx_power", params.radioTxPower.toByte().toInt())

            val secLevel = readConfigValue(ezsp, Ezsp.CONFIG_SECURITY_LEVEL) ?: 5

            val curSecRaw = ezsp.command(Ezsp.GET_CURRENT_SECURITY_STATE)
            val curSecReader = Ezsp.Reader(curSecRaw)
            val curSecStatus = curSecReader.u8()
            val curSecBitmask = if (curSecStatus == Ezsp.SUCCESS && curSecReader.remaining >= 10) curSecReader.u16() else 0
            val tcAddress = if (curSecStatus == Ezsp.SUCCESS && curSecReader.remaining >= 8) curSecReader.bytes(8) else ByteArray(8)
            if (curSecStatus == Ezsp.SUCCESS) {
                ezspMeta.put("security_state_bitmask", curSecBitmask)
            }

            val nwkKey = readKey(ezsp, Ezsp.KEY_CURRENT_NETWORK)
                ?: throw EzspException("getKey(CURRENT_NETWORK_KEY) failed")
            val tcLinkKey = readKey(ezsp, Ezsp.KEY_TRUST_CENTER_LINK)

            val keyTableSize = (readConfigValue(ezsp, Ezsp.CONFIG_KEY_TABLE_SIZE) ?: 0).coerceIn(0, MAX_KEY_TABLE)
            val devices = JSONArray()
            for (index in 0 until keyTableSize) {
                val entryRaw = ezsp.command(Ezsp.GET_KEY_TABLE_ENTRY, Ezsp.Writer().u8(index).build())
                val er = Ezsp.Reader(entryRaw)
                val st = er.u8()
                if (st == Ezsp.INDEX_OUT_OF_RANGE) break
                if (st != Ezsp.SUCCESS || er.remaining < 36) continue
                val ks = Ezsp.KeyStruct.read(er)
                if (isEmptyEui64(ks.partnerEui64)) continue
                val shortRaw = runCatching { ezsp.command(Ezsp.LOOKUP_NODE_ID_BY_EUI64, ks.partnerEui64) }.getOrNull()
                val shortId = if (shortRaw != null && shortRaw.size >= 2) Ezsp.Reader(shortRaw).u16() else UNKNOWN_NODE_ID
                val dev = JSONObject()
                    .put("ieee_address", ks.partnerEui64.reversedArray().toHex())
                    .put("is_child", false)
                    .put("link_key", JSONObject()
                        .put("key", ks.key.toHex())
                        .put("tx_counter", ks.outgoingFrameCounter)
                        .put("rx_counter", ks.incomingFrameCounter))
                if (shortId != UNKNOWN_NODE_ID) {
                    dev.put("nwk_address", "%04x".format(Locale.ROOT, shortId))
                }
                devices.put(dev)
            }

            val channelMask = JSONArray()
            for (ch in 11..26) {
                if ((params.channels and (1 shl ch)) != 0) channelMask.put(ch)
            }
            if (channelMask.length() == 0 && params.radioChannel in 11..26) {
                channelMask.put(params.radioChannel)
            }

            val nwkKeyJson = JSONObject()
                .put("key", nwkKey.key.toHex())
                .put("sequence_number", nwkKey.sequenceNumber)
                .put("frame_counter", nwkKey.outgoingFrameCounter)

            val root = JSONObject()
                .put("metadata", metadata)
                .put("stack_specific", JSONObject().put("ezsp", ezspMeta))
                .put("coordinator_ieee", coordinatorIeee)
                .put("pan_id", "%04x".format(Locale.ROOT, params.panId))
                .put("extended_pan_id", params.extendedPanId.reversedArray().toHex())
                .put("nwk_update_id", params.nwkUpdateId)
                .put("security_level", secLevel)
                .put("channel", params.radioChannel)
                .put("channel_mask", channelMask)
                .put("network_key", nwkKeyJson)
                .put("devices", devices)

            if (tcLinkKey != null) {
                val tcJson = JSONObject()
                    .put("key", tcLinkKey.key.toHex())
                    .put("tx_counter", tcLinkKey.outgoingFrameCounter)
                    .put("rx_counter", tcLinkKey.incomingFrameCounter)
                val partner = if (!isEmptyEui64(tcLinkKey.partnerEui64)) tcLinkKey.partnerEui64 else tcAddress
                if (!isEmptyEui64(partner)) {
                    tcJson.put("partner_ieee", partner.reversedArray().toHex())
                }
                root.put("tc_link_key", tcJson)
            }

            // Never log keys, PAN IDs, extended PAN IDs or IEEE addresses.
            log("radio backup: captured EZSP v$proto network (channel ${params.radioChannel}, ${devices.length()} link key(s))")
            return root.toString()
        } finally {
            link.close()
        }
    }

    private fun readConfigValue(ezsp: EzspClient, configId: Int): Int? {
        val raw = runCatching {
            ezsp.command(Ezsp.GET_CONFIGURATION_VALUE, Ezsp.Writer().u8(configId).build())
        }.getOrNull() ?: return null
        if (raw.size < 3) return null
        val r = Ezsp.Reader(raw)
        val st = r.u8()
        return if (st == Ezsp.SUCCESS) r.u16() else null
    }

    private fun readKey(ezsp: EzspClient, keyType: Int): Ezsp.KeyStruct? {
        val raw = runCatching {
            ezsp.command(Ezsp.GET_KEY, Ezsp.Writer().u8(keyType).build())
        }.getOrNull() ?: return null
        if (raw.size < 37) return null
        val r = Ezsp.Reader(raw)
        val st = r.u8()
        return if (st == Ezsp.SUCCESS) Ezsp.KeyStruct.read(r) else null
    }

    private fun isEmptyEui64(b: ByteArray): Boolean =
        b.all { it == 0.toByte() } || b.all { it == 0xFF.toByte() }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xFF) }

    private fun isoUtc(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(ms))
}
