/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.view.Surface
import dev.glassworks.shard.Claim
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The call state machine over a fake baresip: what it tells the agent, the claims it holds, what Home Assistant sees. */
class CallsTest {
    /** Everything that happens, in order, across the fakes. */
    private val log = ArrayList<String>()

    private inner class FakeSip : Sip {
        override var listener: (SipEvent) -> Unit = {}
        var result = 0
        override fun start(config: String) = 0
        override fun stop() {}
        override fun account(aor: String?, password: String?) = 0
        /** What the last [picture] says: whether the next one should be a keyframe. */
        var wantsKey = false
        override fun dial(uri: String, camera: Boolean) = result.also { log += "dial $uri${if (camera) " with camera" else ""}" }
        override fun answer(id: String, camera: Boolean) = result.also { log += "answer $id${if (camera) " with camera" else ""}" }
        override fun camera(id: String, on: Boolean) = result.also { log += "camera $id $on" }
        override fun picture(id: String, picture: Picture) = wantsKey.also { log += "picture $id ${picture.size}" }
        override fun decline(id: String) = result.also { log += "decline $id" }
        override fun hangUp(id: String) = result.also { log += "hang up $id" }
        override fun mute(id: String, muted: Boolean) = result.also { log += "mute $id $muted" }
        override fun display(id: String, surface: Surface?) { log += "display $id ${surface != null}" }
        override fun addresses(ips: List<String>) = 0
        override fun sync() { log += "sync" }
        override fun playbackGain(gain: Float) { log += "gain $gain" }
        override fun register() = 0.also { log += "register" }
        fun send(e: SipEvent) { listener(e); settle() }
    }

    private inner class FakeClaim(val name: String, var allowed: Boolean = true) : Claim {
        override var isHeld = false
        override fun take(): Boolean {
            if (!allowed) { log += "$name refused"; return false }
            if (!isHeld) log += "take $name"
            isHeld = true
            return true
        }
        override fun release() { if (isHeld) log += "release $name"; isHeld = false }
    }

    private inner class FakeCamera(override var ready: Boolean = true) : CallCamera {
        var send: ((Picture) -> Boolean)? = null
        var lost: () -> Unit = {}
        override fun start(maxPixels: Int, send: (Picture) -> Boolean, lost: () -> Unit) {
            log += "film $maxPixels"
            this.send = send
            this.lost = lost
        }
        override fun stop() { log += "stop filming"; send = null }
    }
    private val camera = FakeCamera()

    private val screenLog = ArrayList<String>()
    private var screenVideo: CallVideo? = null
    private val screen = object : CallScreen {
        override fun incoming(caller: String, camera: Boolean, action: CallAction?) {
            screenAction = action
            screenLog += "incoming $caller${if (camera) ", on camera" else ""}"
        }
        override fun calling(target: String, camera: Boolean) { screenLog += "calling $target${if (camera) ", on camera" else ""}" }
        override fun inCall(peer: String, sinceMs: Long, muted: Boolean, video: CallVideo?, camera: CameraButton?, action: CallAction?) {
            screenAction = action
            screenVideo = video
            screenLog += "in call $peer${if (muted) " muted" else ""}${camera?.let { if (it.on) " camera on" else " camera off" } ?: ""}"
        }
        override fun videoSize(video: CallVideo, width: Int, height: Int) {
            assertTrue(screenVideo === video)
            screenLog += "$width x $height"
        }
        override fun failed(name: String, message: String) { said += "$name: $message" }
        override fun ended(name: String, message: String) { said += "$name ended: $message" }
        override fun dismiss() { screenLog += "dismiss" }
    }
    /** What the card said about the calls that are over. */
    private val said = ArrayList<String>()
    /** Each try of the ring, as the settings hear of it. */
    private val tries = ArrayList<String>()
    private var screenAction: CallAction? = null
    private val ringer = object : Ringer {
        override fun start() { log += "ring" }
        override fun stop() { log += "ringer off" }
    }
    private val thread = Executors.newSingleThreadExecutor()
    private val sip = FakeSip()
    private val mic = FakeClaim("microphone")
    private val speaker = FakeClaim("speaker")
    private var published = 0
    private var rings = 0
    /** What Home Assistant had been told about the caller when each ring went out. */
    private val callerAtRing = ArrayList<String?>()
    private var publishedCaller: String? = null
    private lateinit var calls: Calls
    /** What waits for a try of the ring to have played long enough. */
    private val waiting = ArrayList<() -> Unit>()
    /** The call's audio opening and closing ([CallStream]), with what the agent did just before. */
    private val audio = ArrayList<String>()
    init {
        calls = Calls(sip, mic, speaker, screen, ringer, thread,
            changed = { published++; publishedCaller = calls.lastCaller },
            rang = { rings++; callerAtRing += publishedCaller }, log = {},
            audio = { open -> audio += if (open) "open, after ${log.lastOrNull()}" else "closed, after ${log.lastOrNull()}" },
            clock = { 1_000L }, later = { ms, action -> assertEquals(6_000L, ms); waiting += action },
            why = { end, name -> "$end $name" }, tried = { on, problem -> tries += "$on ${problem?.key}" })
    }

    /** Waits for what's queued on the calls' thread. */
    private fun settle() = thread.submit {}.get(5, TimeUnit.SECONDS)

    @After fun stop() { thread.shutdownNow() }

