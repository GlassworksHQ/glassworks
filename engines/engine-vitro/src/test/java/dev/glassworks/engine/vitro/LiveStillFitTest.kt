/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraStreamVideoSize
import dev.glassworks.engine.vitro.camera.CameraVideoBudget
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs

/**
 * A live camera's still, in a card of three fixed rows that is taller than its 16:9 picture: where the player's picture
 * will be, so nothing moves as it starts. Chromium on frontend 20261125.7: a video's poster is letterboxed in the middle
 * without a `fit_mode`, and MJPEG keeps its own shape from the top. A `fit_mode` counts for both, which Home Assistant
 * forgets for MJPEG (docs/vitro-differences.md).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LiveStillFitTest {
    private class FakeStream(val kind: CameraStreamKind, context: android.content.Context) : CameraStream, CameraStreamVideoSize {
        override val view = View(context)
        override var listener: CameraStream.Listener? = null
        override var videoWidth = 0
        override var videoHeight = 0
        var closed = false
        override fun start() = Unit
        override fun setActive(active: Boolean) = Unit
        override fun close() { closed = true }
        fun frame(w: Int, h: Int) {
            videoWidth = w
            videoHeight = h
            listener?.onFirstFrame(42)
        }
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density
    private val made = ArrayList<FakeStream>()
    private val waiting = ArrayList<(Boolean, Any?, JSONObject?) -> Unit>()
    private var answers = true

    @Before
    fun setUp() = CameraVideoBudget.reset()

    @After
    fun tearDown() {
        LiveCameraFeed.stopAllForTests()
        CameraVideoBudget.reset()
    }

    private fun idle() = ShadowLooper.idleMainLooper()

    private val hls = JSONObject().put("frontend_stream_types", JSONArray().put("hls"))

    /** [extra]'s camera card, 210 by 184 CSS px as a section's three rows make it, with a [w] x [h] still. */
    private fun card(video: Boolean, extra: String = "", w: Int = 480, h: Int = 270, players: Boolean = true, type: String = "picture-entity",
        size: Pair<Int, Int> = px(210) to px(184)): PictureCardView {
        val store = EntityStore()
        store.putLocal(EntityState("camera.porch", "streaming", mapOf("supported_features" to if (video) 2 else 0)))
        val factory = object : CameraStreamFactory {
            override fun create(entityId: String, kind: CameraStreamKind): CameraStream = FakeStream(kind, activity).also { made += it }
        }
        val session = testSession(
            store = store, cameraPlayers = if (players) CameraPlayers(CameraStreamKind.entries.associateWith { factory }) else null,
            callWs = { msg, done ->
                if (msg.optString("type") != "camera/capabilities") done(false, null, null) else if (answers) done(true, hls, null) else waiting += done
            },
        )
        val ctx = testContext(activity, cardLayout = "grid", session = session)
        val camera = if (type == "picture-entity") """"entity": "camera.porch"""" else """"camera_image": "camera.porch", "entities": []"""
        val rows = if ("layout_options" in extra) "" else """, "grid_options": {"columns": 6, "rows": 3}"""
        val card = PictureCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "$type", $camera, "camera_view": "live"$rows$extra}""")))
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(size.first, size.second)) })
        showWindow(activity.window.decorView)
        idle()
        PictureCardView::class.java.getDeclaredMethod("showBitmap", Bitmap::class.java).apply { isAccessible = true }
            .invoke(card, Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        lay()
        return card
    }

    private fun px(css: Int) = Math.round(css * dp)

    private fun lay() {
        idle()
        val root = activity.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(px(800), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px(600), View.MeasureSpec.EXACTLY))
        root.layout(0, 0, px(800), px(600))
        idle()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** Where the still is drawn in the card's content box, past its edges where it's cropped. */
    private fun still(card: PictureCardView): RectF {
        val img = all(card).filterIsInstance<ImageView>().first()
        val at = RectF(img.drawable.bounds)
        if (img.scaleType != ImageView.ScaleType.FIT_XY) img.imageMatrix.mapRect(at)
        at.offset((img.left - card.paddingLeft).toFloat(), (img.top - card.paddingTop).toFloat())
        return at
    }

    private fun player(card: PictureCardView): RectF {
        val v = made.last { !it.closed }.view
        val at = Rect(0, 0, v.width, v.height)
        card.offsetDescendantRectToMyCoords(v, at)
        at.offset(-card.paddingLeft, -card.paddingTop)
        return RectF(at)
    }

    private fun assertRect(what: String, want: RectF, got: RectF) =
        assertTrue("$what: $got, not $want", listOf(want.left - got.left, want.top - got.top, want.right - got.right, want.bottom - got.bottom).all { abs(it) <= 2f })

    /** The place [fit] gives a picture [ratio] times as wide as high in the card's content box. */
    private fun placed(card: PictureCardView, fit: String, ratio: Float = 16f / 9): RectF {
        val w = (card.width - card.paddingLeft - card.paddingRight).toFloat()
        val h = (card.height - card.paddingTop - card.paddingBottom).toFloat()
        return when (fit) {
            "fill" -> RectF(0f, 0f, w, h)
            "top" -> RectF(0f, 0f, w, w / ratio)
            "contain" -> (w / ratio).let { RectF(0f, (h - it) / 2, w, (h + it) / 2) }
            else -> (h * ratio).let { RectF((w - it) / 2, 0f, (w + it) / 2, h) }
        }
    }

    private fun check() {
        for (type in listOf("picture-entity", "picture-glance")) for (mode in listOf(null, "cover", "contain", "fill")) for (video in listOf(true, false)) {
            val what = "$type, ${if (video) "video" else "MJPEG"}, fit_mode $mode"
            val card = card(video, mode?.let { """, "fit_mode": "$it"""" }.orEmpty(), type = type)
            assertEquals("$what: the card keeps its three rows", px(184), card.height)
            assertRect("$what: the still", placed(card, mode ?: if (video) "contain" else "top"), still(card))
            // MJPEG's player without a fit_mode has its own test (LiveCameraFeedTest).
            if (video || mode != null) {
                val before = still(card)
                made.last { !it.closed }.frame(1280, 720)
                lay()
                assertRect("$what: the player's picture, over the still's", before, player(card))
            }
        }
    }

    @Test @Config(qualifiers = "w860dp-h900dp-mdpi") fun theStillIsWhereThePlayersPictureWillBe() = check()

    @Test @Config(qualifiers = "w860dp-h900dp-213dpi") fun theStillIsWhereThePlayersPictureWillBeAt1_33() = check()

    @Test @Config(qualifiers = "w860dp-h900dp-hdpi") fun theStillIsWhereThePlayersPictureWillBeAt1_5() = check()

    @Test @Config(qualifiers = "w860dp-h900dp-xhdpi") fun theStillIsWhereThePlayersPictureWillBeAt2() = check()

    @Test @Config(qualifiers = "w860dp-h900dp-420dpi") fun theStillIsWhereThePlayersPictureWillBeAt2_625() = check()

    /** Home Assistant hasn't said yet which streams the camera has: one with the STREAM feature will play video. */
    @Test
    fun aStillBeforeTheCapabilitiesAnswerIsAVideosPoster() {
        answers = false
        val card = card(video = true)
        assertRect("not known yet", placed(card, "contain"), still(card))
        waiting.toList().forEach { it(true, JSONObject().put("frontend_stream_types", JSONArray()), null) }
        lay()
        assertRect("no streams: MJPEG", placed(card, "top"), still(card))
    }

    /** A video that failed gives way to MJPEG, whose still the card then shows, also once MJPEG failed too. */
    @Test
    fun theStillFollowsAFallbackToMjpeg() {
        val card = card(video = true)
        assertRect("HLS", placed(card, "contain"), still(card))
        for (kind in listOf(CameraStreamKind.HLS, CameraStreamKind.MJPEG)) {
            made.last { it.kind == kind }.listener!!.onError("test")
            lay()
            assertRect("$kind failed", placed(card, "top"), still(card))
        }
    }

    /** A 640 x 360 picture in a square: the same places as the MJPEG player's, and a `fit_mode` that isn't one counts as none. */
    @Test @Config(qualifiers = "w860dp-h900dp-mdpi")
    fun theMjpegStillsPlacesInASquare() {
        val none = RectF(0f, 0f, 400f, 225f)
        val places = mapOf(null to none, "covr" to none, "contain" to RectF(0f, 87.5f, 400f, 312.5f), "cover" to RectF(-155.5f, 0f, 555.5f, 400f), "fill" to RectF(0f, 0f, 400f, 400f))
        for ((mode, want) in places) {
            // The border is a px on each side.
            val card = card(video = false, mode?.let { """, "fit_mode": "$it"""" }.orEmpty(), w = 640, h = 360, size = 402 to 402)
            assertRect("fit_mode $mode", want, still(card))
        }
        val misspelled = card(video = true, """, "fit_mode": "covr"""", w = 640, h = 360, size = 402 to 402)
        assertRect("a video's", places.getValue("contain"), still(misspelled))
    }

    /** A camera taller than its card: letterboxed at the sides as a video, cut off at the bottom as MJPEG. */
    @Test
    fun aTallPicture() {
        val video = card(video = true, w = 270, h = 480)
        val h = (video.height - video.paddingTop - video.paddingBottom).toFloat()
        val w = (video.width - video.paddingLeft - video.paddingRight).toFloat()
        val side = h * 9 / 16
        assertRect("video", RectF((w - side) / 2, 0f, (w + side) / 2, h), still(video))
        val mjpeg = card(video = false, w = 270, h = 480)
        assertRect("MJPEG", RectF(0f, 0f, w, w * 16 / 9), still(mjpeg))
        assertEquals("the card is no taller for it", px(184), mjpeg.height)
    }

    /** `aspect_ratio` with the old `grid_rows`: the ratio's box from the top, a video letterboxed in it and MJPEG stretched to it. */
    @Test
    fun anAspectRatiosBoxHoldsTheStillAsItsPlayerIs() {
        val extra = """, "aspect_ratio": "1:1", "layout_options": {"grid_columns": 2, "grid_rows": 3}"""
        for (video in listOf(true, false)) {
            val card = card(video, extra)
            val w = (card.width - card.paddingLeft - card.paddingRight).toFloat()
            assertRect("video $video", if (video) RectF(0f, (w - w * 9 / 16) / 2, w, (w + w * 9 / 16) / 2) else RectF(0f, 0f, w, w), still(card))
        }
    }

    /** Where no player can run at all, the still is what the camera would play. */
    @Test
    fun withNoPlayersTheStillIsThePosterOfWhatTheCameraOffers() {
        val card = card(video = true, players = false)
        assertRect("HLS offered", placed(card, "contain"), still(card))
    }
}
