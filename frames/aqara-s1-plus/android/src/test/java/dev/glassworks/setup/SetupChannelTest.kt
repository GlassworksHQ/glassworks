package dev.glassworks.setup

import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.dashboard.HomeLook
import dev.glassworks.dashboard.HomeScreen
import dev.glassworks.pane.SetupOp
import dev.glassworks.pane.SetupStep
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.glassworks.radio.RadioDefinition
import dev.glassworks.radio.ui.RadioStep
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.TimeUnit

/**
 * The app side of kiln/packages/setup-channel/src/channel.ts, against the simulated app in
 * kiln/packages/setup-channel/test/setup-channel.test.ts. The radio here is a fake step with the real
 * state shape (RadioDefinition.channelJson); SetupChannelStepsTest runs the real one.
 */
class SetupChannelTest {

    private val base = ChannelState(
        ip = "192.168.1.50",
        ha = ChannelState.Ha(discovered = "http://homeassistant.local:8123", url = "", signedIn = false,
            signinUrl = "http://192.168.1.50:8099/signin"),
    )

    /** What the fake radio step reports. */
    private data class Radio(val mode: String = "off", val status: String = "Off", val helper: Boolean = false, val allowed: String? = null)

    private class Fake(var state: ChannelState, var radio: Radio = Radio()) : SetupChannel.Backend {
        val calls = mutableListOf<String>()
        var radioError: String? = null
        var haError: String? = null
        val after = mutableListOf<String>()
        override fun state() = state
        var visible: Int? = null
        override fun state(firstDashboard: Int): ChannelState {
            visible = firstDashboard
            return state
        }
        override fun setHa(url: String): SetupChannel.Change {
            calls += "set_ha $url"
            if (haError != null) return SetupChannel.Change(error = haError)
            state = state.copy(ha = state.ha.copy(url = url))
            return SetupChannel.Change(afterReply = { after += "reload $url" })
        }
        override fun setDashboard(dashboard: String, engine: DisplayEngine?): SetupChannel.Change {
            calls += "set_dashboard $dashboard"
            if (haError != null) return SetupChannel.Change(error = haError)
            state = state.copy(ha = state.ha.copy(dashboard = dashboard, engine = engine?.wire ?: state.ha.engine))
            return SetupChannel.Change(afterReply = { after += "dashboard $dashboard" })
        }

        override fun installShards(ids: List<String>): String? {
            calls += "install ${ids.joinToString()}"
            return null
        }
        var disconnected = false
        override fun disconnected() { disconnected = true }

        val step = object : SetupStep {
            override val id = "radio"
            override val title = "Radio"
            override val reason = "radio mode not chosen"
            override fun done() = false
            override fun channelState() = RadioDefinition.channelJson(radio.mode, radio.status, radio.helper, radio.allowed)
            override val ops = mapOf(
                "set_mode" to SetupOp { r ->
                    val id = r.optString("mode", "")
                    if (id !in RADIO_MODES) return@SetupOp "Unknown radio mode '$id'."
                    calls += "set_radio $id"
                    radioError ?: run { radio = radio.copy(mode = id); null }
                },
                "set_allow" to SetupOp { r ->
                    val text = r.optString("allow", "")
                    calls += "set_radio_allow $text"
                    if (text == "bad") "Not an IP address or CIDR: “bad”."
                    else { radio = radio.copy(allowed = text.ifEmpty { "192.0.2.10" }); null }
                },
            )
            override val legacyOps = mapOf("set_radio" to "set_mode", "set_radio_allow" to "set_allow")
            override fun screen(context: android.content.Context, host: dev.glassworks.pane.SetupHost) = throw UnsupportedOperationException()
        }

        override fun armPairing(): String? { calls += "arm"; return null }

        var networks = listOf(WifiNetwork("Example-WiFi", -50, true))
        var radioLocked = false
        override fun wifiRadioLocked() = radioLocked
        var beforeHotspot: List<WifiNetwork>? = null
        override fun hotspotNetworks() = beforeHotspot
        override fun scanWifi(): List<WifiNetwork> { calls += "scan"; return networks }
        override fun joinWifi(ssid: String, password: String): SetupChannel.Change {
            calls += "join $ssid"
            return SetupChannel.Change(afterReply = { after += "joined $ssid" })
        }

        fun channel(wifiOnly: () -> Boolean = { false }, mayChange: () -> Boolean = { true }) = SetupChannel(this, listOf(step), mayChange = mayChange, wifiOnly = wifiOnly)
    }