    private var configured = CallAction.Config("Open gate")
    private var presses = 0
    private var now = 1_000L
    private fun withButton(gate: PanelGate? = null) = Calls(sip, mic, speaker, screen, ringer, thread,
        changed = {}, rang = {}, log = {}, gate = gate,
        elapsedMs = { now }, actionConfig = { peer -> configured.takeIf { SipConfig.matchesCaller(peer, "gate") } },
        actionPressed = { presses++ })

    @Test fun `trying the ring plays it for a moment, and a second press stops it sooner`() {
        calls.tryRing()
        settle()
        assertEquals(listOf("take speaker", "ring"), log)
        assertEquals("no call for anyone to see", 0, published + rings + screenLog.size)
        waiting.single()()
        settle()
        assertEquals(listOf("take speaker", "ring", "ringer off", "release speaker"), log)

        log.clear()
        calls.tryRing()
        calls.tryRing()
        settle()
        assertEquals(listOf("take speaker", "ring", "ringer off", "release speaker"), log)
        // The stopped try's timer runs out during the next one, which keeps playing.
        calls.tryRing()
        settle()
        log.clear()
        waiting[1]()
        settle()
        assertEquals(emptyList<String>(), log)
        waiting[2]()
        settle()
        assertEquals(listOf("ringer off", "release speaker"), log)
    }

    @Test fun `the settings hear when the ring plays, when it's over, and why it can't`() {
        calls.tryRing()
        calls.tryRing()
        settle()
        assertEquals(listOf("true null", "false null"), tries)
        tries.clear()
        speaker.allowed = false
        calls.tryRing()
        settle()
        assertEquals(listOf("false speaker_busy"), tries)
        tries.clear()
        speaker.allowed = true
        calls.tryRing()
        settle()
        sip.send(SipEvent.Incoming("a", "sip:door@192.0.2.10", null))
        assertEquals("a call took the ring over", listOf("true null", "false null"), tries)
        calls.tryRing()
        settle()
        assertEquals("false busy", tries.last())
    }

    /** Calls extension 101, which closes with [reason]. */
    private fun unanswered(reason: String): String? {
        said.clear()
        assertNull(calls.dial("sip:101@192.0.2.10"))
        sip.send(SipEvent.Outgoing("o", "sip:101@192.0.2.10"))
        sip.send(SipEvent.Closed("o", reason))
        assertEquals(Calls.State.Idle, calls.state)
        return said.singleOrNull()
    }

    @Test fun `a call out that comes to nothing says why, never in SIP's words`() {
        for ((reason, end) in listOf(
            "480 Temporarily Unavailable" to "NO_ANSWER", "408 Request Timeout" to "NO_ANSWER", "487 Request Terminated" to "NO_ANSWER",
            "486 Busy Here" to "DECLINED", "603 Decline" to "DECLINED", "404 Not Found" to "UNKNOWN_NUMBER", "403 Forbidden" to "REFUSED",
            "503 Service Unavailable" to "FAILED", "Connection timed out [110]" to "UNREACHABLE", "No route to host [113]" to "UNREACHABLE",
            "Connection refused [111]" to "UNREACHABLE", "mediaenc failed" to "FAILED",
        )) assertEquals(reason, "101: $end 101", unanswered(reason))
    }

    /** Takes a call, which then closes with [reason]. */
    private fun talked(reason: String, before: () -> Unit = {}): String? {
        said.clear()
        sip.send(SipEvent.Incoming("t", "sip:door@192.0.2.10", "Front door"))
        assertNull(calls.answer(here = true))
        sip.send(SipEvent.Established("t"))
        before()
        sip.send(SipEvent.Closed("t", reason))
        assertEquals(Calls.State.Idle, calls.state)
        return said.singleOrNull()
    }

    @Test fun `a call that was on says whether they hung up or it broke off`() {
        // A BYE is ECONNRESET to re's sipsess: the other side's hang-up, not a lost connection.
        assertEquals("Front door ended: HUNG_UP Front door", talked("Connection reset by peer [104]"))
        for (lost in listOf("rtp stream error", "Abnormal end", "Connection timed out [110]", "Network is unreachable [101]", "500 Server Internal Error"))
            assertEquals(lost, "Front door: LOST Front door", talked(lost))
        for (quiet in listOf("", "Normal", "Call transfered", "User-Agent deleted")) assertNull(quiet, talked(quiet))
    }

    @Test fun `a call ended here says nothing, and the next one's end does`() {
        assertNull(talked("Rejected by user") { assertNull(calls.hangUp()) })
        assertNull(talked("Connection timed out [110]") { assertNull(calls.hangUp()) })
        said.clear()
        assertNull(calls.dial("sip:101@192.0.2.10"))
        sip.send(SipEvent.Outgoing("o", "sip:101@192.0.2.10"))
        assertNull(calls.hangUp())
        sip.send(SipEvent.Closed("o", "487 Request Terminated"))
        assertTrue(said.toString(), said.isEmpty())
        assertEquals("101: DECLINED 101", unanswered("486 Busy Here"))
    }

    @Test fun `a panel that answers wrongly after the call was ended here says nothing`() {
        for (ended in listOf(false, true)) {
            said.clear()
            val calls = panelCalls(Gate(trust = false))
            assertNull(calls.dialPanel("Kitchen", "b000000000000002", "sip:gw-panel@10.0.0.40:5060") { _, _ -> "proof" })
            sip.send(SipEvent.Outgoing("p", "sip:gw-panel@10.0.0.40:5060"))
            if (ended) assertNull(calls.hangUp())
            sip.send(SipEvent.Established("p", PanelCall("10.0.0.40", "forged", "sha-256 BB")))
            assertEquals(if (ended) emptyList<String>() else listOf("Kitchen: couldn't verify Kitchen"), said)
        }
    }

