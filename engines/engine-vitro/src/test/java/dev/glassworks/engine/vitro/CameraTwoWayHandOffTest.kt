/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.KeyEvent
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraTalkPage
import dev.glassworks.engine.vitro.camera.CameraMicrophone
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.CameraStreamBadge
import dev.glassworks.engine.vitro.cards.CameraStatus
import dev.glassworks.engine.vitro.cards.CameraTalkRow
import dev.glassworks.engine.vitro.cards.CameraViewport
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.device.DialogPending
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.ui.MdiIconView
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.camera.CameraStreamChoice
import dev.glassworks.engine.vitro.cards.MoreInfoRoute
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * HA 2026.12's camera More Info shows a microphone button for a camera whose `camera/capabilities` say `two_way_audio`
 * (frontend 20261125.1, `more-info-camera.ts` `_capabilitiesChanged`; the button is drawn whatever the stream, and only
 * disabled off WebRTC). Without a talk-capable player the dialog is HA's: from the start when the
 * connection already knows, and as soon as the answer comes while the sheet shows (HA's dialog has no button until
 * then either). One-way cameras and stills use HA's player for playback, audio, zoom and fullscreen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CameraTwoWayHandOffTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /**
     * A test that fails with its sheet open leaves that sheet's Talk player in one of CameraVideoBudget's 4 decoder
     * slots, so four such failures filled the budget and every later sheet in the run opened no player (#2984). Close
     * every feed, empty the budget and forget a microphone grant after each test, whatever happened in it.
     */
    @After
    fun releaseFeeds() {
        LiveCameraFeed.stopAllForTests()
        dev.glassworks.engine.vitro.camera.CameraVideoBudget.reset()
        CameraTalkPage.resetForTests()
    }
    private val store = EntityStore()
    private val id = "camera.front_door"

    private fun camera(features: Int = CameraStreamChoice.FEATURE_STREAM) =
        EntityState(id, "streaming", mapOf("friendly_name" to "Front door", "supported_features" to features))

    private fun capabilities(twoWay: Any?) = JSONObject().put("frontend_stream_types", JSONArray().put("web_rtc")).apply {
        if (twoWay != null) put("two_way_audio", twoWay)
    }

    /** HA answers [entityId]'s `camera/capabilities` with [result], as the camera's players ask it. */
    private fun answer(result: JSONObject, ok: Boolean = true, entityId: String = id) =
        CameraKnowledge.of(store).ask(entityId, { reply -> reply(ok, result) }) { _, _ -> }

    private fun ctx(
        players: CameraPlayers? = null,
        dark: Boolean = true,
        cloud: Boolean = false,
        entities: EntityStore = store,
        base: String = FakeHaServer.BASE,
        pageStorage: () -> JSONObject? = { null },
        version: String? = null,
        callWs: (JSONObject, (Boolean, Any?, JSONObject?) -> Unit) -> Unit = { _, done -> done(false, null, null) },
    ) = VitroCardContext(
        haConfig = { JSONObject().put("components", JSONArray().apply { if (cloud) put("cloud") }).apply { version?.let { put("version", it) } } },
        callWs = callWs,
        cameraPlayers = players, pageStorage = pageStorage,
        context = activity, haBase = base, store = entities,
        theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** The controls have faded and the picture has moved (`transition`, 250 ms at most). */
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))

    /** #2984: four sheets a failed test left open no longer keep the next test's sheet from opening its Talk player. */
    @Test @Config(qualifiers = "w720dp-h1280dp-port-mdpi")
    fun theTeardownFreesTheSlotsOfSheetsAFailedTestLeftOpen() {
        var created = 0
        val streams = ArrayList<LiveCameraFeedTest.FakeStream>()
        fun openTalkSheet() {
            val stream = LiveCameraFeedTest.FakeStream(CameraStreamKind.WEB_RTC, activity).also { streams += it }
            val factory = object : CameraStreamFactory {
                override val supportsTalk = true
                override fun createForTalk(entityId: String): CameraStream {
                    created++
                    return stream
                }
                override fun create(entityId: String, kind: CameraStreamKind) = error("expected the Talk player")
            }
            val context = ctx(CameraPlayers(mapOf(CameraStreamKind.WEB_RTC to factory)))
            context.session.cameraTalk = CameraTalkPage(RecordingHost())
            // Its own activity, as each test has: a failed test's window stays up with its sheet in it.
            val host = Robolectric.buildActivity(Activity::class.java).setup().get()
            val sheet = MoreInfoSheet(context) {}
            host.setContentView(sheet)
            showWindow(host.window.decorView)
            sheet.show(id)
            idle()
            sheet.measure(MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1280, MeasureSpec.EXACTLY))
            sheet.layout(0, 0, 720, 1280)
            idle()
        }
        store.putLocal(camera())
        answer(capabilities(true))
        repeat(4) { openTalkSheet() }
        assertEquals("four sheets, each with its Talk player", 4, created)
        val leftOpen = streams.toList()
        releaseFeeds()
        // Closed by the teardown, not only let past it: emptying the budget alone would admit the next player.
        assertTrue("the teardown closes every player a failed test left open", leftOpen.all { it.closed })
        openTalkSheet()
        assertEquals("the next test's sheet still opens its player", 5, created)
    }

    private fun badge(sheet: MoreInfoSheet, aria: String): View? {
        val views = ArrayList<View>()
        sheet.findViewsWithText(views, aria, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return views.singleOrNull { it.isShown && it.contentDescription == aria }
    }

    private fun showsLive(sheet: MoreInfoSheet) = badge(sheet, "Live") != null

    @Test @Config(qualifiers = "mdpi")
    fun streamBadgeFollowsTheVisiblePlayerAndOpensConnectionDetails() {
        val rows = JSONArray(java.io.File("src/test/resources/dev/glassworks/engine/vitro/camera-badge.json").readText())
        assertEquals(16, rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            // An unavailable camera and a lost connection have no player here: CameraBadgeStateTest covers their badge.
            if (row.has("unavailable") || row.has("disconnected")) continue
            val kinds = JSONArray()
            if (!row.isNull("type") && row.getString("type") != "mjpeg") kinds.put(row.getString("type"))
            if (row.has("upgrading")) kinds.put(row.getString("upgrading"))
            store.putLocal(camera())
            CameraKnowledge.of(store).forget()
            if (!row.isNull("type")) answer(capabilities(false).put("frontend_stream_types", kinds))
            val factory = object : CameraStreamFactory {
                override fun create(entityId: String, kind: CameraStreamKind) = object : CameraStream {
                    override val view = View(activity)
                    override var listener: CameraStream.Listener? = null
                    override fun start() {
                        if (!row.has("upgrading") || kind == CameraStreamKind.HLS) listener?.onFirstFrame(1)
                    }
                    override fun setActive(active: Boolean) {}
                    override fun close() {}
                }
            }
            val context = ctx(CameraPlayers(CameraStreamKind.entries.associateWith { factory }), row.getBoolean("dark")) { _, _ -> }
            val sheet = MoreInfoSheet(context) {}
            activity.setContentView(sheet)
            showWindow(activity.window.decorView)
            sheet.show(id)
            idle()
            val clock = shadowOf(Looper.getMainLooper())
            if (row.has("upgrading")) clock.idleFor(java.time.Duration.ofMillis(LiveCameraFeed.EXTRA_DELAY_MS))
            val aria = row.getString("aria")
            val button = requireNotNull(badge(sheet, aria)) { "missing $aria" }
            assertTrue(button.isClickable && button.isFocusable)
            assertEquals(android.widget.Button::class.java.name, button.accessibilityClassName)
            button.measure(0, 0)
            assertEquals(row.getInt("height"), button.measuredHeight)
            val children = button as android.widget.LinearLayout
            val label = children.getChildAt(1) as android.widget.TextView
            assertEquals(row.getString("label"), label.text.toString())
            assertEquals(row.getInt("size"), label.textSize.toInt())
            val dot = children.getChildAt(0)
            assertEquals(row.getInt("dot"), dot.measuredWidth)
            val fill = dot.background as android.graphics.drawable.GradientDrawable
            assertEquals(requireNotNull(ThemeResolver.parseColor(row.getString("color"))), fill.color?.defaultColor)
            // 20261125.5 dropped the upgrade's spinner and second protocol: the dot and the label alone.
            assertFalse(row.getBoolean("spinner"))
            assertEquals(2, children.childCount)
            val lp = button.layoutParams as android.view.ViewGroup.MarginLayoutParams
            assertEquals(row.getInt("x"), lp.marginStart)
            assertEquals(row.getInt("y"), lp.topMargin)
            button.performClick()
            idle()
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            assertTrue(dialog.isShowing)
            fun hasText(label: String): Boolean {
                val matches = ArrayList<View>()
                dialog.window!!.decorView.findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT)
                return matches.any { it.isShown }
            }
            assertTrue(hasText("Stream connection"))
            assertEquals(!row.isNull("type"), hasText("In use"))
            assertEquals(row.has("upgrading"), hasText("Connecting"))
            if (row.has("upgrading")) {
                fun protocolWithTag(tag: String): String {
                    val matches = ArrayList<View>()
                    dialog.window!!.decorView.findViewsWithText(matches, tag, View.FIND_VIEWS_WITH_TEXT)
                    val chip = matches.filterIsInstance<android.widget.TextView>().single { it.isShown && it.text.toString() == tag }
                    val column = (chip.parent as android.view.ViewGroup).getChildAt(1) as android.view.ViewGroup
                    return listOf("HLS", "WebRTC").single { name ->
                        val titles = ArrayList<View>()
                        column.findViewsWithText(titles, name, View.FIND_VIEWS_WITH_TEXT)
                        titles.filterIsInstance<android.widget.TextView>().any { it.text.toString() == name }
                    }
                }
                assertEquals("HLS", protocolWithTag("In use"))
                assertEquals("WebRTC", protocolWithTag("Connecting"))
            }
            assertEquals(row.optString("type") == "mjpeg", hasText("series of still images"))
            dialog.dismiss()
            idle()
            clock.idleFor(java.time.Duration.ofSeconds(4))
            assertTrue(button.isShown)
            // Only a stream that isn't live keeps it over the picture: an upgrade in the background no longer does.
            assertEquals(if (row.isNull("type")) 1f else 0f, button.alpha, 0f)
            sheet.dismiss()
            idle()
        }
    }

    private fun playerWithBadge(): CameraStreamBadge {
        val frame = android.widget.FrameLayout(activity)
        val poster = android.widget.ImageView(activity)
        val stream = android.widget.FrameLayout(activity)
        val button = CameraStreamBadge(ctx()) { null }
        frame.addView(poster)
        frame.addView(stream)
        frame.addView(button, android.widget.FrameLayout.LayoutParams(-2, -2).apply {
            leftMargin = 12
            topMargin = 12
        })
        activity.setContentView(frame)
        showWindow(activity.window.decorView)
        frame.measure(MeasureSpec.makeMeasureSpec(360, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(240, MeasureSpec.EXACTLY))
        frame.layout(0, 0, 360, 240)
        button.clearFocus()
        return button
    }

    private fun View.pixels() = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    @Test fun aCaptureHoldsTheControlsHiddenThroughAStatusChangeAndThenLetsThemGo() {
        // A device parity capture settles Vitro's camera controls hidden and holds them so (#2930), as the web probe
        // settles HA's overlay with `_hideControls` and holds `_showControls` aside (#2940). Outside a capture nothing
        // changes: the next status change shows them again.
        val button = playerWithBadge()
        var overlay: Boolean? = null
        button.onControls = { overlay = it }
        button.update(CameraStatus(CameraStreamKind.HLS, connecting = false))
        assertEquals("shown after a status change", 1f, button.alpha, 0f)
        val hold = dev.glassworks.engine.vitro.device.CameraControlsHold.hold(sequenceOf(button))
        assertEquals("hidden at once for the capture", 0f, button.alpha, 0f)
        assertEquals(false, overlay)
        button.update(CameraStatus(CameraStreamKind.WEB_RTC, connecting = false))
        button.reveal()
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
        assertEquals("a status change mid-capture doesn't show them", 0f, button.alpha, 0f)
        assertEquals(false, overlay)
        button.update(CameraStatus(CameraStreamKind.WEB_RTC, connecting = true))
        assertEquals("connecting shows the badge, as HA's does", 1f, button.alpha, 0f)
        assertEquals("but not the controls", false, overlay)
        hold.close()
        button.update(CameraStatus(CameraStreamKind.HLS, connecting = false))
        assertEquals("after the capture a status change shows them again", 1f, button.alpha, 0f)
        assertEquals(true, overlay)
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun aZoomedCaptureHoldsTheControlsUpOverThePictureTwoTapsZoom() {
        val camera = waitingCamera()
        val live = dev.glassworks.engine.vitro.device.VitroDump.all(camera.sheet).filterIsInstance<CameraStreamBadge>().single()
        val full = requireNotNull(badge(camera.sheet, "Full screen"))
        val hold = dev.glassworks.engine.vitro.device.CameraControlsHold.hold(dev.glassworks.engine.vitro.device.VitroDump.all(camera.sheet), zoomed = true)
        assertEquals(2f, camera.surface.scaleX, 0f)
        assertEquals("around the middle", -camera.frame.width / 2f, camera.surface.translationX, 0.5f)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        assertEquals("up for as long as it takes", 1f, full.alpha, 0f)
        val reset = requireNotNull(badge(camera.sheet, "Reset zoom"))
        assertTrue(reset.isShown)
        val middle = { v: View -> val at = IntArray(2); v.getLocationInWindow(at); at[1] + v.height / 2f }
        assertEquals("the badge is level with it", middle(reset), middle(live), 1f)
        assertTrue("and the mute button with them", requireNotNull(badge(camera.sheet, "Mute")).isShown)
        hold.close()
        live.reveal()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        assertEquals("then they go as always", 0f, full.alpha, 0f)
        camera.sheet.dismiss()
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun aFocusedBadgesOutlineGoesWithItWhenTheRowGrows() {
        val camera = waitingCamera()
        val live = dev.glassworks.engine.vitro.device.VitroDump.all(camera.sheet).filterIsInstance<CameraStreamBadge>().single()
        val outline = org.robolectric.util.ReflectionHelpers.getField<Drawable>(live, "outline")
        live.isFocusableInTouchMode = true
        assertTrue(live.requestFocus())
        val gap = live.top - outline.bounds.top
        dev.glassworks.engine.vitro.device.VitroDump.all(camera.sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.CameraPlayerOverlay>().single().zoomMiddle()
        val down = live.translationY.toInt()
        assertTrue("the reset button is taller: $down", down > 0)
        assertEquals("around it, over", live.top + down - gap, outline.bounds.top)
        assertEquals("and under", live.bottom + down + gap, outline.bounds.bottom)
        requireNotNull(badge(camera.sheet, "Reset zoom")).performClick()
        settle()
        assertEquals("and back", live.top - gap, outline.bounds.top)
        camera.sheet.dismiss()
    }

    @Test fun aScreenThatFailsMidCaptureLetsTheControlsGo() {
        // DeviceParityRun closes the hold in the screen's `finally`: a screen that fails halfway leaves no camera held for
        // the next, as its Talk player (TalkPlayerTest).
        val button = playerWithBadge()
        // Past connecting, so a held badge is hidden (a connecting one shows, as HA's does).
        button.update(CameraStatus(CameraStreamKind.HLS, connecting = false))
        val halfway = IllegalStateException("the screen failed mid-capture")
        val thrown = runCatching {
            dev.glassworks.engine.vitro.device.CameraControlsHold.hold(sequenceOf(button)).use {
                assertEquals(0f, button.alpha, 0f)
                throw halfway
            }
        }.exceptionOrNull()
        assertTrue(thrown === halfway)
        // 20261125.5 shows the controls when whether it's live changes (not the stream type): away and back.
        button.update(CameraStatus(connecting = false, unavailable = true))
        button.update(CameraStatus(CameraStreamKind.WEB_RTC, connecting = false))
        settle()
        assertEquals("let go: the next status change shows the controls", 1f, button.alpha, 0f)
    }

    @Test fun nothingOutsideTheHarnessHoldsTheControls() {
        // The hold is the device parity harness's: product code never turns it on.
        val setters = java.io.File("src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""captureHold\s*=\s*true""").containsMatchIn(it.readText()) }.map { it.path }.toList()
        assertEquals(emptyList<String>(), setters)
    }

    @Test @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun badgeBorderBlendsOverTheEntireScrimIncludingTheOuterPixel() {
        val button = playerWithBadge()
        val frame = button.parent as android.widget.FrameLayout
        frame.getChildAt(0).setBackgroundColor(0xff37495e.toInt())
        val pixels = frame.pixels()
        val x = button.left + button.width / 2
        // GeckoView at 1.5x, ha-camera-stream-badge.ts. 15% white over 45% black over the picture.
        assertEquals(0xff404852.toInt(), pixels.getPixel(x, button.top))
        assertEquals(0xff1e2834.toInt(), pixels.getPixel(x, button.top + 1))
        assertEquals(13, button.getChildAt(0).left)
        assertEquals(31, button.getChildAt(1).left)
    }

    @Test @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun badgeKeyboardOutlineLeavesATwoCssPixelGapAndClearsOnBlur() {
        val button = playerWithBadge()
        val frame = button.parent as android.widget.FrameLayout
        frame.setBackgroundColor(Color.BLACK)
        val x = button.left + button.width / 2
        assertTrue(button.requestFocusFromTouch())
        val pixels = frame.pixels()
        for (offset in 1..6) {
            assertEquals("offset $offset", if (offset <= 3) Color.BLACK else Color.WHITE, pixels.getPixel(x, button.top - offset))
        }
        frame.isFocusableInTouchMode = true
        assertTrue(frame.requestFocus())
        assertEquals(Color.BLACK, frame.pixels().getPixel(x, button.top - 5))
    }

    @Test @Config(sdk = [23], qualifiers = "mdpi")
    fun legacyBadgeDrawsItsOwnWhiteOutlineOnFocus() {
        val button = playerWithBadge()
        // Robolectric's API 23 canvas doesn't rasterize the stroke. Check the actual overlay drawable.
        val ring = org.robolectric.util.ReflectionHelpers.getField<GradientDrawable>(button, "outline")
        assertNull(ring.callback)
        assertTrue(button.requestFocusFromTouch())
        (button.parent as View).pixels()
        assertTrue("focus attaches the ring to the overlay", ring.callback != null && ring.isVisible)
        assertEquals(Color.WHITE, shadowOf(ring).strokeColor)
        assertEquals(2, shadowOf(ring).strokeWidth)
        assertEquals(button.top - 4, ring.bounds.top)
    }

    @Test @Config(sdk = [29], qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun keyboardFocusLeavesTheBadgeFillAndCornersAlone() {
        val button = playerWithBadge()
        val frame = button.parent as android.widget.FrameLayout
        frame.setBackgroundColor(0xff37495e.toInt())
        val x = button.left + 5
        val y = button.top + button.height / 2
        assertEquals(0xff1e2834.toInt(), frame.pixels().getPixel(x, y))
        assertTrue(button.requestFocusFromTouch())
        assertTrue(button.isFocused)
        val focused = frame.pixels()
        assertEquals("45% black over the picture", 0xff1e2834.toInt(), focused.getPixel(x, y))
        assertEquals("outside the pill", 0xff37495e.toInt(), focused.getPixel(button.left, button.top))
        assertFalse("only the white outline should indicate focus", button.defaultFocusHighlightEnabled)
    }

    @Test @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun focusedBadgeInvalidatesTheNewOutlineWhenItsStateWidensIt() {
        val button = playerWithBadge()
        val frame = button.parent as View
        // "Live" to the wider "Unavailable" (20261125.5 has no upgrade segment to widen it).
        fun showHls(unavailable: Boolean) {
            button.update(if (unavailable) CameraStatus(connecting = false, unavailable = true) else CameraStatus(CameraStreamKind.HLS, connecting = false))
            frame.measure(MeasureSpec.makeMeasureSpec(360, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(240, MeasureSpec.EXACTLY))
            frame.layout(0, 0, 360, 240)
        }
        showHls(false)
        assertTrue(button.requestFocusFromTouch())
        val outline = org.robolectric.util.ReflectionHelpers.getField<Drawable>(button, "outline")
        val overlay = requireNotNull(outline.callback)
        val old = outline.copyBounds()
        val damage = Rect()
        val observer = object : Drawable.Callback by overlay {
            override fun invalidateDrawable(who: Drawable) {
                damage.union(who.bounds)
                overlay.invalidateDrawable(who)
            }
        }
        outline.callback = observer
        try {
            showHls(true)
            assertTrue(button.isFocused)
            assertTrue(outline.bounds.right > old.right)
            assertTrue(damage.contains(old))
            assertTrue("damage $damage must reach ${outline.bounds}", damage.contains(outline.bounds))
        } finally {
            outline.callback = overlay
        }
    }

    @Test @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun badgeKeepsThePictureEdgeSharpLikeTheShippedFrontend() {
        val button = playerWithBadge()
        val frame = button.parent as android.widget.FrameLayout
        frame.getChildAt(0).setBackgroundColor(Color.BLACK)
        val x = button.left + button.width / 2
        val stream = frame.getChildAt(1) as android.widget.FrameLayout
        stream.addView(View(activity).apply { setBackgroundColor(Color.WHITE) })
        stream.getChildAt(0).layout(x, 0, frame.width, frame.height)
        val pixels = frame.pixels()
        // Both Chromium and GeckoView draw a sharp edge under the 45% black scrim.
        // The 20261125.1 bundle omits the source's backdrop-filter declaration.
        fun red(dx: Int) = Color.red(pixels.getPixel(x + dx, button.top + 5))
        assertEquals(0, red(-1))
        assertEquals(140, red(0))
        assertEquals(Color.WHITE, pixels.getPixel(x, button.top - 1))
        stream.visibility = View.GONE
        assertEquals(Color.BLACK, frame.pixels().getPixel(x, button.top + 5))
    }

    @Test @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun badgeNeverReadsBackThePlayingCameraTexture() {
        val button = playerWithBadge()
        val frame = button.parent as android.widget.FrameLayout
        val stream = frame.getChildAt(1) as android.widget.FrameLayout
        var reads = 0
        val output = object : android.view.TextureView(activity) {
            override fun isAvailable() = true
            override fun getBitmap(target: Bitmap): Bitmap {
                reads++
                return target
            }
        }
        stream.addView(output)
        output.layout(0, 0, frame.width, frame.height)
        frame.pixels()
        assertEquals(0, reads)
    }

    private fun fadedBadge(): CameraStreamBadge {
        val button = CameraStreamBadge(ctx()) { listOf(CameraStreamKind.WEB_RTC) }
        val root = android.widget.FrameLayout(activity)
        val owner = View(activity).apply { isFocusableInTouchMode = true }
        root.addView(owner)
        root.addView(button)
        activity.setContentView(root)
        showWindow(activity.window.decorView)
        owner.requestFocus()
        button.update(CameraStatus(CameraStreamKind.WEB_RTC, connecting = false))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
        assertTrue(button.isShown && button.isFocusable)
        assertEquals(0f, button.alpha, 0f)
        val down = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 1f, 1f, 0)
        try {
            assertFalse("a tap should reach the picture while the badge is transparent", button.dispatchTouchEvent(down))
        } finally {
            down.recycle()
        }
        return button
    }

    @Test fun fadedBadgeReappearsWhenAccessibilityStartsAndOpensDetails() {
        val button = fadedBadge()
        val manager = activity.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        settle()
        assertEquals(1f, button.alpha, 0f)
        // Frames as a panel's, not all of them at once.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        button.toggle()
        val seen = List(20) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); button.alpha }
        assertTrue("it fades: $seen", seen.count { it > 0f && it < 1f } > 5)
        org.robolectric.shadows.ShadowChoreographer.setPaused(false)
        settle()
        assertEquals(0f, button.alpha, 0f)
        button.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        settle()
        assertEquals(1f, button.alpha, 0f)
        assertTrue(button.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
        idle()
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        dialog.dismiss()
    }

    @Test fun fadedBadgeReappearsOnKeyboardFocus() {
        val button = fadedBadge()
        assertTrue(button.requestFocusFromTouch())
        settle()
        assertEquals(1f, button.alpha, 0f)
    }

    @Test fun cloudTagRequiresAnActiveSubscriptionAndEnabledIceServers() {
        for ((subscribed, enabled) in listOf(false to true, true to false)) {
            val context = ctx(cloud = true) { _, done ->
                done(true, JSONObject().put("logged_in", true).put("active_subscription", subscribed)
                    .put("prefs", JSONObject().put("cloud_ice_servers_enabled", enabled)), null)
            }
            val button = CameraStreamBadge(context) { listOf(CameraStreamKind.WEB_RTC) }
            activity.setContentView(button)
            button.performClick()
            idle()
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            val views = ArrayList<View>()
            dialog.window!!.decorView.findViewsWithText(views, "Enhanced by Home Assistant Link", View.FIND_VIEWS_WITH_TEXT)
            assertFalse(views.any { it.isShown })
            dialog.dismiss()
        }
    }

    @Test fun connectingPulsesUnlessMotionIsReducedAndStopsAtTheFirstFrame() {
        val original = AnimatorScale.reader
        // Robolectric caps an infinite animator at two iterations. Seek to the low point before idling.
        fun pulse(button: View) = org.robolectric.util.ReflectionHelpers.getField<android.animation.ObjectAnimator?>(button, "pulse")
        try {
            for (scale in listOf(0f, 1f)) {
                AnimatorScale.reader = { scale }
                val button = CameraStreamBadge(ctx()) { null }
                activity.setContentView(button)
                showWindow(activity.window.decorView)
                val dot = button.getChildAt(0)
                if (scale == 0f) {
                    assertNull(pulse(button))
                    assertEquals(1f, dot.alpha, 0f)
                } else {
                    requireNotNull(pulse(button)).currentPlayTime = 600L
                    assertEquals(.3f, dot.alpha, .01f)
                }
                button.update(CameraStatus(CameraStreamKind.HLS, connecting = false))
                assertNull(pulse(button))
                assertEquals(1f, dot.alpha, 0f)
            }
        } finally {
            AnimatorScale.reader = original
        }
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun streamDetailsSheetWrapsItsContentAndGrowsWhenExpanded() {
        val button = CameraStreamBadge(ctx()) { listOf(CameraStreamKind.WEB_RTC) }
        activity.setContentView(button)
        button.performClick()
        idle()
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        val root = dialog.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup
        fun sheetHeight(): Int {
            root.measure(MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1280, MeasureSpec.EXACTLY))
            root.layout(0, 0, 720, 1280)
            val sheet = root.getChildAt(0)
            assertEquals("bottom sheet", 1280, sheet.bottom)
            return sheet.height
        }
        val collapsed = sheetHeight()
        val rows = ArrayList<View>()
        root.findViewsWithText(rows, "Not supported by this camera", View.FIND_VIEWS_WITH_TEXT)
        (rows.single().parent as View).performClick()
        assertTrue("the sheet must grow with HLS details, collapsed height was $collapsed", sheetHeight() > collapsed)
        dialog.dismiss()
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun cloudTagSharesTheHeadlineUntilTheRowNeedsToWrap() {
        val context = ctx(cloud = true) { _, done ->
            done(true, JSONObject().put("logged_in", true).put("active_subscription", true)
                .put("prefs", JSONObject().put("cloud_ice_servers_enabled", true)), null)
        }
        val button = CameraStreamBadge(context) { listOf(CameraStreamKind.WEB_RTC) }
        activity.setContentView(button)
        button.update(CameraStatus(CameraStreamKind.WEB_RTC, false))
        button.performClick()
        idle()
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        val root = dialog.window!!.decorView
        fun locate(label: String): View {
            val found = ArrayList<View>()
            root.findViewsWithText(found, label, View.FIND_VIEWS_WITH_TEXT)
            return found.filterIsInstance<android.widget.TextView>().single { it.text.toString() == label }
        }
        val title = locate("WebRTC")
        val cloud = locate("Enhanced by Home Assistant Link")
        val row = locate("In use").parent as android.view.ViewGroup
        fun layout(width: Int) {
            row.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            row.layout(0, 0, width, row.measuredHeight)
        }
        layout(912)
        assertEquals(title.right + 8, cloud.left)
        assertEquals(title.top + title.height / 2, cloud.top + cloud.height / 2)
        // Robolectric's default font has different advances. Leave one pixel less than the two runs and their gap.
        val other = row.width - (title.parent as View).width
        val fits = other + title.width + 8 + cloud.width
        layout(fits)
        assertEquals(title.right + 8, cloud.left)
        layout(fits - 1)
        assertEquals(title.bottom + 8, cloud.top)
        dialog.dismiss()
    }

    @Test fun expandingOtherConnectionsKeepsTheSheetMountedAndDismissClosesTheDetails() {
        val requests = mutableListOf<String>()
        store.putLocal(camera())
        answer(capabilities(true))
        val context = ctx(cloud = true) { msg, done ->
            requests += msg.getString("type")
            done(true, JSONObject().put("logged_in", true).put("active_subscription", true)
                .put("prefs", JSONObject().put("cloud_ice_servers_enabled", true)), null)
        }
        val sheet = MoreInfoSheet(context) {}
        activity.setContentView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(id)
        idle()
        requireNotNull(badge(sheet, "Connecting")).performClick()
        idle()
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        fun visible(label: String): View? {
            val views = ArrayList<View>()
            dialog.window!!.decorView.findViewsWithText(views, label, View.FIND_VIEWS_WITH_TEXT)
            return views.firstOrNull { it.isShown }
        }
        assertEquals(1, requests.count { it == "cloud/status" })
        assertTrue(visible("Enhanced by Home Assistant Link") != null)
        assertNull(visible("HLS"))
        (requireNotNull(visible("Not supported by this camera (1)")).parent as View).performClick()
        idle()
        assertTrue(visible("HLS") != null)
        assertFalse(sheet.isDismissed)
        sheet.dismiss()
        assertFalse(dialog.isShowing)
    }

    /**
     * #2267: at 1.5x, GeckoView draws the pill 80 px of borders, paddings, icon and gap (each 1 px border snapped to a
     * device pixel) plus its label's exact advance, the sum rounded, and ends it 16 CSS px from the row's end. HA's
     * pills on the same emulator, narrow (320 CSS px) and regular (560) dialog rows: Stop connecting at 276, Stop on at
     * 264, Start at 261 in the narrow row. Vitro rounded the label up on its own and drew Stop a pixel wider.
     */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w320dp-h640dp-hdpi")
    fun theTalkPillsStartWhereHasDoAtOneAndAHalf() {
        val want = mapOf(CameraMicrophone.State.CONNECTING to 276, CameraMicrophone.State.ON to 264, CameraMicrophone.State.OFF to 261)
        for (dark in listOf(false, true)) for (rowCss in listOf(320, 560)) for ((state, narrowLeft) in want) {
            val row = CameraTalkRow(ctx(dark = dark)) {}
            row.update(state, .5f, true, false)
            val width = (rowCss * 1.5f).toInt()
            row.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            row.layout(0, 0, width, row.measuredHeight)
            val b = row.button
            val label = (0 until b.childCount).map { b.getChildAt(it) }.filterIsInstance<android.widget.TextView>().single()
            val case = "$state dark=$dark row=$rowCss label='${label.text}' ${label.width} px in a ${b.width} px pill"
            assertEquals(case, narrowLeft + (rowCss - 320) * 3 / 2, b.left)
            assertEquals("$case: 16 CSS px from the end", 24, width - b.right)
            // The label keeps its whole advance: it can run into the end padding by the fraction, never be cut.
            assertEquals(case, b.contentDescription, label.text.toString())
            assertTrue("$case: label fits inside the pill", label.right <= b.width)
            assertEquals("$case: not cut", label.text.toString(), (label.layout?.text ?: label.text).toString())
        }
    }

    /** #2267, right to left: the pill still ends 16 CSS px from the row's end, now its left, as HA's does. */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w320dp-h640dp-hdpi")
    fun theTalkPillKeepsItsEndInsetRightToLeft() {
        // Right to left only in an app that says it supports it (the test app doesn't by itself; BarCardLayoutTest).
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            for (state in listOf(CameraMicrophone.State.ON, CameraMicrophone.State.OFF)) {
                val row = CameraTalkRow(ctx()) {}
                row.layoutDirection = View.LAYOUT_DIRECTION_RTL
                row.update(state, .5f, true, false)
                row.measure(MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                row.layout(0, 0, 480, row.measuredHeight)
                assertEquals("$state", 24, row.button.left)
                assertEquals("$state: as wide as left to right", if (state == CameraMicrophone.State.ON) 192 else 195, row.button.width)
            }
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    @Test @Config(qualifiers = "mdpi")
    fun microphoneRowMatchesThePinnedPlayerEventsInBothThemes() {
        val cases = JSONArray(java.io.File("src/test/resources/dev/glassworks/engine/vitro/camera-talk.json").readText())
        assertEquals(48, cases.length())
        for (i in 0 until cases.length()) {
            val spec = cases.getJSONObject(i)
            val mode = spec.getString("state")
            val state = if (mode in listOf("unavailable", "hls")) CameraMicrophone.State.OFF
                else CameraMicrophone.State.valueOf(mode.uppercase())
            val row = CameraTalkRow(ctx(dark = spec.getBoolean("dark"))) {}
            row.update(state, .5f, mode != "hls", mode == "unavailable")
            val width = minOf(560, spec.getInt("width"))
            row.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            row.layout(0, 0, width, row.measuredHeight)
            val b = row.button
            assertEquals(mode, spec.getString("label"), b.contentDescription)
            assertEquals(mode, spec.getBoolean("disabled"), !b.isEnabled)
            assertEquals(mode, spec.getBoolean("waves"), row.waves.visibility == View.VISIBLE)
            assertEquals(mode, spec.getInt("row"), row.height)
            assertEquals(mode, spec.getInt("h"), b.height)
            assertEquals(mode, spec.getInt("end"), width - b.right)
            assertEquals(mode, spec.getInt("top"), b.top)
            val icon = (0 until b.childCount).map { b.getChildAt(it) }.single {
                it.visibility == View.VISIBLE && (it is HaSpinner || it is MdiIconView)
            }
            assertEquals(mode, spec.getInt("icon"), icon.width)
            assertEquals(mode, spec.getBoolean("spinner"), icon is HaSpinner)
            if (icon is HaSpinner) assertEquals(mode, spec.getInt("stroke"), icon.strokeDp.toInt())
        }
    }

    /** #3967: the device run waits for a dialog's spinners to go, and this one is what connecting looks like. */
    @Test fun theConnectingButtonsSpinnerIsNotADialogStillLoading() {
        val row = CameraTalkRow(ctx()) {}
        row.update(CameraMicrophone.State.CONNECTING, 0f, webRtc = true, unavailable = false)
        val spinner = (0 until row.button.childCount).map { row.button.getChildAt(it) }.filterIsInstance<HaSpinner>().single { it.visibility == View.VISIBLE }
        assertFalse(DialogPending.loading(spinner))
        // Any other spinner is, in a button or beside the row.
        val sheet = android.widget.FrameLayout(ctx().context).apply { addView(row) }
        assertTrue(DialogPending.loading(HaSpinner(ctx(), 48f).also(sheet::addView)))
        val other = HaButton(ctx(), accent = true).apply { setStartSpinner() }.also(sheet::addView)
        assertTrue(DialogPending.loading((0 until other.childCount).map { other.getChildAt(it) }.filterIsInstance<HaSpinner>().single { it.visibility == View.VISIBLE }))
    }

    @Test fun stopStaysAvailableIfTheCameraBecomesUnavailableDuringATalk() {
        var clicks = 0
        val row = CameraTalkRow(ctx()) { clicks++ }
        for (state in listOf(CameraMicrophone.State.CONNECTING, CameraMicrophone.State.ON)) {
            row.update(state, 0f, webRtc = false, unavailable = true)
            assertTrue(row.button.isEnabled)
            assertEquals("Stop talking", row.button.contentDescription)
            row.button.performClick()
        }
        assertEquals(2, clicks)
    }

    @Test fun aTalkPlayerThatCannotOpenLeavesTheDialogToHa() {
        store.putLocal(camera())
        answer(capabilities(true))
        val factory = object : CameraStreamFactory {
            override val supportsTalk = true
            override fun createForTalk(entityId: String): CameraStream? = null
            override fun create(entityId: String, kind: CameraStreamKind): CameraStream? = null
        }
        val context = ctx(CameraPlayers(mapOf(CameraStreamKind.WEB_RTC to factory)))
        context.session.cameraTalk = CameraTalkPage(RecordingHost())
        val reasons = mutableListOf<String>()
        val sheet = MoreInfoSheet(context) {}.apply { inFrontend = { _, _, reason -> reasons += reason } }
        activity.setContentView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(id)
        idle()
        assertEquals(listOf("More Info: camera's two-way audio"), reasons)
        sheet.dismiss()
    }

    @Test fun anAudioCapableSheetUsesTheDialogPlayerAndStopsBeforeReturningVoice() {
        checkTalk(reconnect = false)
    }

    @Test fun failedRefreshKeepsTheTalkingPeerUntilTheRetryConfirmsOneWay() {
        checkTalk(reconnect = true)
    }

    @Test fun discardedOneWayReplyCannotEndTalkWhenTheNextRefreshFails() {
        checkTalk(reconnect = true, discardOneWay = true)
    }

    private class WaitingCamera(
        val sheet: MoreInfoSheet,
        val frame: View,
        val surface: View,
        val stream: LiveCameraFeedTest.FakeStream,
        val layout: () -> Unit,
    )

    private fun waitingCamera(version: String? = null): WaitingCamera {
        store.putLocal(camera())
        answer(capabilities(true))
        val stream = LiveCameraFeedTest.FakeStream(CameraStreamKind.WEB_RTC, activity)
        val factory = object : CameraStreamFactory {
            override val supportsTalk = true
            override fun createForTalk(entityId: String) = stream
            override fun create(entityId: String, kind: CameraStreamKind) = error("expected the Talk player")
        }
        val context = ctx(CameraPlayers(mapOf(CameraStreamKind.WEB_RTC to factory)), pageStorage = {
            JSONObject().put("cameraAspectRatios", JSONObject().put(id, 4).toString())
        }, version = version)
        context.session.cameraTalk = CameraTalkPage(RecordingHost())
        val sheet = MoreInfoSheet(context) {}
        (activity.window.decorView as android.view.ViewGroup).addView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(id)
        fun layout() {
            idle()
            sheet.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
            sheet.layout(0, 0, 960, 480)
        }
        layout()
        val surface = stream.view.parent.parent as View
        val frame = surface.parent as View
        return WaitingCamera(sheet, frame, surface, stream, ::layout)
    }

    /** The bottom sheet's player fills it from 2026.12 (HaChange.CAMERA_MORE_INFO_FILL); before, the stored 4:1 ratio sizes it. */
    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun theBottomSheetsPlayerFillsItFrom2026_12() {
        for ((version, height) in listOf("2026.11.3" to 240, "2026.12.2" to 292)) {
            val camera = waitingCamera(version)
            (camera.frame as CameraViewport).picture(1600, 900, video = false)
            camera.layout()
            assertEquals(version, height, camera.frame.height)
            camera.sheet.dismiss()
            (camera.sheet.parent as? android.view.ViewGroup)?.removeView(camera.sheet)
            idle()
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun storedRatioSizesThePlayerButZoomFollowsThePosterUntilVideoArrives() {
        val camera = waitingCamera()
        val sheet = camera.sheet
        val frame = camera.frame
        val surface = camera.surface
        val stream = camera.stream
        val layout = camera.layout
        val viewport = frame as CameraViewport
        viewport.picture(1600, 900, video = false)
        layout()
        // 20261125.5 (HA #56199): in this bottom sheet the player fills the sheet; the 4:1 ratio sizes only the dialog's.
        assertEquals("the bottom sheet's player fills it", 292, frame.height)
        requireNotNull(badge(sheet, "Full screen")).performClick()
        layout()
        assertEquals(480, frame.height)
        fun zoomLeft() {
            val now = android.os.SystemClock.uptimeMillis()
            for (t in listOf(now, now + 100)) {
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val e = MotionEvent.obtain(t, t + 20 * action, action, 50f, 150f, 0)
                    frame.dispatchTouchEvent(e)
                    e.recycle()
                }
            }
            settle()
            assertEquals(2f, surface.scaleX, 0.001f)
        }
        zoomLeft()
        // The 16:9 poster fits to 853.33 px. At 2x its left edge cannot pan past the screen edge.
        assertEquals(480f * 16 / 9 - 960, surface.translationX, 0.001f)
        requireNotNull(badge(sheet, "Reset zoom")).performClick()
        stream.frame(800, 600)
        layout()
        viewport.picture(1600, 900, video = false)
        zoomLeft()
        assertEquals("a late poster cannot displace live video", -320f, surface.translationX, 0.001f)
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            sheet.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ESCAPE))
        }
        layout()
        assertFalse(sheet.isDismissed)
        assertTrue(sheet.headerChromeView.isShown)
        assertEquals(292, frame.height) // 20261125.5: the bottom sheet's player fills it
        requireNotNull(badge(sheet, "Full screen")).performClick()
        layout()
        assertTrue(frame.keepScreenOn)
        sheet.dismiss()
        assertFalse(frame.keepScreenOn)
        assertTrue(stream.closed)
        assertFalse("no header flash during the exit animation", sheet.headerChromeView.isShown)
        assertFalse(sheet.exitCameraFullscreen())
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun aPinchStartingWithOneFingerSlidingDoesNotDragTheSheet() {
        val camera = waitingCamera()
        val sheet = camera.sheet
        val position = android.graphics.Rect()
        sheet.offsetDescendantRectToMyCoords(camera.frame, position)
        // Start inside the picture. The first finger moves down past touch slop before the second lands.
        pinchAndDrag(sheet, android.os.SystemClock.uptimeMillis(), position.top.toFloat(), firstUp = true)
        assertFalse(sheet.swipeDragging)
        assertFalse(sheet.isDismissed)
        assertEquals(0f, sheet.surface.translationY, 0f)
        assertEquals(2f, camera.surface.scaleX, 0.001f)
        assertEquals(-240f, camera.surface.translationX, 0.001f)
        assertEquals(-70f, camera.surface.translationY, 0.001f)
        sheet.dismiss()
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun cancellingBreaksTheTapPairAndDoubleTapResetKeepsTheControlsVisible() {
        val camera = waitingCamera()
        val full = requireNotNull(badge(camera.sheet, "Full screen"))
        val now = android.os.SystemClock.uptimeMillis()
        fun tap(ms: Long, up: Int = MotionEvent.ACTION_UP) {
            for (action in listOf(MotionEvent.ACTION_DOWN, up)) {
                val event = MotionEvent.obtain(now + ms, now + ms + 10, action, 180f, 120f, 0)
                camera.frame.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        tap(0)
        tap(50, MotionEvent.ACTION_CANCEL)
        tap(100)
        assertEquals(1f, camera.surface.scaleX, 0f)
        assertEquals(1f, full.alpha, 0f)
        tap(600)
        tap(700)
        assertTrue("it moves there", camera.surface.scaleX < 2f)
        settle()
        assertEquals(2f, camera.surface.scaleX, 0f)
        assertEquals(1f, full.alpha, 0f)
        tap(1200)
        tap(1300)
        settle()
        assertEquals(1f, camera.surface.scaleX, 0f)
        assertEquals(1f, full.alpha, 0f)
        camera.sheet.dismiss()
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun zoomAndFullscreenKeepTheExistingPlayerAndResetWithBack() {
        checkTalk(reconnect = false, zoom = true)
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun fullscreenKeepsAVisibleWorkingStopWhileConnectingAndTalking() {
        checkTalk(reconnect = false, fullscreen = true)
    }

    // Two fingers start 100 px apart. Spread to 200 px and move the midpoint from (300,100) to (320,110).
    private fun pinchAndDrag(frame: View, time: Long, top: Float = 0f, firstUp: Boolean = false) {
        var remaining = 0
        fun send(action: Int, vararg points: Pair<Float, Float>) {
            val ids = Array(points.size) { index -> MotionEvent.PointerProperties().apply { id = index + remaining } }
            val coords = Array(points.size) { i -> MotionEvent.PointerCoords().apply {
                x = points[i].first
                y = top + points[i].second
            } }
            val event = MotionEvent.obtain(time, time + 20, action, points.size, ids, coords, 0, 0,
                1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            frame.dispatchTouchEvent(event)
            event.recycle()
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        if (firstUp) {
            send(MotionEvent.ACTION_DOWN, 250f to 60f)
            send(MotionEvent.ACTION_MOVE, 250f to 100f)
        } else send(MotionEvent.ACTION_DOWN, 250f to 100f)
        send(MotionEvent.ACTION_POINTER_DOWN or second, 250f to 100f, 350f to 100f)
        send(MotionEvent.ACTION_MOVE, 220f to 110f, 420f to 110f)
        send(if (firstUp) MotionEvent.ACTION_POINTER_UP else MotionEvent.ACTION_POINTER_UP or second, 220f to 110f, 420f to 110f)
        if (firstUp) remaining = 1
        val x = if (firstUp) 460f else 260f
        send(MotionEvent.ACTION_MOVE, x to 130f)
        send(MotionEvent.ACTION_UP, x to 130f)
    }

    private fun checkTalk(reconnect: Boolean, discardOneWay: Boolean = false, fullscreen: Boolean = false, zoom: Boolean = false) {
        var report: ((CameraMicrophone.State) -> Unit)? = null
        store.putLocal(camera())
        val actions = mutableListOf<String>()
        val page = CameraTalkPage(object : dev.glassworks.engine.PageHost by RecordingHost() {
            override fun trusts(url: String) = true
            override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) {
                assertEquals(listOf(android.Manifest.permission.RECORD_AUDIO), permissions)
                answer(true)
            }
            override fun acquireCameraMicrophone(ready: (Boolean) -> Unit): () -> Unit {
                actions += "pause"
                ready(true)
                return { actions += "resume" }
            }
        })
        val stream = object : CameraStream {
            override val view = android.view.View(activity)
            override var listener: CameraStream.Listener? = null
            override fun start() { listener?.onFirstFrame(1) }
            override fun close() { actions += "close" }
            override fun setActive(active: Boolean) {}
            override val microphone = object : CameraMicrophone {
                override fun start(state: (CameraMicrophone.State) -> Unit, level: (Float) -> Unit) {
                    actions += "talk"
                    report = state
                    state(if (fullscreen) CameraMicrophone.State.CONNECTING else CameraMicrophone.State.ON)
                    level(0.5f)
                }
                override fun stop(stopped: () -> Unit) { actions += "stop"; stopped() }
            }
        }
        var created = 0
        val factory = object : CameraStreamFactory {
            override val supportsTalk = true
            override fun createForTalk(entityId: String) = stream.also { created++ }
            override fun create(entityId: String, kind: CameraStreamKind): CameraStream? = error("unexpected $kind")
        }
        var reply: ((Boolean, Any?, JSONObject?) -> Unit)? = null
        val context = ctx(CameraPlayers(mapOf(CameraStreamKind.WEB_RTC to factory))) { msg, done ->
            if (msg.optString("type") == "camera/capabilities") reply = done else done(false, null, null)
        }
        context.session.cameraTalk = page
        val sheet = MoreInfoSheet(context) {}.apply {
            inFrontend = { _, _, reason ->
                actions += reason
                dismiss()
            }
        }
        // Use the full decor like the immersive app. The test Activity's action bar otherwise clips 48 px.
        if (fullscreen || zoom) (activity.window.decorView as android.view.ViewGroup).addView(sheet)
        else activity.setContentView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(id)
        idle()
        assertEquals(0, created)
        assertTrue(actions.isEmpty())
        assertFalse(showsLive(sheet))
        requireNotNull(reply)(true, capabilities(true), null)
        idle()
        assertNull(MoreInfoRoute.handOff(id, camera(), store, cameraTalk = true))
        assertEquals(1, created)
        assertTrue(showsLive(sheet))
        fun button(): HaButton {
            fun find(v: android.view.View): HaButton? {
                if (v.visibility != View.VISIBLE) return null
                if (v is HaButton) return v
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
                return null
            }
            return requireNotNull(find(sheet))
        }
        assertEquals(emptyList<String>(), actions)
        fun layout(width: Int = 960, height: Int = 480) {
            idle()
            sheet.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            sheet.layout(0, 0, width, height)
        }
        val surface = stream.view.parent.parent as View
        val frame = surface.parent as View
        if (zoom) {
            layout()
            val full = requireNotNull(badge(sheet, "Full screen"))
            // `.control`'s border is around its 40 px.
            assertEquals(42, full.width)
            assertEquals(42, full.height)
            assertEquals(952, full.right)
            assertEquals(284, full.bottom) // 8 px over the filled player's bottom (20261125.5)
            assertEquals(1f, full.alpha, 0f)
            val t = android.os.SystemClock.uptimeMillis()
            fun tap(time: Long) {
                for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                    val e = android.view.MotionEvent.obtain(time, time + 20 * action, action, 150f, 90f, 0)
                    frame.dispatchTouchEvent(e)
                    e.recycle()
                }
            }
            tap(t)
            tap(t + 100)
            settle()
            layout()
            assertEquals(2f, surface.scaleX, 0.001f)
            assertEquals(-150f, surface.translationX, 0.001f)
            assertEquals(-90f, surface.translationY, 0.001f)
            requireNotNull(badge(sheet, "Reset zoom")).performClick()
            settle()
            assertEquals(1f, surface.scaleX, 0.001f)
            pinchAndDrag(frame, t + 500)
            assertEquals(2f, surface.scaleX, 0.001f)
            assertEquals(-240f, surface.translationX, 0.001f)
            assertEquals(-70f, surface.translationY, 0.001f)
            full.performClick()
            settle()
            assertEquals(1f, surface.scaleX, 0.001f)
            layout()
            assertEquals(480, frame.height)
            assertFalse(sheet.headerChromeView.isShown)
            assertNull(badge(sheet, "Start talking"))
            layout(1280, 800)
            assertEquals(1280, frame.width)
            assertEquals(800, frame.height)
            assertEquals(0, sheet.surface.top)
            assertFalse(sheet.surface.clipToOutline)
            layout(960, 480)
            assertEquals(480, frame.height)
            for (action in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) {
                sheet.dispatchKeyEvent(android.view.KeyEvent(action, android.view.KeyEvent.KEYCODE_BACK))
            }
            layout()
            assertFalse(sheet.isDismissed)
            assertEquals(292, frame.height)
            assertTrue(sheet.headerChromeView.isShown)
            assertTrue(button().isEnabled)
            assertEquals(1, created)
            assertTrue(actions.isEmpty())
            sheet.dismiss()
            return
        }
        assertTrue(button().isEnabled)
        button().performClick()
        assertEquals(listOf("pause", "talk"), actions)
        if (fullscreen) {
            layout()
            assertTrue("the open player keeps the screen awake", frame.keepScreenOn)
            requireNotNull(badge(sheet, "Full screen")).performClick()
            fun checkStop(w: Int = 960, h: Int = 480) {
                layout(w, h)
                assertEquals(w, frame.width)
                assertEquals(h - 72, frame.height)
                assertFalse(sheet.headerChromeView.isShown)
                val stop = button()
                assertTrue(stop.isShown && stop.isEnabled && stop.isClickable)
                val rect = android.graphics.Rect()
                stop.getDrawingRect(rect)
                sheet.offsetDescendantRectToMyCoords(stop, rect)
                assertTrue(android.graphics.Rect(0, 0, w, h).contains(rect))
                if (h == 480) {
                    assertTrue(stop.getGlobalVisibleRect(rect))
                    assertEquals(stop.height, rect.height())
                }
                assertTrue((stop.parent as CameraTalkRow).button === stop)
                assertTrue(stop.contentDescription.toString().contains("Stop talking"))
            }
            checkStop()
            requireNotNull(report)(CameraMicrophone.State.ON)
            checkStop(480, 960)
            checkStop()
            assertTrue((button().parent as CameraTalkRow).waves.isShown)
            button().performClick()
            layout()
            assertEquals(listOf("pause", "talk", "stop", "resume"), actions)
            assertEquals(480, frame.height)
            assertEquals(960, frame.width)
            assertEquals(1, created)
            requireNotNull(badge(sheet, "Exit full screen")).performClick()
            layout()
            assertTrue(sheet.headerChromeView.isShown)
            assertEquals(292, frame.height)
            assertEquals(1, created)
            sheet.dismiss()
            assertFalse(frame.keepScreenOn)
            return
        }
        if (!reconnect) {
            requireNotNull(badge(sheet, "Live")).performClick()
            idle()
            val details = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            assertTrue(details.isShowing)
            details.dismiss()
            idle()
            assertTrue(showsLive(sheet))
            assertEquals(1, created)
            assertEquals(listOf("pause", "talk"), actions)
        }
        if (reconnect) {
            store.putLocal(camera(features = CameraStreamChoice.FEATURE_STREAM or 1))
            idle()
            assertEquals("unrelated features keep Talk", listOf("pause", "talk"), actions)
            reply = null
            LiveCameraFeed.connectionRestored(store)
            if (discardOneWay) {
                requireNotNull(reply)(true, capabilities(false), null)
                reply = null
                // Reconnect between processing the one-way answer and acting on its posted route.
                context.main.post {
                    assertEquals(false, CameraKnowledge.of(store).twoWayAudio(id))
                    LiveCameraFeed.connectionRestored(store)
                }
                idle()
                assertNull(CameraKnowledge.of(store).twoWayAudio(id))
                assertEquals(listOf("pause", "talk"), actions)
            }
            requireNotNull(reply)(false, null, null)
            reply = null
            idle()
            assertEquals(listOf("pause", "talk"), actions)
            assertTrue(showsLive(sheet))
            assertFalse(sheet.isDismissed)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(LiveCameraFeed.CAPABILITIES_RETRY_MS))
            assertEquals(1, created)
            requireNotNull(reply)(true, capabilities(false), null)
            idle()
            assertEquals(listOf("pause", "talk", "stop", "resume", "More Info: $PLAYER", "close"), actions)
            assertTrue(sheet.isDismissed)
            return
        }
        page.setActive(false)
        assertEquals(listOf("pause", "talk", "stop", "resume"), actions)
        page.setActive(true)
        assertEquals(4, actions.size)
        button().performClick()
        page.setResumed(false)
        assertEquals(listOf("pause", "talk", "stop", "resume"), actions.takeLast(4))
        sheet.dismiss()
    }

    @Test
    fun twoWayAudioIsReadAsHaReadsIt() {
        assertTrue(CameraStreamChoice.twoWayAudio(capabilities(true)))
        assertFalse(CameraStreamChoice.twoWayAudio(capabilities(false)))
        assertFalse(CameraStreamChoice.twoWayAudio(capabilities(null)))
        assertFalse(CameraStreamChoice.twoWayAudio(capabilities(JSONObject.NULL)))
        assertFalse(CameraStreamChoice.twoWayAudio(null))
    }

    @Test
    fun theConnectionKeepsTwoWayAudioWithTheCapabilitiesAndForgetsIt() {
        val knowledge = CameraKnowledge.of(store)
        assertNull("not asked yet", knowledge.twoWayAudio(id))
        answer(capabilities(true), ok = false)
        assertNull("a failed answer teaches nothing", knowledge.twoWayAudio(id))
        val heard = ArrayList<Boolean?>()
        val stop = knowledge.whenAnswered(id) { heard += knowledge.twoWayAudio(id) }
        answer(capabilities(true))
        assertEquals(true, knowledge.twoWayAudio(id))
        assertEquals(listOf<Boolean?>(true), heard)
        // A listener added once it's known hears it at once.
        val late = ArrayList<Boolean?>()
        knowledge.whenAnswered(id) { late += knowledge.twoWayAudio(id) }
        assertEquals(listOf<Boolean?>(true), late)
        knowledge.forget()
        assertNull(knowledge.twoWayAudio(id))
        stop()
        answer(capabilities(false))
        assertEquals(false, knowledge.twoWayAudio(id))
        assertEquals("removed: it hears no more", listOf<Boolean?>(true), heard)
    }

    @Test
    fun aKnownTwoWayCameraOpensHasDialog() {
        assertNull("unknown: HA's dialog has no button yet", MoreInfoRoute.handOff(id, camera(), store))
        answer(capabilities(true))
        assertEquals(dev.glassworks.engine.vitro.cards.MoreInfoCameraPresenter.TWO_WAY, MoreInfoRoute.handOff(id, camera(), store))
        // A still must not inherit the old stream's Talk route.
        assertEquals(PLAYER, MoreInfoRoute.handOff(id, camera(features = 0), store, cameraTalk = true))
        // Nothing to ask without the connection's knowledge.
        assertNull(MoreInfoRoute.handOff(id, camera(), null))
        assertNull(MoreInfoRoute.handOff(id, camera()))
    }

    @Test
    fun oneWayStreamsAndStillsOpenThePlayerEvenOnATalkBuild() {
        for (twoWay in listOf(false, null)) {
            CameraKnowledge.of(store).forget()
            answer(capabilities(twoWay))
            for (talk in listOf(true, false)) {
                for (state in listOf("streaming", "idle", "unavailable")) {
                    assertEquals(PLAYER, MoreInfoRoute.handOff(id, camera().copy(state = state), store, talk))
                    assertEquals(PLAYER, MoreInfoRoute.handOff(id, camera(0).copy(state = state), store, talk))
                }
            }
        }
    }

    // ha-more-info-dialog.ts reserves 80px of margins, a 68px header and the 72px microphone row.
    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun theCompactPlayerLeavesTalkOnScreenBeforeAndAfterTheFirstFrame() {
        checkViewport(960, 480, 960 to 260, 960 to 260, 960 to 240)
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-port-mdpi")
    fun theNarrowPlayerUsesThePosterThenTheVisibleStreamSize() {
        checkViewport(720, 1280, 720 to 405, 720 to 540, 720 to 180)
    }

    /**
     * 580 px of video under the header and Talk: 1031.11 px wide at 16:9 and 773.33 at 4:3, centered in 1280. HA's
     * dialog spans 124.44..1155.56 and 253.33..1026.67, so 1032 and 774 pixels once Chrome snaps its edges (#2880).
     */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun theDialogGrowsWithTheActualCameraAspectRatio() {
        checkViewport(1280, 800, 1032 to 580, 774 to 580, 1216 to 304)
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-port-mdpi")
    fun theFirstNativeOpenRespectsTheRatioStoredByHomeAssistant() {
        checkViewport(720, 1280, 720 to 360, 720 to 540, 720 to 180, JSONObject().put(id, 2).toString())
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-port-mdpi")
    fun shrinkingTheWindowKeepsTalkVisibleBelowPortraitVideo() {
        checkViewport(720, 1280, 720 to 405, 720 to 540, 720 to 180, shrink = true)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun rotationRefitsTheSameCameraDialogWithoutReplacingThePeer() {
        checkViewport(1280, 800, 1032 to 580, 774 to 580, 1216 to 304, rotate = true)
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-port-mdpi")
    fun aFreshConnectionRemembersTheLastVideoOnlyForItsOwnOrigin() {
        checkViewport(720, 1280, 720 to 405, 720 to 540, 720 to 180, restart = true)
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-port-mdpi")
    fun anUnderscoreInTheConfiguredHostStillKeepsItsOwnCameraRatios() {
        checkViewport(720, 1280, 720 to 405, 720 to 540, 720 to 180, restart = true, base = "http://home_assistant:8123")
    }

    private fun checkViewport(
        width: Int, height: Int, start: Pair<Int, Int>, first: Pair<Int, Int>, next: Pair<Int, Int>,
        stored: String? = null, shrink: Boolean = false, rotate: Boolean = false, restart: Boolean = false,
        base: String = FakeHaServer.BASE,
    ) {
        store.putLocal(camera())
        answer(capabilities(true))
        var stream = LiveCameraFeedTest.FakeStream(CameraStreamKind.WEB_RTC, activity)
        val factory = object : CameraStreamFactory {
            override val supportsTalk = true
            override fun createForTalk(entityId: String) = stream
            override fun create(entityId: String, kind: CameraStreamKind) = error("expected the Talk player")
        }
        val context = ctx(CameraPlayers(mapOf(CameraStreamKind.WEB_RTC to factory)), base = base, pageStorage = {
            JSONObject().put("cameraAspectRatios", stored)
        })
        context.session.cameraTalk = CameraTalkPage(RecordingHost())
        var sheet = MoreInfoSheet(context) {}
        activity.setContentView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(id)
        fun checkFrame(size: Pair<Int, Int>, w: Int = width, h: Int = height) {
            idle()
            sheet.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            sheet.layout(0, 0, w, h)
            val panel = sheet.surface as android.view.ViewGroup
            val frame = stream.view.parent.parent.parent as View
            val body = frame.parent as android.view.ViewGroup
            val talk = body.getChildAt(body.indexOfChild(frame) + 1) as CameraTalkRow
            assertTrue(talk.isShown)
            assertEquals(size.first, panel.width)
            assertEquals(if (width > 870 && height > 500) 40 else 48, panel.top)
            assertEquals((w - panel.width) / 2, panel.left)
            assertEquals(size.first, frame.width)
            // The sheet keeps the mode it opened in (the window's first size), as panel.top above does.
            if (width <= 870 || height <= 500) {
                // 20261125.5 (HA #56199): the bottom sheet's player fills the sheet above Talk, the picture fitted inside.
                assertEquals(body.height - body.paddingTop - body.paddingBottom - talk.height, frame.height)
            } else {
                assertEquals(size.second, frame.height)
            }
            // The picture's own width rounds: 1031.11 and 773.33 leave the player's black in the frame's last column.
            assertEquals(mapOf(1032 to 1031, 774 to 773)[size.first] ?: size.first, (stream.view.parent.parent as View).width)
            assertEquals(0, frame.top)
            assertEquals(frame.bottom, talk.top)
            assertEquals(72, talk.height)
            assertTrue("Talk must fit without scrolling", talk.bottom <= panel.height - 68)
            assertEquals("no extra status row", 2, (0 until body.childCount).count { body.getChildAt(it).visibility == View.VISIBLE })
        }
        checkFrame(start)
        stream.frame(800, 600)
        checkFrame(first)
        if (shrink) {
            stream.resize(900, 1600)
            checkFrame(720 to 1060)
            checkFrame(720 to 680, 720, 900)
            val down = android.os.SystemClock.uptimeMillis()
            fun touch(action: Int, ms: Long, y: Float) {
                val event = android.view.MotionEvent.obtain(down, down + ms, action, 300f, y, 0)
                sheet.dispatchTouchEvent(event)
                event.recycle()
            }
            touch(android.view.MotionEvent.ACTION_DOWN, 0, 62f)
            touch(android.view.MotionEvent.ACTION_MOVE, 40, 212f)
            assertTrue(sheet.swipeDragging)
            assertTrue(sheet.surface.translationY > 0f)
            checkFrame(1280 to 580, 1280, 800)
            touch(android.view.MotionEvent.ACTION_UP, 60, 252f)
            assertFalse("rotation must cancel the old drag", sheet.isDismissed)
            assertFalse(sheet.swipeDragging)
            assertEquals(0f, sheet.surface.translationY, 0f)
        }
        if (rotate) {
            stream.resize(1600, 900)
            checkFrame(start)
            checkFrame(760 to 428, 800, 1280)
            checkFrame(start)
        }
        if (restart) {
            // Losing the surface can report 0 × 0. Only an actual picture should replace the stored ratio.
            stream.resize(0, 0)
            idle()
            sheet.dismiss()
            fun reopen(base: String, expected: Pair<Int, Int>) {
                val fresh = EntityStore().apply { putLocal(camera()) }
                CameraKnowledge.of(fresh).ask(id, { reply -> reply(true, capabilities(true)) }) { _, _ -> }
                stream = LiveCameraFeedTest.FakeStream(CameraStreamKind.WEB_RTC, activity)
                val newContext = ctx(CameraPlayers(mapOf(CameraStreamKind.WEB_RTC to factory)), entities = fresh, base = base)
                newContext.session.cameraTalk = CameraTalkPage(RecordingHost())
                sheet = MoreInfoSheet(newContext) {}
                activity.setContentView(sheet)
                showWindow(activity.window.decorView)
                sheet.show(id)
                checkFrame(expected)
                sheet.dismiss()
            }
            reopen("https://homeassistant.local:8124", start)
            reopen(base, first)
            return
        }
        stream.resize(1200, 300)
        checkFrame(next)
        assertFalse(stream.closed)
        sheet.dismiss()

        // Reopening starts at the last stream's ratio, even before a new peer has a picture.
        stream = LiveCameraFeedTest.FakeStream(CameraStreamKind.WEB_RTC, activity)
        sheet = MoreInfoSheet(context) {}
        activity.setContentView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(id)
        checkFrame(next)
        sheet.dismiss()
    }

    @Test fun aStillDoesNotWaitForCapabilities() {
        assertEquals(PLAYER, MoreInfoRoute.handOff(id, camera(0), store))
        assertNull(MoreInfoRoute.handOff(id, null, store, cameraTalk = true))
    }

    @Test fun firstStreamStateBetweenFeedStartAndRoutingAsksBeforeChoosingAPlayer() {
        for (kind in listOf("web_rtc", "hls", "mjpeg")) {
            CameraKnowledge.of(store).forget()
            val entity = "camera.$kind"
            val created = mutableListOf<CameraStreamKind>()
            val factory = object : CameraStreamFactory {
                override val supportsTalk = true
                override fun createForTalk(entityId: String) = create(entityId, CameraStreamKind.WEB_RTC)
                override fun create(entityId: String, kind: CameraStreamKind): CameraStream? {
                    created += kind
                    return null
                }
            }
            val replies = mutableListOf<(Boolean, Any?, JSONObject?) -> Unit>()
            val context = ctx(CameraPlayers(CameraStreamKind.entries.associateWith { factory })) { msg, done ->
                if (msg.optString("type") == "camera/capabilities") replies += done else done(false, null, null)
            }
            context.session.cameraTalk = CameraTalkPage(RecordingHost())
            val routes = mutableListOf<String>()
            val sheet = MoreInfoSheet(context) {}.apply { inFrontend = { _, _, reason -> routes += reason } }
            activity.setContentView(sheet)
            showWindow(activity.window.decorView)
            sheet.show(entity)
            // The store is current before the sheet gets its posted onState notification.
            context.main.post { store.putLocal(camera().copy(entityId = entity)) }
            idle()
            assertEquals(kind, emptyList<String>(), routes)
            val types = JSONArray().apply { if (kind != "mjpeg") put(kind) }
            replies.single()(true, capabilities(false).put("frontend_stream_types", types), null)
            idle()
            assertEquals(kind, listOf("More Info: $PLAYER"), routes)
            assertTrue("one-way $kind opened $created behind HA", created.isEmpty())
            sheet.dismiss()
        }
    }

    @Test fun losingStreamWhileWaitingForCapabilitiesOpensTheStillPlayer() {
        store.putLocal(camera())
        val context = ctx { _, _ -> }
        val routes = mutableListOf<String>()
        val sheet = MoreInfoSheet(context) {}.apply { inFrontend = { _, _, reason -> routes += reason } }
        activity.setContentView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(id)
        idle()
        assertTrue(routes.isEmpty())
        store.putLocal(camera(features = 0))
        idle()
        assertEquals(listOf("More Info: $PLAYER"), routes)
        sheet.dismiss()
    }

    @Test fun aOneWayOrFailedReplyNeverStartsAPlayerBehindHa() {
        checkPlayerHandoff(reconnect = false)
    }

    @Test fun reconnectBeforeTheQueuedHandoffWaitsForTheNewConnection() {
        checkPlayerHandoff(reconnect = true)
    }

    private fun checkPlayerHandoff(reconnect: Boolean) {
        for (ok in listOf(true, false)) {
            CameraKnowledge.of(store).forget()
            val created = mutableListOf<CameraStreamKind>()
            val factory = object : CameraStreamFactory {
                override val supportsTalk = true
                override fun createForTalk(entityId: String) = create(entityId, CameraStreamKind.WEB_RTC)
                override fun create(entityId: String, kind: CameraStreamKind): CameraStream? {
                    created += kind
                    return null
                }
            }
            val players = CameraPlayers(CameraStreamKind.entries.associateWith { factory })
            var reply: ((Boolean, Any?, JSONObject?) -> Unit)? = null
            val context = ctx(players) { msg, done ->
                if (msg.optString("type") == "camera/capabilities") reply = done else done(false, null, null)
            }
            context.session.cameraTalk = CameraTalkPage(RecordingHost())
            store.putLocal(camera())
            val routes = mutableListOf<String>()
            val sheet = MoreInfoSheet(context) {}.apply { inFrontend = { entity, view, reason -> routes += "$entity $view $reason" } }
            activity.setContentView(sheet)
            showWindow(activity.window.decorView)
            sheet.show(id)
            idle()
            if (reconnect) {
                requireNotNull(reply)(ok, if (ok) capabilities(false) else null, null)
                reply = null
                // The feed posts the WS answer. Reconnect after that answer but before its posted route.
                context.main.post { LiveCameraFeed.connectionRestored(store) }
            }
            // No reply leaves the still in place, even beyond the feed's retry interval.
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(2))
            assertFalse(sheet.isDismissed)
            assertTrue(routes.isEmpty())
            assertTrue(created.isEmpty())
            assertFalse(showsLive(sheet))
            requireNotNull(reply)(ok, if (ok) capabilities(false) else null, null)
            idle()
            assertEquals(listOf("$id info More Info: $PLAYER"), routes)
            assertTrue("unneeded decoder: $created", created.isEmpty())
            sheet.dismiss()
        }
    }

    @Test fun aReconnectCanReplaceTheTalkCameraWithAOneWayStream() {
        store.putLocal(camera())
        answer(capabilities(true))
        val factory = object : CameraStreamFactory {
            override val supportsTalk = true
            override fun create(entityId: String, kind: CameraStreamKind): CameraStream? = null
        }
        val context = ctx(CameraPlayers(mapOf(CameraStreamKind.WEB_RTC to factory)))
        context.session.cameraTalk = CameraTalkPage(RecordingHost())
        val routes = mutableListOf<String>()
        val sheet = MoreInfoSheet(context) {}.apply { inFrontend = { _, _, reason -> routes += reason } }
        sheet.show(id)
        idle()
        assertTrue(routes.isEmpty())
        CameraKnowledge.of(store).forget()
        answer(capabilities(false))
        idle()
        assertEquals(listOf("More Info: $PLAYER"), routes)
        sheet.dismiss()
    }

    @Test
    fun theSheetGoesToHasDialogWhenTheAnswerSaysTwoWay() {
        store.putLocal(camera())
        val handedOff = ArrayList<String>()
        val sheet = MoreInfoSheet(ctx()) {}.apply { inFrontend = { _, view, reason -> handedOff += "$view: $reason" } }
        sheet.show(id)
        idle()
        assertEquals("no answer yet: the sheet, as HA's dialog shows no button", emptyList<String>(), handedOff)
        answer(capabilities(true))
        idle()
        assertEquals(listOf("info: More Info: camera's two-way audio"), handedOff)
    }

    @Test
    fun theSheetHandsOffOnceOnALateOneWayAnswerAndStopsListeningOnDismiss() {
        store.putLocal(camera())
        val handedOff = ArrayList<String>()
        val sheet = MoreInfoSheet(ctx()) {}.apply { inFrontend = { _, _, reason -> handedOff += reason } }
        sheet.show(id)
        idle()
        answer(capabilities(false))
        idle()
        assertEquals(listOf("More Info: $PLAYER"), handedOff)
        assertEquals("the open sheet listens", 1, CameraKnowledge.of(store).listeners(id))
        // Closed, the sheet hears no later answer (a reconnect's), and the connection holds nothing of it.
        sheet.dismiss()
        idle()
        assertEquals(0, CameraKnowledge.of(store).listeners(id))
        CameraKnowledge.of(store).forget()
        answer(capabilities(true))
        idle()
        assertEquals(listOf("More Info: $PLAYER"), handedOff)
    }

    private companion object {
        const val PLAYER = "camera player controls"
    }

    @Test
    fun aSheetOpenedOnAKnownTwoWayCameraHandsOffAtOnce() {
        store.putLocal(camera())
        answer(capabilities(true))
        val handedOff = ArrayList<String>()
        val sheet = MoreInfoSheet(ctx()) {}.apply { inFrontend = { _, _, reason -> handedOff += reason } }
        sheet.show(id)
        idle()
        assertEquals(listOf("More Info: camera's two-way audio"), handedOff)
    }
}