    /** With a settings PIN the page's code alone changes the Wi-Fi, which gets a panel back online, and nothing else. */
    @Test
    fun withAPinOnlyWifiChanges() {
        val f = Fake(base)
        val c = f.channel(wifiOnly = { true })
        val all = listOf(SetupChannel.HA_SET_URL, "set_ha", SetupChannel.HA_SET_DASHBOARD, SetupChannel.PAIRING_ARM, SetupChannel.PANES_SET, SetupChannel.SHARDS_INSTALL, "radio.set_mode", "radio.nothing")
        for (op in all) {
            val (r, after) = c.handle(JSONObject().put("id", 1).put("op", op).put("url", "http://192.0.2.66:8123").put("mode", "zigbee").toString())
            assertFalse(op, JSONObject(r).getBoolean("ok"))
            assertTrue(r, "locked with a PIN" in JSONObject(r).getString("error"))
            assertNull(op, after)
        }
        assertEquals(emptyList<String>(), f.calls)
        assertTrue(JSONObject(c.handle("""{"id":2,"op":"state"}""").first).getBoolean("ok"))
        assertTrue(JSONObject(c.handle("""{"id":3,"op":"wifi.scan"}""").first).getBoolean("ok"))
        assertTrue(JSONObject(c.handle("""{"id":4,"op":"wifi.join","ssid":"Example Wi-Fi","password":"made-up-word"}""").first).getBoolean("ok"))
        assertEquals("the code comes first", "Pair with the panel first: enter the code it shows.",
            JSONObject(f.channel(wifiOnly = { true }, mayChange = { false }).handle("""{"id":5,"op":"wifi.scan"}""").first).getString("error"))
    }

    @Test
    fun stateJsonHasTheSetupStateShape() {
        val o = JSONObject(Fake(base).channel().handle("""{"id":1,"op":"state"}""").first).getJSONObject("state")
        assertEquals(setOf("ip", "ha", "online", "radio"), o.keyNames())
        assertEquals(false, o.get("online"))
        assertEquals("192.168.1.50", o.getString("ip"))
        val ha = o.getJSONObject("ha")
        assertEquals(setOf("discovered", "url", "signedIn", "signinUrl"), ha.keyNames())
        assertTrue(ha.get("signedIn") is Boolean)
        assertEquals("", ha.getString("url"))
        val radio = o.getJSONObject("radio")
        assertEquals(setOf("mode", "status", "options", "helper"), radio.keyNames())
        assertTrue(radio.get("helper") is Boolean)
        assertTrue(radio.get("status") is String)
        val opts = radio.getJSONArray("options")
        assertEquals(
            listOf("off", "zigbee_tcp", "thread", "zigbee_router", "thread_router"),
            (0 until opts.length()).map { opts.getJSONObject(it).getString("id") },
        )
        for (i in 0 until opts.length()) {
            val opt = opts.getJSONObject(i)
            val id = opt.getString("id")
            assertTrue(opt.getString("label").isNotEmpty() && opt.getString("detail").isNotEmpty())
            // `experimental` only where true (optional in RadioOption): no mode is experimental now.
            assertFalse(opt.has("experimental"))
            if (id.endsWith("_router")) assertEquals(true, opt.get("repeater")) else assertFalse(opt.has("repeater"))
        }
    }

    @Test
    fun optionalFieldsAreLeftOutWhenUnknown() {
        val bare = ChannelState(null, ChannelState.Ha(null, "", false, null)).toJson()
        assertEquals(setOf("ha", "online"), bare.keyNames())
        assertEquals(setOf("url", "signedIn"), bare.getJSONObject("ha").keyNames())
    }

    /** Kiln tells a panel with IPv6 alone from an offline one by exactly this (#5224). An older Kiln reads only the link. */
    @Test
    fun aPanelWithoutIPv4IsOnlineAndHasNoSignInLink() {
        val ha = "http://homeassistant.local:8123"
        fun said(online: Boolean) =
            ChannelState(null, ChannelState.Ha(null, ha, false, ChannelState.signinUrl(null, ha)), online = online).toJson()
        for (online in listOf(true, false)) {
            assertEquals(setOf("ha", "online"), said(online).keyNames())
            assertEquals(online, said(online).get("online"))
            assertEquals(setOf("url", "signedIn"), said(online).getJSONObject("ha").keyNames())
        }
    }

    /** An app that doesn't know leaves it out, as every app before it did: Kiln then claims neither. */
    @Test
    fun saysWhetherHomeAssistantAddedThePanel() {
        fun ha(added: Boolean?) = ChannelState(null, ChannelState.Ha(null, "", true, null, added = added)).toJson().getJSONObject("ha")
        assertEquals(true, ha(true).get("added"))
        assertEquals(false, ha(false).get("added"))
        assertFalse(ha(null).has("added"))
    }

    @Test
    fun saysWhetherTheScreenTakesATap() {
        val ha = ChannelState.Ha(null, "", false, null)
        assertEquals(false, ChannelState(null, ha, touch = false).toJson().get("touch"))
        assertEquals(true, ChannelState(null, ha, touch = true).toJson().get("touch"))
    }