    @Test fun `a caller who gives up before an answer is no news, and an answer that fails is`() {
        sip.send(SipEvent.Incoming("r", "sip:door@192.0.2.10", "Front door"))
        sip.send(SipEvent.Closed("r", "Connection reset by peer [104]"))
        assertTrue(said.toString(), said.isEmpty())
        for (here in listOf(false, true)) {
            sip.send(SipEvent.Incoming("r", "sip:door@192.0.2.10", "Front door"))
            sip.result = 22
            assertEquals(Calls.Problem(Calls.CANT_ANSWER, 22), calls.answer(here))
            sip.result = 0
        }
        assertEquals("only the person who tapped", listOf("Front door: CANT_ANSWER Front door"), said)
    }

    @Test fun `another ringtone chosen while the ring is tried out plays at once, and never touches a call's`() {
        calls.ringtoneChanged()
        settle()
        assertEquals(emptyList<String>(), log)
        calls.tryRing()
        calls.ringtoneChanged()
        settle()
        assertEquals(listOf("take speaker", "ring", "ring"), log)
        sip.send(SipEvent.Incoming("a", "sip:door@192.0.2.10", null))
        log.clear()
        calls.ringtoneChanged()
        settle()
        assertEquals(emptyList<String>(), log)
    }

    @Test fun `a call that comes while the ring is tried out keeps ringing, with the speaker`() {
        calls.tryRing()
        settle()
        log.clear()
        sip.send(SipEvent.Incoming("a", "sip:door@192.0.2.10", null))
        assertEquals(listOf("take microphone", "ring"), log)
        waiting.single()()
        calls.tryRing()
        settle()
        assertEquals("the try's end and another press leave the call's ring alone", listOf("take microphone", "ring"), log)
        assertTrue(speaker.isHeld)
    }

    @Test fun `a call placed while the ring is tried out quiets it first`() {
        calls.tryRing()
        settle()
        log.clear()
        assertNull(calls.dial("sip:101@192.0.2.10"))
        assertEquals(listOf("take microphone", "ringer off", "dial sip:101@192.0.2.10"), log)
        assertTrue(speaker.isHeld)
    }

    @Test fun `the shard stopping ends a try of the ring`() {
        calls.tryRing()
        thread.submit { calls.endNow() }.get(5, TimeUnit.SECONDS)
        assertEquals(listOf("take speaker", "ring", "ringer off", "release speaker"), log)
    }

    @Test fun `a single press for the accepted SIP caller fires before or after answering, ignoring a double tap`() {
        val c = withButton()
        sip.send(SipEvent.Incoming("a", "sip:other@192.0.2.10", "gate"))
        assertNull(screenAction)
        sip.send(SipEvent.Incoming("busy", "sip:gate@192.0.2.10", null))
        sip.send(SipEvent.Established("a"))
        assertNull(screenAction)
        sip.send(SipEvent.Closed("a", ""))
        sip.send(SipEvent.Incoming("b", "sip:gate@192.0.2.10", "Street"))
        val button = checkNotNull(screenAction)
        assertEquals("Open gate", button.config.label)
        assertEquals(0, presses)
        button.press()
        button.press()
        settle()
        assertEquals(1, presses)
        assertTrue(c.state is Calls.State.Ringing)
        assertNull(c.answer(here = true))
        sip.send(SipEvent.Established("b", media = RECEIVING))
        val video = screenVideo
        assertNull(c.mute(true))
        sip.send(SipEvent.Incoming("busy", "sip:other@192.0.2.10", "Other"))
        assertEquals(1, presses)
        assertTrue(button === screenAction)
        button.press()
        now += 2_000
        button.press()
        settle()
        assertEquals(2, presses)
        assertTrue((c.state as Calls.State.InCall).muted)
        assertTrue(screenVideo === video)
        assertTrue(mic.isHeld && speaker.isHeld)
        c.endNow()
    }

    @Test fun `the call phase controls the button and a stale ringing button cannot request a connected action`() {
        val c = withButton()
        val ring = SipEvent.Incoming("door", "sip:gate@192.0.2.10", null)
        configured = configured.copy(whenShown = CallAction.RINGING)
        sip.send(ring)
        val ringing = checkNotNull(screenAction)
        sip.send(SipEvent.Established("door"))
        assertNull(screenAction)
        ringing.press()
        sip.send(SipEvent.Closed("door", ""))
        assertEquals(0, presses)
        configured = configured.copy(whenShown = CallAction.IN_CALL)
        sip.send(ring)
        assertNull(screenAction)
        sip.send(SipEvent.Established("door"))
        checkNotNull(screenAction).press()
        settle()
        assertEquals(1, presses)
        c.endNow()
    }

    @Test fun `even a trusted panel that calls itself the door never gets the SIP button`() {
        val c = withButton(Gate(trust = true))
        sip.send(SipEvent.Incoming("kitchen", "sip:gate@192.0.2.10", "gate", PanelCall("192.0.2.10", null, null)))
        assertTrue(c.state is Calls.State.Ringing)
        assertNull(screenAction)
        sip.send(SipEvent.Established("kitchen"))
        assertTrue(c.state is Calls.State.InCall)
        assertNull(screenAction)
        assertEquals(0, presses)
        c.endNow()
    }

