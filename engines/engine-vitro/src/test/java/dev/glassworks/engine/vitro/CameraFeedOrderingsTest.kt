/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactories
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamHost
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraStreamKind.HLS
import dev.glassworks.engine.vitro.camera.CameraStreamKind.MJPEG
import dev.glassworks.engine.vitro.camera.CameraStreamKind.WEB_RTC
import dev.glassworks.engine.vitro.camera.CameraVideoBudget
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Four cameras through random orders of what a cold open can bring (#955): starts and stops, hides and shows, scrolling
 * out of sight, capabilities answered late, WebRTC's player registering late, players drawing or failing, time
 * passing). After every step each player open is one its running camera tracks (none left behind), no more than
 * [CameraVideoBudget.MAX_VIDEO_CAMERAS] video players play, the budget holds exactly one slot per video player
 * playing, and once the dust settles a camera whose WebRTC has video
 * runs no HLS beside it. Seeded, so a failure names the seed and the steps that led to it. A late registration's own
 * outcome (the camera moves to WebRTC) is [CameraColdOpenTest]'s.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CameraFeedOrderingsTest {
    /** A player that records whether it's closed, paused or has drawn. */
    class S(val id: String, val kind: CameraStreamKind, ctx: android.content.Context) : CameraStream {
        override val view: View = View(ctx)
        override var listener: CameraStream.Listener? = null
        var closed = false
        var framed = false

        /** Not paused: a paused player keeps no decoder (HLS releases its ExoPlayer). */
        var on = true

        override fun start() {}

        override fun setActive(active: Boolean) {
            on = active
        }

        override fun close() {
            closed = true
        }
        override val closeWhenHidden: Boolean get() = kind == WEB_RTC
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @Test
    fun noPlayerIsLeftBehindWhateverTheOrder() {
        val failures = LinkedHashMap<String, String>()
        for (seed in 0 until SEEDS) {
            val r = runSeed(seed)
            if (r != null && failures.size < 15) failures["$seed"] = r
        }
        if (failures.isNotEmpty()) throw AssertionError(failures.entries.joinToString("\n\n") { "seed ${it.key}: ${it.value}" })
    }

    /** One run of [STEPS] random steps: null, or what broke and the steps that led to it. */
    private fun runSeed(seed: Int): String? {
        LiveCameraFeed.stopAllForTests()
        CameraVideoBudget.reset()
        val rnd = java.util.Random(seed.toLong())
        val made = ArrayList<S>()
        // The players register as the apps' do, and the page looks each kind up as a camera asks (CameraPlayers.forHost).
        val provider: (CameraStreamHost) -> CameraStreamFactory = {
            object : CameraStreamFactory {
                override fun create(entityId: String, kind: CameraStreamKind): CameraStream = S(entityId, kind, activity).also { made += it }
            }
        }
        CameraStreamFactories.register(HLS, provider)
        CameraStreamFactories.register(MJPEG, provider)
        CameraStreamFactories.unregister(WEB_RTC)
        var rtcRegistered = rnd.nextBoolean()
        if (rtcRegistered) CameraStreamFactories.register(WEB_RTC, provider)
        val pending = ArrayList<(Boolean, Any?, JSONObject?) -> Unit>()
        val caps = JSONObject().put("frontend_stream_types", JSONArray().put("hls").put("web_rtc"))
        val store = EntityStore()
        val ids = (0 until 4).map { "camera.c$it" }
        for (id in ids) store.putLocal(EntityState(id, "streaming", mapOf("supported_features" to 2)))
        val ctx = VitroCardContext(
            context = activity, haBase = "http://192.0.2.10:8123", store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { null },
            callService = { _, _, _, _ -> },
            callWs = { msg, done -> if (msg.optString("type") == "camera/capabilities") pending += done else done(false, null, null) },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            cameraPlayers = CameraPlayers.forHost(
                CameraStreamHost(activity, Handler(Looper.getMainLooper()), "http://192.0.2.10:8123", { null }, { _, done -> done(false, null, null) }) { _, _, _ -> {} },
            ) { null },
        )
        val feeds = ids.map { LiveCameraFeed(ctx, it, { null }, host = FrameLayout(activity)) {} }
        val log = ArrayList<String>()
        fun idle(ms: Long = 0) = if (ms == 0L) ShadowLooper.idleMainLooper() else ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
        try {
            repeat(STEPS) {
                val i = rnd.nextInt(4)
                val feed = feeds[i]
                when (rnd.nextInt(12)) {
                    0, 1 -> { log += "start $i"; feed.start() }
                    2 -> { log += "stop $i"; feed.stop() }
                    3 -> { val b = rnd.nextBoolean(); log += "active $i $b"; feed.setActive(b) }
                    4 -> { val b = rnd.nextBoolean(); log += "onScreen $i $b"; feed.setOnScreen(b) }
                    5 -> { log += "answer"; val p = pending.toList(); pending.clear(); p.forEach { it(true, caps, null) } }
                    6 -> if (!rtcRegistered) {
                        log += "registerRtc"
                        rtcRegistered = true
                        CameraStreamFactories.register(WEB_RTC, provider)
                    }
                    7, 8 -> { val ms = rnd.nextInt(4000).toLong(); log += "time $ms"; idle(ms) }
                    9, 10 -> {
                        val open = made.filter { !it.closed && !it.framed }
                        if (open.isNotEmpty()) { val s = open[rnd.nextInt(open.size)]; s.framed = true; log += "frame ${s.id} ${s.kind}"; s.listener?.onFirstFrame(1) }
                    }
                    11 -> {
                        val open = made.filter { !it.closed && it.kind != MJPEG && rnd.nextInt(3) == 0 }
                        if (open.isNotEmpty()) { val s = open[rnd.nextInt(open.size)]; log += "fail ${s.id} ${s.kind}"; s.listener?.onError("test") }
                    }
                }
                idle()
                // Invariant: every open stream is one its running feed tracks.
                for ((j, fd) in feeds.withIndex()) {
                    val open = made.filter { !it.closed && it.id == ids[j] }
                    val kinds = open.map { it.kind }
                    if (kinds.size != kinds.toSet().size || kinds.toSet() != fd.runningKinds.toSet()) {
                        return "feed $j open=$kinds tracked=${fd.runningKinds} after ${log.joinToString("; ")}"
                    }
                    val running = fd.stateForTests.first
                    if (!running && open.isNotEmpty()) return "stopped feed $j keeps $kinds after ${log.joinToString("; ")}"
                }
                val video = made.count { !it.closed && it.on && it.kind != MJPEG }
                if (video > 4) return "video $video > 4 after ${log.joinToString("; ")}"
                // The budget holds a slot for each video player playing, no more (none leaked), no fewer.
                if (CameraVideoBudget.inUse != video) return "budget ${CameraVideoBudget.inUse} != $video playing after ${log.joinToString("; ")}"
            }
            // Settle: every WebRTC that has video means HLS is gone.
            idle(20_000)
            for ((j, fd) in feeds.withIndex()) {
                val open = made.filter { !it.closed && it.id == ids[j] }
                val rtc = open.firstOrNull { it.kind == WEB_RTC && it.framed }
                if (rtc != null && open.any { it.kind == HLS }) return "feed $j: WebRTC has video and HLS stays open after ${log.joinToString("; ")}"
            }
            return null
        } finally {
            feeds.forEach { it.stop() }
            for (kind in CameraStreamKind.entries) CameraStreamFactories.unregister(kind)
            CameraVideoBudget.reset()
        }
    }

    private companion object {
        const val SEEDS = 800
        const val STEPS = 40
    }
}