    @Test
    fun channelOffersThePanelsOptions() {
        val opts = RadioDefinition.channelOptions()
        val ids = (0 until opts.length()).map { opts.getJSONObject(it).getString("id") }
        assertEquals(RadioStep.OPTIONS.map { it.mode.id }, ids)
        assertEquals(RadioStep.OPTIONS.map { it.title }, (0 until opts.length()).map { opts.getJSONObject(it).getString("label") })
        assertTrue(RadioStep.COMING_SOON.none { s -> s.mode.id in ids })
    }

    @Test
    fun noSecretsInTheState() {
        val s = Fake(base).channel().handle("""{"op":"state"}""").first.lowercase()
        for (w in listOf("token", "key", "password", "psk", "secret")) assertFalse(w, w in s)
    }

    private val join = """{"id":7,"op":"wifi.join","ssid":"Example-WiFi","password":"correct horse"}"""

    @Test
    fun wifiScanAnswersWithTheNetworksOnlyOncePaired() {
        val f = Fake(base)
        assertEquals(SetupChannel.NOT_PAIRED, JSONObject(f.channel { false }.handle("""{"id":1,"op":"wifi.scan"}""").first).getString("error"))
        assertTrue("an unpaired browser doesn't make the panel scan", "scan" !in f.calls)
        val r = JSONObject(f.channel().handle("""{"id":2,"op":"wifi.scan"}""").first)
        assertTrue(r.getBoolean("ok"))
        val n = r.getJSONArray("networks").getJSONObject(0)
        assertEquals("Example-WiFi", n.getString("ssid"))
        assertEquals(-50, n.getInt("rssi"))
        assertEquals(true, n.get("secure"))
        assertTrue(r.has("state"))
    }

    @Test
    fun whileTheHotspotRunsTheScanIsTheOneFromBeforeIt() {
        val f = Fake(base).apply { beforeHotspot = listOf(WifiNetwork("Example-Before", -60, true)) }
        val n = JSONObject(f.channel().handle("""{"id":1,"op":"wifi.scan"}""").first).getJSONArray("networks")
        assertEquals("Example-Before", n.getJSONObject(0).getString("ssid"))
        assertTrue("no fresh scan: the radio can't while it is the access point", "scan" !in f.calls)
    }

    @Test
    fun wifiJoinRunsAfterTheReplySoTheBrowserHearsItFirst() {
        val f = Fake(base)
        val (reply, after) = f.channel().handle(join)
        assertTrue(JSONObject(reply).getBoolean("ok"))
        assertEquals(emptyList<String>(), f.after)
        after!!()
        assertEquals(listOf("joined Example-WiFi"), f.after)
    }

    @Test
    fun wifiJoinIsRefusedWhileThePanelIsOnANetworkOrUnpaired() {
        val online = Fake(base.copy(online = true))
        assertEquals(SetupChannel.ON_A_NETWORK, JSONObject(online.channel().handle(join).first).getString("error"))
        val unpaired = Fake(base)
        assertEquals(SetupChannel.NOT_PAIRED, JSONObject(unpaired.channel { false }.handle(join).first).getString("error"))
        assertTrue(online.calls.none { it.startsWith("join") } && unpaired.calls.none { it.startsWith("join") })
    }

    @Test
    fun wifiJoinIsRefusedBeforeTheReplyWhenTheRadioIsOffAndLocked() {
        val f = Fake(base).apply { radioLocked = true }
        val (reply, after) = f.channel().handle(join)
        assertEquals(SetupChannel.WIFI_OFF, JSONObject(reply).getString("error"))
        assertNull("nothing runs after the reply", after)
        assertTrue(f.calls.none { it.startsWith("join") })
    }

    @Test
    fun wifiJoinChecksTheNameAndPassword() {
        val f = Fake(base)
        fun err(ssid: String, password: String) = JSONObject(f.channel().handle(
            JSONObject().put("id", 1).put("op", "wifi.join").put("ssid", ssid).put("password", password).toString()).first).optString("error", "")
        assertTrue(err("", "correct horse").isNotEmpty())
        assertTrue(err("x".repeat(33), "correct horse").isNotEmpty())
        assertEquals("a WPA3 or WEP key may be short: the provisioner checks it", "", err("Example-WiFi", "seven77"))
        assertTrue(err("Example-WiFi", "x".repeat(64)).isNotEmpty())
        assertTrue(err("Example-WiFi", "0123456789abcdef".repeat(4) + "0").isNotEmpty())
        assertTrue("63 characters, but 64 bytes in UTF-8", err("Example-WiFi", "é" + "x".repeat(62)).isNotEmpty())
        assertTrue("64 digits, but not ASCII hex", err("Example-WiFi", "\uFF10".repeat(64)).isNotEmpty())
        assertEquals("63 bytes is the longest passphrase", "", err("Example-WiFi", "x".repeat(63)))
        assertEquals("", err("Example-WiFi", ""))
        assertEquals("", err("Example-WiFi", "0123456789abcdef".repeat(4)))
        assertEquals(List(4) { "join Example-WiFi" }, f.calls)
    }