    @Test fun `a closed or changed card or a delayed command cannot fire on a later call`() {
        val c = withButton()
        val call = SipEvent.Incoming("same", "sip:gate@192.0.2.10", null)
        sip.send(call)
        val old = checkNotNull(screenAction)
        assertNull(c.hangUp())
        old.press()
        sip.send(SipEvent.Closed("same", ""))
        sip.send(call)
        now += 3_000
        old.press()
        val current = checkNotNull(screenAction)
        assertTrue(old !== current)
        configured = CallAction.Config("Other door")
        current.press()
        settle()
        now += 3_000
        configured = CallAction.Config("Open gate")
        val release = java.util.concurrent.CountDownLatch(1)
        thread.execute { release.await(5, TimeUnit.SECONDS) }
        current.press()
        now += 10_000
        release.countDown()
        settle()
        assertEquals(0, presses)
        sip.send(SipEvent.Closed("same", ""))
        assertNull(c.dial("sip:gate@192.0.2.10"))
        sip.send(SipEvent.Outgoing("out", "sip:gate@192.0.2.10"))
        sip.send(SipEvent.Established("out"))
        assertNull(screenAction)
        current.press()
        settle()
        assertEquals(0, presses)
        c.endNow()
    }

    /** A gate that trusts or refuses every panel's answer. */
    private inner class Gate(var trust: Boolean) : PanelGate {
        override fun incoming(callId: String, call: PanelCall) =
            if (trust) PanelGate.Check.Trusted("kitchen", "gate") else PanelGate.Check.Refused(CallSignature.Verdict.UNKNOWN_PANEL, null)
        override fun answerHeader(callId: String, panelId: String): String? = null
        override fun answered(callId: String, panelId: String, call: PanelCall) =
            if (trust) PanelGate.Check.Trusted(panelId, "Kitchen") else PanelGate.Check.Refused(CallSignature.Verdict.BAD_SIGNATURE, panelId)
        override fun message(source: String, body: String) {}
        override fun failed(name: String, reason: String, why: CallSignature.Verdict?) = "couldn't verify $name"
    }

    private fun panelCalls(gate: Gate) = Calls(sip, mic, speaker, screen, ringer, thread, changed = {}, rang = {}, log = {},
        gate = gate, clock = { 1_000L })

    @Test fun `a panel's answer is proven before the microphone opens, and an unproven one is hung up with it still shut`() {
        val proven = panelCalls(Gate(trust = true))
        assertNull(proven.dialPanel("Kitchen", "b000000000000002", "sip:gw-panel@10.0.0.40:5060") { _, _ -> "proof" })
        sip.send(SipEvent.Outgoing("p1", "sip:gw-panel@10.0.0.40:5060"))
        log.clear()
        sip.send(SipEvent.Established("p1", PanelCall("10.0.0.40", "answer", "sha-256 AA")))
        assertEquals("unmuted only now", "mute p1 false", log.first())
        assertTrue(proven.state is Calls.State.InCall)
        assertNull((proven.state as Calls.State.InCall).video)
        sip.send(SipEvent.Closed("p1", ""))

        val unproven = panelCalls(Gate(trust = false))
        assertNull(unproven.dialPanel("Kitchen", "b000000000000002", "sip:gw-panel@10.0.0.40:5060") { _, _ -> "proof" })
        sip.send(SipEvent.Outgoing("p2", "sip:gw-panel@10.0.0.40:5060"))
        log.clear()
        sip.send(SipEvent.Established("p2", PanelCall("10.0.0.40", "forged", "sha-256 BB")))
        assertTrue(log.toString(), "hang up p2" in log)
        assertTrue("never unmuted", log.none { it == "mute p2 false" })
        assertEquals(Calls.State.Idle, unproven.state)
    }

    @Test fun `a re-INVITE adds and removes the camera without restarting audio or losing mute`() {
        sip.send(SipEvent.Incoming("door", "sip:door@homeassistant.local", null))
        assertNull(calls.answer(here = true))
        sip.send(SipEvent.Established("door"))
        assertNull(calls.mute(true))
        val audio = calls.state as Calls.State.InCall
        val before = log.toList()
        sip.send(SipEvent.Video("other", RECEIVING))
        assertNull(screenVideo)
        sip.send(SipEvent.Video("door", RECEIVING))
        val stream = screenVideo!!
        assertEquals(audio.copy(video = stream), calls.state)
        sip.send(SipEvent.VideoSize("door", 640, 480))
        sip.send(SipEvent.Video("door", RECEIVING))
        assertTrue(screenVideo === stream)
        assertEquals("640 x 480", screenLog.last())
        sip.send(SipEvent.Video("door", Media.NONE))
        sip.send(SipEvent.VideoSize("door", 1280, 720))
        assertNull(screenVideo)
        assertEquals(audio, calls.state)
        assertEquals("in call door muted", screenLog.last())
        assertEquals(before + "display door false", log)
    }

    @Test fun `the camera fits a narrow card and a short panel at the station's aspect ratio`() {
        assertEquals(320 to 240, fitVideo(640, 480, 320, 600))
        assertEquals(400 to 300, fitVideo(640, 480, 900, 300))
        assertEquals(320 to 180, fitVideo(1280, 720, 320, 600))
        assertEquals(160 to 90, fitVideo(1280, 720, 900, 90))
    }

