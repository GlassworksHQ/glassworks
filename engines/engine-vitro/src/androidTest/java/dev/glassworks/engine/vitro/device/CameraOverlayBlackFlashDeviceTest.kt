/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactories
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamHost
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraStreamVideoSize
import dev.glassworks.engine.vitro.camera.CameraVideoBudget
import dev.glassworks.engine.vitro.camera.pageCameraPlayers
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.hawebrtc.HaCommandChannel
import dev.glassworks.hawebrtc.HaError
import dev.glassworks.hawebrtc.HaWebRtcPlayer
import dev.glassworks.hawebrtc.HaWebRtcStream
import dev.glassworks.hawebrtc.VideoScaling
import dev.glassworks.hawebrtc.VideoViewKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Real-device PixelCopy proof (#4861 PR 2): plays a real moving camera picture (HLS, WebRTC, MJPEG via
 * `tools/vitro-camera-e2e/serve.py` passed as `-e ha_base http://127.0.0.1:8089`), opens and closes a More Info sheet,
 * a modal dialog, and a Bubble pop-up over it, and samples the camera's visible window area with [PixelCopy] on every
 * frame from 300 ms before to 1 s after each step.
 *
 * Asserts:
 * - No frame ever flashes black or empty (including HLS `detachOutput` / `attachOutput` while in sight).
 * - While covered, the camera area stays equal to the last drawn frame.
 * - After closing, a new moving frame arrives and its latency is logged under tag `CamBlackFlash`.
 */
class CameraOverlayBlackFlashDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var copyThread: HandlerThread
    private lateinit var copyHandler: Handler
    private lateinit var activity: ParityActivity
    private var haBase: String = ""
    private var wsClient: HaDashboardClient? = null

    private fun <T> onMain(block: () -> T): T {
        val out = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { out.set(runCatching(block)) }
        return out.get().getOrThrow()
    }

    @Before
    fun setUp() {
        assumeTrue("PixelCopy window capture requires API 26+", Build.VERSION.SDK_INT >= 26)
        val arg = InstrumentationRegistry.getArguments().getString("ha_base")?.trim().orEmpty()
        assumeTrue("pass -e ha_base http://127.0.0.1:8089 (tools/vitro-camera-e2e/serve.py)", arg.isNotEmpty())
        haBase = arg.trimEnd('/')
        copyThread = HandlerThread("cam-pixelcopy").apply { start() }
        copyHandler = Handler(copyThread.looper)
        registerTestWebRtc()
        val intent = Intent(instrumentation.targetContext, ParityActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ParityActivity
        onMain {
            activity.nightMode(true)
            LiveCameraFeed.stopAllForTests()
            CameraVideoBudget.reset()
        }
    }

    @After
    fun tearDown() {
        runCatching { wsClient?.close() }
        wsClient = null
        if (::activity.isInitialized) {
            onMain {
                LiveCameraFeed.stopAllForTests()
                CameraVideoBudget.reset()
                activity.root.removeAllViews()
            }
            activity.finish()
        }
        if (::copyThread.isInitialized) copyThread.quitSafely()
    }

    @Test
    fun hlsOverlayTransitionsNeverFlashBlackAndKeepLastFrame() {
        verifyTransport("camera.clarity_hls_1", CameraStreamKind.HLS)
    }

    @Test
    fun webRtcOverlayTransitionsNeverFlashBlackAndKeepLastFrame() {
        verifyTransport("camera.clarity_cam_1", CameraStreamKind.WEB_RTC)
    }

    @Test
    fun mjpegOverlayTransitionsNeverFlashBlackAndKeepLastFrame() {
        verifyTransport("camera.vitro_e2e_mjpeg", CameraStreamKind.MJPEG)
    }

    private fun verifyTransport(entityId: String, expectedKind: CameraStreamKind) {
        val store = EntityStore()
        CameraKnowledge.of(store).forget()
        val connected = CountDownLatch(1)
        val client = HaDashboardClient(
            haBase = haBase,
            tokenProvider = { _, done -> done(HaToken.Withheld("test")) },
            store = store,
            listener = object : HaDashboardClient.Listener {
                override fun onConnected(haVersion: String) { connected.countDown() }
            },
        )
        wsClient = client
        client.start("clarity-ref")
        assertTrue("HaDashboardClient failed to connect to $haBase", connected.await(15, TimeUnit.SECONDS))
        client.followEntities(setOf(entityId))

        val stateReady = waitUntil(10_000) { store[entityId] != null }
        assertTrue("entity $entityId never arrived from $haBase", stateReady)
        store.putLocal(EntityState(
            "input_boolean.test", "on",
            mapOf("friendly_name" to "Test Toggle"),
        ))

        val players = pageCameraPlayers(activity, main, haBase, { null }, { client }, store)!!
        val vv = onMain {
            val ctx = VitroCardContext(
                context = activity,
                haBase = haBase,
                store = store,
                theme = ThemeResolver.resolve(ThemeCatalog(), true),
                resources = listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")),
                accessToken = { null },
                callService = { _, _, _, _ -> },
                callWs = { msg, done -> client.callWs(msg, done) },
                subscribeWs = { msg, onEvent, onError -> client.subscribeWs(msg, onEvent, onError, resubscribe = false) },
                navigate = {},
                openMoreInfo = {},
                fetchHistory = { _, _, _ -> },
                subscribeTemplate = { _, _ -> {} },
                cameraPlayers = players,
            )
            VitroView(activity, store, Color.BLACK).apply {
                holdFirstBuildForStatesMs = 0
                session = ctx.session
                resourcesList = LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
                OpenWindows.page(this)
                activity.root.removeAllViews()
                activity.root.addView(this, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                val row = JSONObject()
                    .put("type", "horizontal-stack")
                    .put("cards", JSONArray()
                        .put(JSONObject()
                            .put("type", "picture-entity").put("entity", entityId).put("camera_view", "live")
                            .put("aspect_ratio", "16:9").put("show_name", false).put("show_state", false))
                        .put(JSONObject().put("type", "tile").put("entity", "input_boolean.test"))
                        .put(JSONObject().put("type", "tile").put("entity", "input_boolean.test"))
                        .put(JSONObject().put("type", "tile").put("entity", "input_boolean.test")))
                val rootCard = JSONObject()
                    .put("type", "vertical-stack")
                    .put("cards", JSONArray()
                        .put(row)
                        .put(JSONObject("""{"type":"custom:bubble-card","card_type":"pop-up","hash":"#pop","name":"Pop","hide_backdrop":true,"cards":[{"type":"tile","entity":"input_boolean.test"}]}""")))
                setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
                    JSONObject().put("path", "home").put("type", "panel").put("cards", JSONArray().put(rootCard))
                ))), null)
            }
        }

        // Wait for the PictureCardView and the exact requested transport to show live moving video.
        var card: PictureCardView? = null
        val playing = waitUntil(20_000) {
            onMain {
                card = findPictureCard(vv, entityId)
                val f = card?.feedForTests
                card != null && card!!.width > 0 && card!!.height > 0 && f?.shownKind == expectedKind
            }
        }
        val stateDiag = onMain {
            val f = findPictureCard(vv, entityId)?.feedForTests
            "api=${Build.VERSION.SDK_INT} expected=$expectedKind shown=${f?.shownKind} running=${f?.runningKinds}"
        }
        assertTrue("stream did not start on requested transport ($stateDiag)", playing)
        val camCard = checkNotNull(card)
        val crop = onMain { cameraUncoveredCrop(camCard) }
        Log.i(TAG, "START $entityId kind=$expectedKind api=${Build.VERSION.SDK_INT} root=${activity.root.width}x${activity.root.height} crop=$crop")

        // Confirm real moving colorful video before starting overlay transitions.
        var lastMotionDiag = ""
        val moving = waitUntil(8_000) {
            val a = captureCrop(crop)
            SystemClock.sleep(400)
            val b = captureCrop(crop)
            val d = if (a != null && b != null) diff(a, b) else -1.0
            lastMotionDiag = "lumaA=${a?.meanLuma?.let { "%.1f".format(it) }} colorA=${a?.colorFrac?.let { "%.2f".format(it) }} diff=${"%.2f".format(d)}"
            a != null && b != null && a.meanLuma >= MIN_LUMA && a.colorFrac >= MIN_COLOR_FRAC &&
                b.meanLuma >= MIN_LUMA && b.colorFrac >= MIN_COLOR_FRAC && d >= MOTION_THRESHOLD
        }
        assertTrue("camera $entityId ($expectedKind) is not rendering moving colored video in $crop ($lastMotionDiag)", moving)

        // 1. More Info sheet (centered dialog on 1600×900 with translucent scrim over top-left camera crop).
        val shownAt = java.util.concurrent.atomic.AtomicLong(0L)
        val closedAt = java.util.concurrent.atomic.AtomicLong(0L)
        val trace = object : dev.glassworks.engine.vitro.cards.MoreInfoSheet.Trace {
            override fun entered(wide: Boolean, durationMs: Long) {}
            override fun shown() { shownAt.set(SystemClock.elapsedRealtime()) }
            override fun graph(chart: View) {}
            override fun closed() { closedAt.set(SystemClock.elapsedRealtime()) }
        }
        runOverlayCycle(
            label = "$expectedKind/more-info",
            crop = crop,
            hasScrimOverCrop = true,
            openAction = {
                shownAt.set(0L)
                onMain { vv.openMoreInfo("input_boolean.test", trace) }
            },
            closeAction = {
                closedAt.set(0L)
                onMain { vv.closeMoreInfo() }
            },
            openSettledAt = { shownAt.get().takeIf { it > 0L }?.plus(120L) },
            closeSettledAt = { closedAt.get().takeIf { it > 0L }?.plus(50L) },
        )

        // 2. Modal dialog (separate window at bottom of screen; activity window pixels are completely unmodified).
        val dialogRef = AtomicReference<Dialog?>(null)
        runOverlayCycle(
            label = "$expectedKind/modal-dialog",
            crop = crop,
            hasScrimOverCrop = false,
            openAction = {
                onMain {
                    val d = Dialog(activity).apply {
                        setContentView(FrameLayout(activity).apply {
                            setBackgroundColor(0xFF222222.toInt())
                            minimumWidth = 320
                            minimumHeight = 200
                        })
                        window?.apply {
                            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                            setGravity(Gravity.BOTTOM or Gravity.END)
                            setLayout(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
                        }
                        show()
                    }
                    dialogRef.set(d)
                    OpenWindows.add(OpenWindows.Window(activity, dialog = d) {})
                }
            },
            closeAction = { onMain { dialogRef.getAndSet(null)?.dismiss() } },
        )

        // 3. Bubble pop-up (hide_backdrop: true, short bottom sheet; camera top crop completely unmodified).
        runOverlayCycle(
            label = "$expectedKind/bubble-popup",
            crop = crop,
            hasScrimOverCrop = false,
            openAction = {
                onMain {
                    val viewCfg = vv.dashboard!!.views[vv.currentViewIndex]
                    vv.popUps.follow(viewCfg, "$haBase/lovelace/home#pop")
                }
            },
            closeAction = { onMain { vv.popUps.close() } },
        )
    }

    private fun runOverlayCycle(
        label: String,
        crop: Rect,
        hasScrimOverCrop: Boolean,
        openAction: () -> Unit,
        closeAction: () -> Unit,
        openSettledAt: () -> Long? = { null },
        closeSettledAt: () -> Long? = { null },
    ) {
        // ---- OPEN: record 300 ms before through 1300 ms after ----
        val openRec = FrameRecorder(crop)
        openRec.start()
        SystemClock.sleep(320)
        val openAt = SystemClock.elapsedRealtime()
        openAction()
        val openDoneAt = SystemClock.elapsedRealtime()
        SystemClock.sleep(1_350)
        val openFrames = openRec.stop()

        assertTrue("$label open: too few PixelCopy frames (${openFrames.size})", openFrames.size >= 10)
        val openWindow = openFrames.filter { it.tMs in (openAt - 300)..(openDoneAt + 1_300) }
        assertNoBlackOrEmpty("$label open", openWindow, openAt)

        val settleAt = openSettledAt() ?: (openDoneAt + if (hasScrimOverCrop) 450L else 250L)
        val settled = openWindow.filter { it.tMs >= settleAt }
        assertTrue("$label open: no settled frames after $settleAt (last=${openWindow.lastOrNull()?.tMs})", settled.size >= 5)
        // On slow software GL (API 34 swangle_indirect + Dialog window creation), a single already-in-flight
        // eglSwapBuffers/MediaCodec release can latch once after setRendering(false); once latched, all remaining
        // frames while covered must be bit-stable (0.00 drift). Continuous playback (15 fps) would change many times.
        val changes = ArrayList<String>()
        var coveredRef = settled.first()
        var maxCoveredDrift = 0.0
        var lateSwaps = 0
        for (i in 1 until settled.size) {
            val f = settled[i]
            val d = diff(coveredRef, f)
            if (d > FROZEN_TOLERANCE) {
                changes += "+${f.tMs - openAt}ms(d=${"%.2f".format(d)},luma=${"%.1f".format(f.meanLuma)})"
                lateSwaps++
                coveredRef = f
            } else if (d > maxCoveredDrift) {
                maxCoveredDrift = d
            }
        }
        val tailFrames = settled.count { it.tMs >= coveredRef.tMs }
        val tailSpanMs = (settled.last().tMs - coveredRef.tMs).coerceAtLeast(0L)
        assertTrue(
            "$label did not freeze while covered: lateSwaps=$lateSwaps tailFrames=$tailFrames tailSpanMs=$tailSpanMs " +
                "refAt=+${settled.first().tMs - openAt}ms changes=$changes",
            lateSwaps <= 1 && tailFrames >= 4 && tailSpanMs >= 350L,
        )
        var preCoverMatchDiff = Double.NaN
        if (!hasScrimOverCrop) {
            // Without a scrim over the crop, the frozen frame must match the live video right around openAt (not a
            // black/empty frame or stale poster).
            val aroundOpen = openWindow.filter { it.tMs in (openAt - 120)..(openDoneAt + 150) && it !== coveredRef }
            assertTrue("$label open: no pre-cover frames near openAt", aroundOpen.isNotEmpty())
            preCoverMatchDiff = aroundOpen.minOf { diff(it, coveredRef) }
            assertTrue(
                "$label covered frame does not match last drawn frame (minDiff=${"%.2f".format(preCoverMatchDiff)})",
                preCoverMatchDiff <= PRE_COVER_TOLERANCE,
            )
        }

        // ---- CLOSE: record 300 ms before through 1000 ms after ----
        val closeRec = FrameRecorder(crop)
        closeRec.start()
        SystemClock.sleep(320)
        val closeAt = SystemClock.elapsedRealtime()
        closeAction()
        val closeDoneAt = SystemClock.elapsedRealtime()
        SystemClock.sleep(1_100)
        val closeFrames = closeRec.stop()

        assertTrue("$label close: too few PixelCopy frames (${closeFrames.size})", closeFrames.size >= 10)
        val closeWindow = closeFrames.filter { it.tMs in (closeAt - 300)..(closeDoneAt + 1_050) }
        assertNoBlackOrEmpty("$label close", closeWindow, closeAt)

        // Verify a new moving video frame arrives after close and report exact latency.
        val resumeMs: Long? = if (!hasScrimOverCrop) {
            val beforeClose = closeWindow.lastOrNull { it.tMs <= closeAt } ?: coveredRef
            closeWindow.firstOrNull { it.tMs > closeAt && diff(beforeClose, it) >= MOTION_THRESHOLD }?.let { it.tMs - closeAt }
        } else {
            val afterScrimAt = closeSettledAt() ?: (closeDoneAt + 400L)
            val afterScrim = closeWindow.filter { it.tMs >= afterScrimAt }
            val base = afterScrim.firstOrNull()
            if (base == null) null
            else afterScrim.firstOrNull { diff(base, it) >= MOTION_THRESHOLD }?.let { it.tMs - closeAt }
        }
        assertNotNull("$label close: no new video frame arrived within 1000 ms after close", resumeMs)
        val minLuma = (openWindow + closeWindow).minOf { it.meanLuma }
        val minColor = (openWindow + closeWindow).minOf { it.colorFrac }
        Log.i(
            TAG,
            "PASS $label api=${Build.VERSION.SDK_INT} openFrames=${openWindow.size} closeFrames=${closeWindow.size} " +
                "minLuma=${"%.1f".format(minLuma)} minColor=${"%.2f".format(minColor)} " +
                "lateSwaps=$lateSwaps coveredDrift=${"%.2f".format(maxCoveredDrift)} preMatch=${"%.2f".format(preCoverMatchDiff)} resumeMs=$resumeMs",
        )
    }

    private fun assertNoBlackOrEmpty(phase: String, frames: List<FrameSample>, anchorMs: Long) {
        for (f in frames) {
            assertTrue(
                "$phase BLACK/EMPTY FLASH at ${f.tMs - anchorMs}ms: meanLuma=${"%.1f".format(f.meanLuma)} colorFrac=${"%.3f".format(f.colorFrac)}",
                f.meanLuma >= MIN_LUMA && f.colorFrac >= MIN_COLOR_FRAC,
            )
        }
    }

    private inner class FrameRecorder(private val crop: Rect) {
        private val samples = CopyOnWriteArrayList<FrameSample>()
        private val running = AtomicBoolean(false)
        private val inFlight = AtomicBoolean(false)
        private val cb = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running.get()) return
                Choreographer.getInstance().postFrameCallback(this)
                if (!inFlight.compareAndSet(false, true)) return
                val ts = SystemClock.elapsedRealtime()
                val bmp = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
                try {
                    PixelCopy.request(activity.window, crop, bmp, { res ->
                        try {
                            if (res == PixelCopy.SUCCESS) samples += analyze(ts, bmp)
                        } finally {
                            bmp.recycle()
                            inFlight.set(false)
                        }
                    }, copyHandler)
                } catch (_: Exception) {
                    bmp.recycle()
                    inFlight.set(false)
                }
            }
        }

        fun start() {
            running.set(true)
            main.post { Choreographer.getInstance().postFrameCallback(cb) }
        }

        fun stop(): List<FrameSample> {
            running.set(false)
            // Wait briefly for any single in-flight PixelCopy callback to finish cleanly.
            val end = SystemClock.elapsedRealtime() + 200
            while (inFlight.get() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(5)
            return samples.toList()
        }
    }

    private fun captureCrop(crop: Rect): FrameSample? {
        val latch = CountDownLatch(1)
        val out = AtomicReference<FrameSample?>(null)
        val bmp = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
        val ts = SystemClock.elapsedRealtime()
        try {
            PixelCopy.request(activity.window, crop, bmp, { res ->
                try {
                    if (res == PixelCopy.SUCCESS) out.set(analyze(ts, bmp))
                } finally {
                    bmp.recycle()
                    latch.countDown()
                }
            }, copyHandler)
            latch.await(1, TimeUnit.SECONDS)
        } catch (_: Exception) {
            bmp.recycle()
        }
        return out.get()
    }

    private class FrameSample(val tMs: Long, val meanLuma: Double, val colorFrac: Double, val argb: IntArray)

    private fun analyze(tMs: Long, bmp: Bitmap): FrameSample {
        // Downsample 4x for fast per-frame comparison while keeping full spatial coverage of the crop.
        val sw = (bmp.width / 4).coerceAtLeast(16)
        val sh = (bmp.height / 4).coerceAtLeast(12)
        val scaled = Bitmap.createScaledBitmap(bmp, sw, sh, false)
        val px = IntArray(sw * sh)
        scaled.getPixels(px, 0, sw, 0, 0, sw, sh)
        scaled.recycle()
        var lumaSum = 0.0
        var colored = 0
        for (c in px) {
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            lumaSum += 0.299 * r + 0.587 * g + 0.114 * b
            val mx = maxOf(r, maxOf(g, b))
            val mn = minOf(r, minOf(g, b))
            if (mx - mn >= 24) colored++
        }
        return FrameSample(tMs, lumaSum / px.size, colored.toDouble() / px.size, px)
    }

    private fun diff(a: FrameSample, b: FrameSample): Double {
        val n = minOf(a.argb.size, b.argb.size)
        var sum = 0L
        for (i in 0 until n) {
            val ca = a.argb[i]
            val cb = b.argb[i]
            sum += abs(((ca shr 16) and 0xFF) - ((cb shr 16) and 0xFF)) +
                abs(((ca shr 8) and 0xFF) - ((cb shr 8) and 0xFF)) +
                abs((ca and 0xFF) - (cb and 0xFF))
        }
        return sum.toDouble() / (n * 3.0)
    }

    /**
     * Full interior of the top-left camera card (1st of 4 in a full-width panel row on 1600×900 @ 160 dpi):
     * card sits at x ≈ 0..394 px while centered More Info (580 dp) sits at x ≈ 510..1090 px, Bubble pop-up is centered,
     * and modal dialog sits bottom-right, so PixelCopy sees the entire camera directly (or through More Info's scrim).
     */
    private fun cameraUncoveredCrop(card: View): Rect {
        val loc = IntArray(2).also(card::getLocationInWindow)
        val w = card.width
        val h = card.height
        return Rect(
            loc[0] + (w * 0.08f).toInt(),
            loc[1] + (h * 0.08f).toInt(),
            loc[0] + (w * 0.92f).toInt(),
            loc[1] + (h * 0.92f).toInt(),
        )
    }

    private fun findPictureCard(root: View, entityId: String): PictureCardView? {
        if (root is PictureCardView && root.cameraForTests == entityId) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findPictureCard(root.getChildAt(i), entityId)?.let { return it }
        }
        return null
    }

    private fun waitUntil(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (cond()) return true
            SystemClock.sleep(50)
        }
        return cond()
    }

    /** Registers `HaWebRtcPlayer` (exact `VitroWebRtc` options) for device tests in `:engine-vitro`. */
    private fun registerTestWebRtc() {
        CameraStreamFactories.register(CameraStreamKind.WEB_RTC) { host ->
            object : CameraStreamFactory {
                override fun create(entityId: String, kind: CameraStreamKind): CameraStream? {
                    if (kind != CameraStreamKind.WEB_RTC) return null
                    val channel = object : HaCommandChannel {
                        override fun call(command: JSONObject, onResult: (Any?) -> Unit, onError: (HaError) -> Unit) {
                            host.callWs(command) { ok, res, err ->
                                if (ok) onResult(res.takeUnless { it == JSONObject.NULL })
                                else onError(HaError.fromJson(err))
                            }
                        }
                        override fun subscribe(command: JSONObject, onEvent: (JSONObject) -> Unit, onError: (HaError) -> Unit): HaCommandChannel.Subscription {
                            val cancel = host.subscribeWs(command, onEvent) { err -> onError(HaError.fromJson(err)) }
                            return HaCommandChannel.Subscription { cancel() }
                        }
                    }
                    val opts = HaWebRtcPlayer.Options(
                        stream = HaWebRtcStream.Options(audio = false, idleTeardownMs = 0),
                        scaling = VideoScaling.STRETCH,
                        view = VideoViewKind.TEXTURE_VIEW,
                    )
                    val player = HaWebRtcPlayer(host.context, channel, entityId, opts)
                    return object : CameraStream, CameraStreamVideoSize {
                        override val view: View get() = player.view
                        override var listener: CameraStream.Listener? = null
                        override val videoWidth: Int get() = player.videoWidth
                        override val videoHeight: Int get() = player.videoHeight
                        override val closeWhenHidden: Boolean get() = true
                        override val surfaceReady: Boolean get() = player.surfaceReady
                        private var closed = false
                        init {
                            player.onSurface = { ready -> if (!closed) { if (ready) listener?.onSurfaceReady() else listener?.onSurfaceLost() } }
                            player.listener = object : HaWebRtcPlayer.Listener, HaWebRtcPlayer.FrameDemand {
                                override fun onFirstFrame(sinceStartMs: Long, width: Int, height: Int) { if (!closed) listener?.onFirstFrame(sinceStartMs) }
                                override fun onFrameRendered() { if (!closed) listener?.onFrameRendered() }
                                override val wantsFrames: Boolean get() = !closed && listener?.wantsFrames == true
                                override fun onError(error: HaError) { if (!closed) listener?.onError("${error.code}: ${error.message}") }
                            }
                        }
                        override fun start() = player.start()
                        override fun setActive(active: Boolean) = player.setActive(active)
                        override fun connectionRestored() = player.connectionRestored()
                        override fun setRendering(rendering: Boolean) = player.setRendering(rendering)
                        override fun close() { if (!closed) { closed = true; listener = null; player.close() } }
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "CamBlackFlash"
        const val MIN_LUMA = 18.0
        const val MIN_COLOR_FRAC = 0.15
        const val FROZEN_TOLERANCE = 1.0
        const val PRE_COVER_TOLERANCE = 3.0
        const val MOTION_THRESHOLD = 1.2
    }
}