    @Test
    fun theWifiPasswordIsNeverLoggedNorSentBack() {
        val logged = mutableListOf<String>()
        val f = Fake(base)
        val reply = SetupChannel(f, listOf(f.step), log = { logged += it }).handle(join).first
        assertFalse("correct horse" in reply)
        assertTrue(logged.isNotEmpty() && logged.none { "correct horse" in it || "Example-WiFi" in it })
    }

    @Test
    fun theNetworkListHasEachNameOnceStrongestFirst() {
        val got = WifiNetwork.list(listOf(
            WifiNetwork("Example-A", -70, true), WifiNetwork("Example-B", -40, false),
            WifiNetwork("Example-A", -55, true), WifiNetwork("", -30, true),
        ))
        assertEquals(listOf(WifiNetwork("Example-B", -40, false), WifiNetwork("Example-A", -55, true)), got)
    }

    @Test
    fun rules() {
        assertEquals("http://10.0.0.5:8099/signin", ChannelState.signinUrl("10.0.0.5", "http://ha:8123"))
        assertNull(ChannelState.signinUrl(null, "http://ha:8123"))
        assertNull(ChannelState.signinUrl("10.0.0.5", ""))
        assertEquals("http://ha:8123", ChannelState.discovered("http://ha:8123", "mdns"))
        assertEquals("http://ha:8123", ChannelState.discovered("http://ha:8123", "esphome"))
        assertNull(ChannelState.discovered("http://ha:8123", "manual"))
        assertNull(ChannelState.discovered("", "mdns"))
        // Same cases as channel.ts validHaUrl.
        assertTrue(ChannelState.validHaUrl("http://homeassistant.local:8123"))
        assertTrue(ChannelState.validHaUrl("https://ha.example.com/dash"))
        assertTrue(ChannelState.validHaUrl("http://my_ha:8123"))
        assertFalse(ChannelState.validHaUrl("homeassistant.local"))
        assertFalse(ChannelState.validHaUrl("http://x'; reboot"))
        assertFalse(ChannelState.validHaUrl("ftp://ha.local"))
        assertFalse(ChannelState.validHaUrl("http://"))
    }

    // ---- requests

    private fun reply(c: SetupChannel, line: String): JSONObject = JSONObject(c.handle(line).first)

    @Test
    fun setRadioAllowAndTheAllowedField() {
        val fake = Fake(base)
        val c = fake.channel()
        assertFalse(reply(c, """{"id":1,"op":"state"}""").getJSONObject("state").getJSONObject("radio").has("allowed"))
        val r = reply(c, """{"id":2,"op":"set_radio_allow","allow":"198.51.100.23"}""")
        assertTrue(r.getBoolean("ok"))
        assertEquals("198.51.100.23", r.getJSONObject("state").getJSONObject("radio").getString("allowed"))
        val bad = reply(c, """{"id":3,"op":"set_radio_allow","allow":"bad"}""")
        assertFalse(bad.getBoolean("ok"))
        assertTrue(bad.getString("error").startsWith("Not an IP address"))
        // missing "allow" = "" = back to automatic (Home Assistant only)
        assertTrue(reply(c, """{"id":4,"op":"set_radio_allow"}""").getBoolean("ok"))
        assertEquals(listOf("set_radio_allow 198.51.100.23", "set_radio_allow bad", "set_radio_allow "), fake.calls)
    }

    @Test
    fun stateAndSetHaRoundTripIdsEchoed() {
        val fake = Fake(base)
        val c = fake.channel()
        val r1 = reply(c, """{"id":1,"op":"state"}""")
        assertEquals(1, r1.getInt("id"))
        assertTrue(r1.getBoolean("ok"))
        assertEquals("http://homeassistant.local:8123", r1.getJSONObject("state").getJSONObject("ha").getString("discovered"))
        val (line, after) = c.handle("""{"id":2,"op":"set_ha","url":"http://ha.local:8123"}""")
        val r2 = JSONObject(line)
        assertEquals(2, r2.getInt("id"))
        assertEquals("http://ha.local:8123", r2.getJSONObject("state").getJSONObject("ha").getString("url"))
        assertEquals(listOf("set_ha http://ha.local:8123"), fake.calls)
        assertTrue(fake.after.isEmpty()) // runs only after the reply is written
        after!!()
        assertEquals(listOf("reload http://ha.local:8123"), fake.after)
        assertEquals("abc", reply(c, """{"id":"abc","op":"state"}""").getString("id"))
    }

    @Test
    fun bothNamesForSettingTheDashboardUrlKeepTheViewPath() {
        val url = "https://homeassistant.local:8123/lovelace/0"
        for (op in listOf("ha.set_url", "set_ha")) {
            val fake = Fake(base)
            val (line, after) = fake.channel().handle("""{"id":1,"op":"$op","url":"$url"}""")
            assertTrue(line, JSONObject(line).getBoolean("ok"))
            assertEquals(listOf("set_ha $url"), fake.calls)
            assertTrue(fake.after.isEmpty())
            requireNotNull(after).invoke()
            assertEquals(listOf("reload $url"), fake.after)
        }
    }