    @Test fun `only the current card and call can drive the video surface`() {
        sip.send(SipEvent.Incoming("door", "sip:door@homeassistant.local", null))
        assertNull(calls.answer(here = true))
        sip.send(SipEvent.Established("door", media = RECEIVING))
        val video = (calls.state as Calls.State.InCall).video!!
        assertTrue(screenVideo === video)
        val first = Surface(null)
        val replacement = Surface(null)
        video.attach(first)
        assertNull(calls.mute(true))
        assertTrue((calls.state as Calls.State.InCall).video === video)
        assertTrue(screenVideo === video)
        video.attach(replacement)
        video.detach(first)
        video.detach(replacement)
        settle()
        assertEquals(listOf("display door true", "display door true", "display door false"),
            log.filter { it.startsWith("display") })
        sip.send(SipEvent.Closed("door", ""))
        sip.send(SipEvent.Incoming("gate", "sip:gate@homeassistant.local", null))
        assertNull(calls.answer(here = true))
        sip.send(SipEvent.Established("gate", media = RECEIVING))
        video.attach(first)
        video.detach(first)
        settle()
        assertEquals(3, log.count { it.startsWith("display") })
        first.release()
        replacement.release()
    }

    /** [Calls] with this panel's camera, which the owner turned on for calls. */
    private fun filmed(gate: Gate? = null) = Calls(sip, mic, speaker, screen, ringer, thread, changed = {}, rang = {}, log = {},
        gate = gate, camera = camera, clock = { 1_000L })

    private fun Calls.ringing(id: String, media: Media = BOTH.copy(sending = false)) =
        sip.send(SipEvent.Incoming(id, "sip:$id@homeassistant.local", null, media = media)).also { check(state is Calls.State.Ringing) }

    @Test fun `answering here turns the camera on, and it's off before the call's claims go`() {
        val calls = filmed()
        calls.ringing("door")
        assertEquals("the card says so before", "incoming door, on camera", screenLog.last())
        assertNull(calls.answer(here = true))
        assertTrue("answer door with camera" in log)
        assertTrue("not before the call is on", log.none { it.startsWith("film") })
        sip.send(SipEvent.Established("door", media = BOTH))
        assertEquals("film 921600", log.last())
        assertEquals("in call door camera on", screenLog.last())

        sip.wantsKey = true
        assertTrue("the other side lost a picture", camera.send!!(Picture(ByteArray(9), 7, key = false, ptsUs = 1)))
        assertEquals("picture door 7", log.last())

        assertNull(calls.mute(true))
        assertEquals("in call door muted camera on", screenLog.last())
        assertEquals("one camera, once", 1, log.count { it.startsWith("film") })
        log.clear()
        sip.send(SipEvent.Closed("door", ""))
        assertEquals(listOf("stop filming", "ringer off", "sync", "release microphone", "release speaker"), log)
    }

    @Test fun `when Home Assistant answers, the camera waits for a tap here`() {
        val calls = filmed()
        calls.ringing("door")
        assertNull(calls.answer(here = false))
        assertEquals("answer door", log.last())
        sip.send(SipEvent.Established("door", media = BOTH.copy(sending = false)))
        assertEquals("in call door camera off", screenLog.last())
        assertTrue(log.none { it.startsWith("film") })

        assertNull(calls.camera(true))
        assertEquals("camera door true", log.last())
        assertEquals("in call door camera on", screenLog.last())
        sip.send(SipEvent.Video("door", BOTH))
        assertEquals("open once the other side agreed", "film 921600", log.last())

        // Off at once, whatever the other side says to it, and with nothing about the picture coming in changed.
        val video = screenVideo
        log.clear()
        assertNull(calls.camera(false))
        assertEquals(listOf("stop filming", "camera door false"), log)
        sip.send(SipEvent.Video("door", RECEIVING))
        assertTrue(screenVideo === video)
        assertEquals("the button stays: it can go on again", "in call door camera off", screenLog.last())
    }

    @Test fun `an unproven panel never sees the camera`() {
        val refused = filmed(Gate(trust = false))
        assertNull(refused.dialPanel("Kitchen", "b000000000000002", "sip:gw-panel@10.0.0.40:5060") { _, _ -> "proof" })
        assertEquals("calling Kitchen, on camera", screenLog.last())
        sip.send(SipEvent.Outgoing("p1", "sip:gw-panel@10.0.0.40:5060"))
        sip.send(SipEvent.Established("p1", PanelCall("10.0.0.40", "forged", "sha-256 BB"), BOTH))
        assertEquals(Calls.State.Idle, refused.state)
        sip.send(SipEvent.Video("p1", BOTH))
        assertTrue(log.toString(), log.none { it.startsWith("film") })

        val trusted = filmed(Gate(trust = true))
        assertNull(trusted.dialPanel("Kitchen", "b000000000000002", "sip:gw-panel@10.0.0.40:5060") { _, _ -> "proof" })
        sip.send(SipEvent.Outgoing("p2", "sip:gw-panel@10.0.0.40:5060"))
        sip.send(SipEvent.Established("p2", PanelCall("10.0.0.40", "answer", "sha-256 AA"), BOTH))
        assertEquals("film 921600", log.last())
    }

    @Test fun `with the camera off for calls nothing offers it, and a door that takes no video gets no button`() {
        camera.ready = false
        val calls = filmed()
        calls.ringing("door")
        assertEquals("incoming door", screenLog.last())
        assertNull(calls.answer(here = true))
        assertEquals("answer door", log.last())
        sip.send(SipEvent.Established("door", media = BOTH.copy(sending = false)))
        assertEquals("in call door", screenLog.last())
        assertEquals(Calls.NO_CAMERA, calls.camera(true))
        sip.send(SipEvent.Closed("door", ""))

        camera.ready = true
        calls.ringing("gate", RECEIVING)
        assertEquals("incoming gate", screenLog.last())
        assertNull(calls.answer(here = true))
        sip.send(SipEvent.Established("gate", media = RECEIVING))
        assertEquals("in call gate", screenLog.last())
        assertTrue(log.none { it.startsWith("film") })
    }

    @Test fun `a camera that goes away while it rings is taken back`() {
        val calls = filmed()
        calls.ringing("door")
        assertNull(calls.answer(here = true))
        camera.ready = false
        sip.send(SipEvent.Established("door", media = BOTH))
        assertEquals("camera door false", log.last())
        assertEquals("in call door", screenLog.last())
        assertTrue(log.none { it.startsWith("film") })
    }

    @Test fun `a camera that goes away stops the video and leaves the call on`() {
        val calls = filmed()
        fun on(id: String) {
            calls.ringing(id)
            assertNull(calls.answer(here = true))
            sip.send(SipEvent.Established(id, media = BOTH))
            log.clear()
        }
        on("door")
        camera.lost()
        settle()
        assertEquals(listOf("stop filming", "camera door false"), log)
        assertEquals("in call door camera off", screenLog.last())
        assertTrue(calls.state is Calls.State.InCall)
        camera.lost()
        calls.cameraTaken()
        settle()
        assertEquals("once", 2, log.size)
        sip.send(SipEvent.Closed("door", ""))

        // The privacy switch.
        on("gate")
        calls.cameraTaken()
        settle()
        assertEquals(listOf("stop filming", "camera gate false"), log)
        // The other side won't have it: the button goes back, and the camera with it.
        sip.result = 95
        assertEquals(Calls.Problem(Calls.CANT_CAMERA, 95), calls.camera(true))
        assertEquals("in call gate camera off", screenLog.last())
    }

    @Test fun `answering shows nobody a camera the card didn't mention`() {
        val calls = filmed()
        // The offer has no video yet, or only comes with the answer.
        calls.ringing("door", Media.NONE)
        assertEquals("incoming door", screenLog.last())
        assertNull(calls.answer(here = true))
        assertEquals("answer door", log.last())
        sip.send(SipEvent.Established("door", media = BOTH.copy(sending = false)))
        assertEquals("a tap away", "in call door camera off", screenLog.last())
        sip.send(SipEvent.Closed("door", ""))
        // The camera came back while it rang.
        camera.ready = false
        calls.ringing("gate")
        camera.ready = true
        assertNull(calls.answer(here = true))
        assertEquals("answer gate", log.last())
    }

    @Test fun `once the other side stops taking the camera, only a tap here sends it again`() {
        val calls = filmed()
        calls.ringing("door")
        assertNull(calls.answer(here = true))
        sip.send(SipEvent.Established("door", media = BOTH))
        log.clear()
        // On hold, or it only wants to be seen.
        sip.send(SipEvent.Video("door", BOTH.copy(sending = false)))
        assertEquals(listOf("stop filming", "camera door false"), log)
        assertEquals("in call door camera off", screenLog.last())
        sip.send(SipEvent.Video("door", BOTH))
        assertTrue("not on its word", log.none { it.startsWith("film") })
        assertNull(calls.camera(true))
        // The answer to what was offered before the tap says nothing about the tap.
        sip.send(SipEvent.Video("door", BOTH.copy(sending = false)))
        assertEquals("in call door camera on", screenLog.last())
        sip.send(SipEvent.Video("door", BOTH))
        assertEquals("film 921600", log.last())
        sip.send(SipEvent.Closed("door", ""))

        // A call out that's answered without taking it.
        assertNull(calls.dial("sip:101@homeassistant.local"))
        sip.send(SipEvent.Outgoing("out", "sip:101@homeassistant.local"))
        log.clear()
        sip.send(SipEvent.Established("out", media = BOTH.copy(sending = false)))
        assertEquals("in call 101 camera off", screenLog.last())
        assertTrue(log.toString(), "camera out false" in log && log.none { it.startsWith("film") })
    }

    @Test fun `a label that doesn't fit gives Hang up its own row, then every button`() {
        fun rows(room: Int, vararg widths: Int) =
            buttonRows(widths.mapIndexed { i, w -> i to w }) { (room - 10 * (it - 1)) / it }.map { it.size }
        assertEquals(listOf(3), rows(320, 100, 100, 100))
        assertEquals(listOf(2, 1), rows(320, 101, 90, 90))
        assertEquals(listOf(2, 1), rows(320, 155, 155, 200))
        assertEquals(listOf(1, 1, 1), rows(320, 90, 156, 90))
        assertEquals("two, side by side where they fit", listOf(2), rows(190, 90, 90))
        assertEquals(listOf(1, 1), rows(100, 90, 90))
    }

    @Test fun `turning the camera off for calls stops the one that's on`() {
        val calls = filmed()
        calls.ringing("door")
        assertNull(calls.answer(here = true))
        sip.send(SipEvent.Established("door", media = BOTH))
        log.clear()
        calls.cameraOff()
        settle()
        assertEquals(listOf("stop filming", "camera door false"), log)
        assertEquals("in call door camera off", screenLog.last())
    }