    @Test
    fun errorsAreOkFalseWithAReason() {
        val fake = Fake(base)
        val c = fake.channel()
        reply(c, """{"id":3,"op":"set_ha","url":"homeassistant.local"}""").let {
            assertEquals(3, it.getInt("id")); assertFalse(it.getBoolean("ok")); assertTrue(it.getString("error").contains("web address"))
            assertFalse(it.has("state"))
        }
        fake.haError = "Couldn't save that address. Try again."
        assertEquals(fake.haError, reply(c, """{"id":4,"op":"set_ha","url":"http://ha:8123"}""").getString("error"))
        fake.radioError = "Zigbee coordinator (TCP) needs the root helper (init service s1kiosk_radio is not installed)."
        reply(c, """{"id":5,"op":"set_radio","mode":"zigbee_tcp"}""").let {
            assertEquals(5, it.getInt("id")); assertFalse(it.getBoolean("ok")); assertTrue(it.getString("error").contains("root helper"))
        }
        assertFalse(reply(c, """{"id":6,"op":"set_radio","mode":"zigbee_router"}""").getBoolean("ok")) // backend refuses
        assertFalse(reply(c, """{"id":7,"op":"set_radio","mode":"nonsense"}""").getBoolean("ok"))      // never reaches it
        assertEquals(listOf("set_ha http://ha:8123", "set_radio zigbee_tcp", "set_radio zigbee_router"), fake.calls)
        reply(c, """{"id":8,"op":"reboot"}""").let { assertEquals(8, it.getInt("id")); assertFalse(it.getBoolean("ok")) }
        reply(c, "not json").let { assertFalse(it.has("id")); assertFalse(it.getBoolean("ok")) }
    }

    @Test
    fun setRadioOk() {
        val fake = Fake(base, Radio(helper = true))
        val r = reply(fake.channel(), """{"id":9,"op":"set_radio","mode":"zigbee_tcp"}""")
        assertTrue(r.getBoolean("ok"))
        assertEquals("zigbee_tcp", r.getJSONObject("state").getJSONObject("radio").getString("mode"))
    }

    @Test
    fun pushesOnlyChangesAfterTheClientSawTheState() {
        val fake = Fake(base)
        val c = fake.channel()
        assertNull(c.pushIfChanged()) // nothing before the first state
        reply(c, """{"id":1,"op":"state"}""")
        assertNull(c.pushIfChanged())
        fake.state = base.copy(ha = base.ha.copy(signedIn = true))
        val ev = JSONObject(c.pushIfChanged()!!)
        assertEquals("state", ev.getString("event"))
        assertFalse(ev.has("id"))
        assertTrue(ev.getJSONObject("state").getJSONObject("ha").getBoolean("signedIn"))
        assertNull(c.pushIfChanged())
    }

    // ---- over streams