    @Test fun `a camera the other side doesn't take goes back to off, and can be tried again`() {
        val calls = filmed()
        calls.ringing("door")
        assertNull(calls.answer(here = false))
        sip.send(SipEvent.Established("door", media = BOTH.copy(sending = false)))
        assertNull(calls.camera(true))
        assertEquals("in call door camera on", screenLog.last())
        log.clear()
        sip.send(SipEvent.CameraRefused("gate"))
        assertEquals("another call's", "in call door camera on", screenLog.last())
        sip.send(SipEvent.CameraRefused("door"))
        assertEquals("in call door camera off", screenLog.last())
        assertEquals("nothing was filmed, and the offer is taken back", listOf("camera door false"), log)
        assertNull(calls.camera(true))
        sip.send(SipEvent.Video("door", BOTH))
        assertEquals("film 921600", log.last())
    }

    @Test fun `a call comes in, rings, is answered and hung up, and the claims follow it`() {
        sip.send(SipEvent.Incoming("c1", "sip:door@192.0.2.10", "Front door"))
        assertEquals(Calls.State.Ringing("c1", "Front door"), calls.state)
        assertEquals("Front door", calls.lastCaller)
        assertEquals(1, rings)
        assertEquals(listOf("take microphone", "take speaker", "ring"), log)
        assertEquals(listOf("incoming Front door"), screenLog)

        assertNull(calls.answer(here = true))
        sip.send(SipEvent.Established("c1"))
        assertEquals("in_call", calls.state.word)
        assertNull((calls.state as Calls.State.InCall).video)
        assertNull(screenVideo)
        assertEquals("in call Front door", screenLog.last())

        assertNull(calls.mute(true))
        assertEquals("in call Front door muted", screenLog.last())
        assertTrue((calls.state as Calls.State.InCall).muted)

        assertNull(calls.hangUp())
        sip.send(SipEvent.Closed("c1", ""))
        assertEquals(Calls.State.Idle, calls.state)
        assertFalse(mic.isHeld)
        assertFalse(speaker.isHeld)
        // baresip closes the call's audio before voice gets the microphone back.
        val tail = log.dropWhile { it != "hang up c1" }
        assertEquals(listOf("hang up c1", "ringer off", "sync", "release microphone", "release speaker"), tail)
        // The call stream goes to full once the call is on, and back once baresip has closed its audio.
        assertEquals(listOf("open, after ringer off", "closed, after sync"), audio)
        assertEquals("dismiss", screenLog.last())
        assertTrue(published >= 3)
    }

    @Test fun `a call voice won't give the microphone to is declined, and nothing opens`() {
        mic.allowed = false
        sip.send(SipEvent.Incoming("c1", "sip:door@192.0.2.10", null))
        assertEquals(Calls.State.Idle, calls.state)
        assertEquals(listOf("microphone refused", "decline c1"), log)
        assertFalse(speaker.isHeld)
        assertEquals(emptyList<String>(), screenLog)
        // Still a ring for Home Assistant: someone's at the door.
        assertEquals(1, rings)
        assertEquals("door", calls.lastCaller)
    }

    @Test fun `a call whose speaker is refused is declined and lets go of the microphone`() {
        speaker.allowed = false
        sip.send(SipEvent.Incoming("c1", "sip:door@192.0.2.10", null))
        assertEquals(Calls.State.Idle, calls.state)
        assertEquals(listOf("take microphone", "speaker refused", "release microphone", "decline c1"), log)
        assertEquals(emptyList<String>(), screenLog)

        log.clear()
        assertEquals(Calls.SPEAKER_BUSY, calls.dial("sip:door@192.0.2.10"))
        assertFalse(mic.isHeld)
        assertFalse(log.any { it.startsWith("dial") })
    }

    @Test fun `Home Assistant knows who rang before the ring event, declined calls too`() {
        sip.send(SipEvent.Incoming("c1", "sip:door@192.0.2.10", "Front door"))
        sip.send(SipEvent.Incoming("c2", "sip:gate@192.0.2.11", "Gate"))
        assertEquals(listOf<String?>("Front door", "Gate"), callerAtRing)
    }

    @Test fun `a call out takes the claims before dialling, and fails clearly when it can't`() {
        mic.allowed = false
        assertEquals(Calls.MICROPHONE_BUSY, calls.dial("sip:door@192.0.2.10"))
        assertEquals(Calls.State.Idle, calls.state)
        assertFalse(log.any { it.startsWith("dial") })

        mic.allowed = true
        log.clear()
        assertNull(calls.dial("sip:door@192.0.2.10"))
        assertEquals(listOf("take microphone", "take speaker", "dial sip:door@192.0.2.10"), log)
        assertEquals("calling", calls.state.word)
        assertEquals("calling door", screenLog.last())
        sip.send(SipEvent.Outgoing("c2", "sip:door@192.0.2.10"))
        sip.send(SipEvent.Established("c2"))
        assertEquals("in_call", calls.state.word)
        // The card names the extension once the call is on too, never the server's address (S1 run, 2026-12-13).
        assertEquals("in call door", screenLog.last())
        for (shown in screenLog) assertFalse(shown, "sip:" in shown || "@" in shown || "192.0.2." in shown)
        assertEquals(Calls.BUSY, calls.dial("sip:other@192.0.2.11"))
    }

    @Test fun `a dial baresip refuses lets the claims go`() {
        sip.result = 22
        assertEquals(Calls.Problem(Calls.CANT_CALL, 22), calls.dial("sip:door@192.0.2.10"))
        assertEquals(Calls.State.Idle, calls.state)
        assertFalse(mic.isHeld)
        assertFalse(speaker.isHeld)
    }

    @Test fun `hanging up before the call has an id hangs up as soon as it has one`() {
        calls.dial("sip:door@192.0.2.10")
        assertNull(calls.hangUp())
        sip.send(SipEvent.Outgoing("c3", "sip:door@192.0.2.10"))
        assertEquals("hang up c3", log.last())
        sip.send(SipEvent.Closed("c3", "Request Terminated"))
        assertEquals(Calls.State.Idle, calls.state)
    }

    @Test fun `a second call while one is on is declined`() {
        sip.send(SipEvent.Incoming("c1", "sip:door@192.0.2.10", "Door"))
        sip.send(SipEvent.Incoming("c2", "sip:gate@192.0.2.12", "Gate"))
        assertEquals(Calls.State.Ringing("c1", "Door"), calls.state)
        assertEquals("decline c2", log.last())
        assertEquals("Gate", calls.lastCaller)
    }

    @Test fun `closing the overlay declines a ringing call, and does nothing without one`() {
        calls.closedFromFrame()
        settle()
        assertFalse(log.any { it.startsWith("decline") || it.startsWith("hang up") })
        sip.send(SipEvent.Incoming("c1", "sip:door@192.0.2.10", "Door"))
        calls.closedFromFrame()
        settle()
        assertEquals("decline c1", log.last())
        // The caller hung up first: an event about another call changes nothing.
        sip.send(SipEvent.Closed("other", ""))
        assertEquals("ringing", calls.state.word)
    }

    @Test fun `a call the agent has lost is cleaned up when the command fails`() {
        sip.send(SipEvent.Incoming("c1", "sip:door@192.0.2.10", "Door"))
        sip.result = 2 // ENOENT: baresip has no such call any more
        assertNull(calls.hangUp())
        assertEquals(Calls.State.Idle, calls.state)
        assertFalse(mic.isHeld)
    }

    @Test fun `stopping ends the call and lets the claims go`() {
        sip.send(SipEvent.Incoming("c1", "sip:door@192.0.2.10", "Door"))
        thread.submit { calls.endNow() }.get(5, TimeUnit.SECONDS)
        assertEquals(Calls.State.Idle, calls.state)
        assertTrue(log.contains("decline c1"))
        assertFalse(mic.isHeld)
        assertFalse(speaker.isHeld)
    }

    @Test fun `commands without a call say so`() {
        assertEquals(Calls.NO_CALL, calls.answer(here = true))
        assertEquals(Calls.NO_CALL, calls.hangUp())
        assertEquals(Calls.NO_CALL, calls.mute(true))
    }

    @Test fun `video diagnostics distinguish missing offer, zero packets, dropped packets, display failure and first frame`() {
        // Missing video offer.
        sip.send(SipEvent.Incoming("c-audio", "sip:door@192.0.2.10", "Door"))
        sip.send(SipEvent.Established("c-audio", media = Media.NONE))
        assertEquals("no_video_offer", calls.diagnostics.diagnosis)
        assertFalse(calls.diagnostics.videoOffered)
        sip.send(SipEvent.Closed("c-audio", ""))
        assertEquals("last", calls.diagnostics.scope)
        assertEquals("no_video_offer", calls.diagnostics.diagnosis)

        // Video offered, 0 packets received.
        sip.send(SipEvent.Incoming("c-vid", "sip:door@192.0.2.10", "Door", media = RECEIVING))
        sip.send(SipEvent.Established("c-vid", media = RECEIVING))
        assertEquals("no_packets_received", calls.diagnostics.diagnosis)
        assertTrue(calls.diagnostics.isProblem)

        // Packets arrive before surface attaches -> surface_not_attached.
        sip.send(SipEvent.VideoStats("c-vid", packetsReceived = 10, packetsDropped = 0))
        assertEquals("surface_not_attached", calls.diagnostics.diagnosis)

        // Surface attaches, packets received with 0 drops, no frame yet -> display_failed.
        val display = Surface(null)
        screenVideo!!.attach(display)
        settle()
        assertEquals("display_failed", calls.diagnostics.diagnosis)

        // Packets dropped without a displayed frame -> packets_dropped.
        sip.send(SipEvent.VideoStats("c-vid", packetsReceived = 25, packetsDropped = 25))
        assertEquals("packets_dropped", calls.diagnostics.diagnosis)

        // First frame displayed -> displayed.
        sip.send(SipEvent.VideoSize("c-vid", 640, 480))
        sip.send(SipEvent.VideoFrameDisplayed("c-vid"))
        assertEquals("displayed", calls.diagnostics.diagnosis)
        assertFalse(calls.diagnostics.isProblem)
        assertEquals(640, calls.diagnostics.width)
        assertEquals(480, calls.diagnostics.height)

        // Decoder reconfiguration resets firstFrameDisplayed; surface detach clears surfaceAttached.
        sip.send(SipEvent.VideoSize("c-vid", 1280, 720))
        assertFalse(calls.diagnostics.firstFrameDisplayed)
        screenVideo!!.detach(display)
        settle()
        assertFalse(calls.diagnostics.surfaceAttached)
        assertEquals("surface_not_attached", calls.diagnostics.diagnosis)

        // Trailing decoder_close video stats after Closed still update the retained last-call snapshot.
        sip.send(SipEvent.Closed("c-vid", ""))
        assertEquals("last", calls.diagnostics.scope)
        sip.send(SipEvent.VideoStats("c-vid", packetsReceived = 50, packetsDropped = 25))
        assertEquals(50L, calls.diagnostics.packetsReceived)
        display.release()
    }

    private companion object {
        /** The other side's picture only: a door station. */
        val RECEIVING = Media.parse("r 307200")
        /** Both ways, at 720p. */
        val BOTH = Media.parse("rsc 921600")
    }
}