    /** Delivers [data] in small pieces, like a socket. */
    private class Chunked(private val data: ByteArray, private val size: Int = 7) : InputStream() {
        private var p = 0
        override fun read(): Int = if (p < data.size) data[p++].toInt() and 0xff else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (p >= data.size) return -1
            val n = minOf(len, size, data.size - p)
            System.arraycopy(data, p, b, off, n)
            p += n
            return n
        }
    }

    private fun lines(out: ByteArrayOutputStream) = out.toString("UTF-8").split("\n").filter { it.isNotEmpty() }.map(::JSONObject)

    @Test
    fun servesRequestsInOrderFromSplitChunks() {
        val fake = Fake(base)
        val input = ("""{"id":1,"op":"state"}""" + "\r\n\n" + """{"id":2,"op":"set_ha","url":"http://ha.local:8123"}""" + "\n" +
            """{"id":3,"op":"set_radio","mode":"thread"}""" + "\n").toByteArray()
        val out = ByteArrayOutputStream()
        fake.channel().serve(Chunked(input), out, pollMs = 10)
        val got = lines(out)
        assertEquals(listOf(1, 2, 3), got.map { it.getInt("id") })
        assertTrue(got.all { it.getBoolean("ok") })
        assertEquals("thread", got[2].getJSONObject("state").getJSONObject("radio").getString("mode"))
        assertEquals(listOf("reload http://ha.local:8123"), fake.after)
    }

    @Test
    fun pushesStateEventsWhileConnected() {
        val fake = Fake(base)
        val toApp = PipedOutputStream()
        val input = PipedInputStream(toApp)
        val out = ByteArrayOutputStream() // synchronized: written by serve, read here
        val t = Thread { fake.channel().serve(input, out, pollMs = 10) }.apply { start() }
        toApp.write(("""{"id":1,"op":"state"}""" + "\n").toByteArray()); toApp.flush()
        waitFor { lines(out).size == 1 }
        fake.radio = fake.radio.copy(status = "ok Zigbee coordinator (TCP)")
        waitFor { lines(out).size == 2 }
        toApp.close()
        t.join(TimeUnit.SECONDS.toMillis(5))
        assertFalse(t.isAlive)
        val got = lines(out)
        assertEquals(2, got.size)
        assertEquals("state", got[1].getString("event"))
        assertEquals("ok Zigbee coordinator (TCP)", got[1].getJSONObject("state").getJSONObject("radio").getString("status"))
    }

    @Test
    fun dropsOverlongLines() {
        val got = mutableListOf<String>()
        val big = "x".repeat(SetupChannel.MAX_LINE + 10)
        SetupChannel.splitLines(Chunked(("$big\n{\"id\":1}\n").toByteArray(), 1000)) { got += it }
        assertEquals(listOf("{\"id\":1}"), got)
    }

    @Test
    fun namespacedOpsAndTheOldNamesDoTheSame() {
        val fake = Fake(base)
        val c = fake.channel()
        assertTrue(reply(c, """{"id":1,"op":"ha.set_url","url":"http://ha.local:8123"}""").getBoolean("ok"))
        assertTrue(reply(c, """{"id":2,"op":"radio.set_mode","mode":"thread"}""").getBoolean("ok"))
        assertTrue(reply(c, """{"id":3,"op":"set_radio","mode":"off"}""").getBoolean("ok"))
        assertTrue(reply(c, """{"id":4,"op":"radio.set_allow","allow":"192.0.2.30"}""").getBoolean("ok"))
        assertEquals(listOf("set_ha http://ha.local:8123", "set_radio thread", "set_radio off", "set_radio_allow 192.0.2.30"), fake.calls)
        // Only `<step>.<op>` and the declared old names: a bare op name is not one.
        assertFalse(reply(c, """{"id":5,"op":"set_mode","mode":"off"}""").getBoolean("ok"))
    }

    /** [steps] through SetupFlow.usable, as the app gathers them: the ids kept, and what was logged. */
    private fun usable(vararg steps: SetupStep): Pair<List<String>, List<String>> {
        val log = mutableListOf<String>()
        return SetupFlow.usable(steps.toList(), log::add).map { it.id } to log
    }

    @Test
    fun aStepCannotTakeACoreKey() {
        val fake = Fake(base)
        // A core step's id, a key of the core's state, or an earlier step's: left out and logged, never a crash.
        for (id in listOf("ha", "ip", "wifi", "signin", "done")) {
            val (kept, log) = usable(object : SetupStep by fake.step { override val id = id })
            assertEquals(id, emptyList<String>(), kept)
            assertTrue(log.toString(), log.single().contains("'$id'"))
        }
        assertEquals(listOf("radio"), usable(fake.step, fake.step).first)
    }

    @Test
    fun anOldNameCannotTakeACoreRequest() {
        val fake = Fake(base)
        for (core in listOf("set_ha", "ha.set_url", "state")) {
            val greedy = object : SetupStep by fake.step { override val legacyOps = mapOf(core to "set_mode") }
            val (kept, log) = usable(greedy)
            assertEquals(core, emptyList<String>(), kept)
            assertTrue(log.toString(), log.single().contains(core))
        }
        val other = object : SetupStep by fake.step {
            override val id = "camera"
            override val legacyOps = mapOf("set_radio" to "set_mode") // the radio's old name, taken twice
        }
        val (kept, log) = usable(fake.step, other)
        assertEquals(listOf("radio"), kept)
        assertTrue(log.toString(), log.single().contains("set_radio"))
        // The radio's own old names are fine, and set_ha still reaches the core.
        val c = fake.channel()
        assertTrue(reply(c, """{"id":1,"op":"set_ha","url":"http://ha.local:8123"}""").getBoolean("ok"))
        assertEquals(listOf("set_ha http://ha.local:8123"), fake.calls)
    }

    private fun JSONObject.keyNames(): Set<String> = keys().asSequence().toSet()

    private companion object {
        val RADIO_MODES = RadioStep.OPTIONS.map { it.mode.id }
    }

    private fun waitFor(cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out")
            Thread.sleep(10)
        }
    }

    /** Every request a client can send, by every name it has. */
    private val everyOp = listOf(
        """{"id":1,"op":"ha.set_url","url":"http://192.0.2.20:8123"}""", """{"id":2,"op":"set_ha","url":"http://192.0.2.20:8123"}""",
        """{"id":3,"op":"radio.set_mode","mode":"zigbee_tcp"}""", """{"id":4,"op":"set_radio","mode":"zigbee_tcp"}""",
        """{"id":5,"op":"radio.set_allow","allow":"any"}""", """{"id":6,"op":"set_radio_allow","allow":"any"}""",
        """{"id":7,"op":"pairing.arm"}""",
    )

    @Test
    fun withoutPairingOnlyTheStateAnswers() {
        val fake = Fake(base)
        val ch = fake.channel { false }
        assertTrue(JSONObject(ch.handle("""{"id":0,"op":"state"}""").first).getBoolean("ok"))
        for (line in everyOp) {
            val (r, after) = ch.handle(line)
            val o = JSONObject(r)
            assertFalse(line, o.getBoolean("ok"))
            assertEquals(line, SetupChannel.NOT_PAIRED, o.getString("error"))
            assertNull(after)
        }
        assertEquals(emptyList<String>(), fake.calls)
    }

    @Test
    fun overUsbEveryRequestRunsAsBefore() {
        val fake = Fake(base)
        val ch = fake.channel()
        for (line in everyOp) assertTrue(line, JSONObject(ch.handle(line).first).getBoolean("ok"))
        assertEquals(listOf("set_ha http://192.0.2.20:8123", "set_ha http://192.0.2.20:8123", "set_radio zigbee_tcp", "set_radio zigbee_tcp",
            "set_radio_allow any", "set_radio_allow any", "arm"), fake.calls)
    }

    @Test
    fun pairingArmAnswersWithTheStateOrWhyNot() {
        val o = JSONObject(Fake(base).channel().handle("""{"id":9,"op":"pairing.arm"}""").first)
        assertTrue(o.getBoolean("ok"))
        assertTrue(o.has("state"))
        val old = object : SetupChannel.Backend {
            override fun state() = base
            override fun setHa(url: String) = SetupChannel.Change()
        }
        val r = JSONObject(SetupChannel(old).handle("""{"id":9,"op":"pairing.arm"}""").first)
        assertFalse(r.getBoolean("ok"))
    }

    @Test fun onlyAPairedPickerCanMoveThePreviewWindow() {
        val fake = Fake(base)
        val request = """{"id":1,"op":"state","firstDashboard":23}"""
        reply(fake.channel { false }, request)
        reply(fake.channel(wifiOnly = { true }), request)
        assertNull(fake.visible)
        reply(fake.channel(), request)
        assertEquals(23, fake.visible)
    }

    @Test fun onlyBoundedCardKindsByPositionCrossThePairedChannel() {
        val config = JSONObject("""{"views":[{"title":"Private view","cards":[
            {"type":"picture-entity","entity":"camera.private","image":"https://homeassistant.local/private.jpg"},
            {"type":"custom:private-graph","name":"Secret name","value":84729,"access_token":"not-for-kiln"},
            {"type":"thermostat","entity":"climate.private"}]}]}""")
        val ha = ChannelState.Ha(null, "", true, null, dashboards = listOf("Default", "Room", "Empty", "Strategy", "Denied"))
        val fake = Fake(ChannelState(null, ha))
        val channel = fake.channel()
        val request = """{"id":1,"op":"state"}"""
        val initial = reply(channel, request).getJSONObject("state")
        assertFalse(initial.getJSONObject("ha").has("outlines"))
        fake.state = fake.state.copy(ha = ha.copy(previews = DashboardPreviews(mapOf("Room" to DashboardOutline.of(config)!!), look, HomeScreen(960, 480))))
        val event = JSONObject(channel.pushIfChanged()!!)
        assertEquals("state", event.getString("event"))
        initial.getJSONObject("ha").put("previews", JSONObject("""{"screen":[960,480],"sidebar":false,"views":{"1":{"form":"m","most":4,"groups":["1paf","1gof","1dcf"]}},
            "look":{"page":"#111111","card":"#1c1c1c","header":"#101e24","text":"#e1e1e1","headerText":"#e1e1e1","primary":"#009ac7","accent":"#ff9800","climate":"#f59e5b"}}"""))
        // What a Kiln from before 1.3.0 reads.
        initial.getJSONObject("ha").put("outlines", JSONObject("""{"1":["p","g","d"]}"""))
        assertEquals(initial.toString(), event.getJSONObject("state").toString())
        reply(fake.channel { false }, request).getJSONObject("state").getJSONObject("ha").let { assertFalse(it.has("outlines") || it.has("previews")) }
        val names = (1..30).map { "Room $it" }
        val tiles = List(60) { """{"type":"tile","entity":"light.private_$it","name":"Secret $it"}""" }
        val full = DashboardOutline.of(JSONObject("""{"views":[{"sections":[${tiles.chunked(12).joinToString(",") { """{"cards":[${it.joinToString(",")}]}""" }}]}]}"""))!!
        val outlines = names.associateWith { full } + mapOf("Room 1" to DashboardOutline.STAND_IN)
        fake.state = fake.state.copy(ha = ha.copy(dashboards = names, previews = DashboardPreviews(outlines, look)))
        val sent = reply(channel, request).getJSONObject("state").getJSONObject("ha")
        val views = sent.getJSONObject("previews").getJSONObject("views")
        assertEquals("the default and a window of 16", 17, views.length())
        for (i in 0..16) views.getJSONObject("$i").getJSONArray("groups").let { g ->
            assertTrue((0 until g.length()).all { GROUP.matches(g.getString(it)) } && (0 until g.length()).sumOf { (g.getString(it).length - 1) / 3 } <= 24)
        }
        assertFalse("the old letters have none for a blank card", sent.getJSONObject("outlines").has("0"))
        assertEquals(List(3) { "222222" }, sent.getJSONObject("outlines").getJSONArray("1").let { c -> List(c.length()) { c.getString(it) } })
        assertTrue(sent.getJSONObject("previews").toString().length < 4_000)
        assertFalse("ecret" in sent.toString() || "rivate" in sent.toString())
    }

    /** kiln/apps/kiln/src/setup/outline.ts reads just this. */
    private val GROUP = Regex("[1-4](?:[htglpxdwmrb][lvcmkspawno][1-9a-zA-N]){1,24}")
    private val look = HomeLook.of(null, null, night = true)

    @Test fun setupCarriesModeAndOnlyKnownOpeningViewResults() {
        val ha = base.ha.copy(signedIn = true, dashboards = listOf("Default", "Kitchen", "Climate", "Energy"),
            engine = "browser", compatibility = mapOf("Kitchen" to 0, "Climate" to 2, "Energy" to -1))
        val fake = Fake(base.copy(ha = ha))
        val c = fake.channel()
        val before = reply(c, """{"id":1,"op":"state"}""").getJSONObject("state").getJSONObject("ha")
        assertEquals("browser", before.getString("engine"))
        val checks = before.getJSONObject("compatibility")
        assertFalse(checks.has("Default"))
        assertEquals(0, checks.getInt("Kitchen"))
        assertEquals(2, checks.getInt("Climate"))
        assertEquals(-1, checks.getInt("Energy"))
        val response = reply(c, """{"id":2,"op":"ha.set_dashboard","dashboard":"Default","engine":"vitro"}""")
        assertEquals("vitro", response.getJSONObject("state").getJSONObject("ha").getString("engine"))
    }

    @Test fun shardsGoThroughThePairingGateAndFinishBeforeDisconnect() {
        val offer = dev.glassworks.PanelExtensions.Offer("photos", "Photos", "Show a clock", listOf("network"))
        val fake = Fake(base.copy(shards = listOf(offer)))
        val c = fake.channel()
        val state = reply(c, """{"id":1,"op":"state"}""").getJSONObject("state")
        val photo = state.getJSONArray("shards").getJSONObject(0)
        assertEquals(setOf("id", "name", "description", "uses"), photo.keyNames())
        val request = """{"id":2,"op":"shards.install","ids":["photos"]}"""
        assertEquals(SetupChannel.NOT_PAIRED, reply(fake.channel { false }, request).getString("error"))
        for (ids in listOf("[]", "[1]", "[null]", """["photos","photos"]""", """["photos",false]""")) {
            assertFalse(reply(c, """{"id":3,"op":"shards.install","ids":$ids}""").getBoolean("ok"))
        }
        assertTrue(fake.calls.isEmpty())
        val out = ByteArrayOutputStream()
        c.serve((request + "\n").byteInputStream(), out)
        assertTrue(JSONObject(out.toString()).getBoolean("ok"))
        assertEquals(listOf("install photos"), fake.calls)
        assertTrue(fake.disconnected)
    }

    @Test fun invalidEngineDoesNotApplyTheDashboard() {
        val fake = Fake(base)
        assertFalse(reply(fake.channel(), """{"id":1,"op":"ha.set_dashboard","dashboard":"Default","engine":"unknown"}""").getBoolean("ok"))
        assertTrue(fake.calls.isEmpty())
    }

    @Test
    fun dashboardsAndSetDashboardRoundTrip() {
        val withDash = base.copy(ha = base.ha.copy(signedIn = true, dashboards = listOf("Default", "Tablet", "Energy"), dashboard = "Default"))
        val fake = Fake(withDash)
        val c = fake.channel()
        val s = reply(c, """{"id":1,"op":"state"}""").getJSONObject("state").getJSONObject("ha")
        assertEquals("""["Default","Tablet","Energy"]""", s.getJSONArray("dashboards").toString())
        assertEquals("Default", s.getString("dashboard"))

        val (line, after) = c.handle("""{"id":2,"op":"ha.set_dashboard","dashboard":"Tablet"}""")
        val r = JSONObject(line)
        assertTrue(r.getBoolean("ok"))
        assertEquals("Tablet", r.getJSONObject("state").getJSONObject("ha").getString("dashboard"))
        assertEquals(listOf("set_dashboard Tablet"), fake.calls)
        assertTrue(fake.after.isEmpty())
        after!!()
        assertEquals(listOf("dashboard Tablet"), fake.after)

        assertFalse(reply(c, """{"id":3,"op":"ha.set_dashboard","dashboard":""}""").getBoolean("ok"))
        assertEquals(SetupChannel.NOT_PAIRED, reply(fake.channel { false }, """{"id":4,"op":"ha.set_dashboard","dashboard":"Tablet"}""").getString("error"))
    }
}
