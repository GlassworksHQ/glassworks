/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStreamChoice
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraTalkPage
import dev.glassworks.engine.vitro.camera.CameraVideoBudget
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The sound of a two-way camera's More Info (#2347), as `ha-camera-player.ts` plays and mutes it (frontend 20261125.5). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class CameraSoundTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val id = "camera.front_door"
    private val streams = ArrayList<LiveCameraFeedTest.FakeStream>()
    private val page = CameraTalkPage(RecordingHost())

    @After fun close() {
        LiveCameraFeed.stopAllForTests()
        CameraVideoBudget.reset()
        CameraTalkPage.resetForTests()
    }

    private fun idle(ms: Long = 300) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun open(vararg kinds: String = arrayOf("web_rtc"), twoWay: Boolean = true): MoreInfoSheet {
        store.putLocal(EntityState(id, "streaming", mapOf("friendly_name" to "Front door", "supported_features" to CameraStreamChoice.FEATURE_STREAM)))
        CameraKnowledge.of(store).forget()
        CameraKnowledge.of(store).ask(id, { it(true, JSONObject().put("frontend_stream_types", JSONArray(kinds.toList())).put("two_way_audio", twoWay)) }) { _, _ -> }
        val factory = object : CameraStreamFactory {
            override val supportsTalk = true
            override fun createForTalk(entityId: String) = create(entityId, CameraStreamKind.WEB_RTC)
            override fun create(entityId: String, kind: CameraStreamKind) = LiveCameraFeedTest.FakeStream(kind, activity).also { streams += it }
        }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            cameraPlayers = CameraPlayers(CameraStreamKind.entries.associateWith { factory }), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        ctx.session.cameraTalk = page
        val sheet = MoreInfoSheet(ctx) {}
        (activity.window.decorView as ViewGroup).addView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(id)
        layout(sheet)
        return sheet
    }

    private fun layout(sheet: MoreInfoSheet) {
        idle()
        sheet.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 960, 480)
        idle()
    }

    private fun named(sheet: MoreInfoSheet, name: String): View? {
        val views = ArrayList<View>()
        sheet.findViewsWithText(views, name, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return views.singleOrNull { it.isShown && it.contentDescription == name }
    }

    private fun play(sheet: MoreInfoSheet, stream: LiveCameraFeedTest.FakeStream = streams.last(), sound: Boolean = true) {
        stream.sound.hasSound = sound
        stream.frame()
        layout(sheet)
    }

    private fun gone(sheet: MoreInfoSheet) {
        sheet.dismiss()
        idle(1_000)
        (sheet.parent as? ViewGroup)?.removeView(sheet)
    }

    @Test fun itStartsWithSoundAndTheButtonMutesItAndPlaysItAgain() {
        val sheet = open()
        assertNull("no button before there's sound", named(sheet, "Mute"))
        play(sheet)
        val sound = streams.single().sound
        assertFalse("heard as it opens", sound.muted)
        val button = requireNotNull(named(sheet, "Mute"))
        assertEquals("8 px in from the bottom start", listOf(8, 42, 42), listOf(button.left, button.width, button.height))
        button.performClick()
        assertTrue(sound.muted)
        requireNotNull(named(sheet, "Unmute")).performClick()
        assertFalse(sound.muted)
        gone(sheet)
        assertTrue(streams.single().closed)
    }

    @Test fun itsReadAndReachedNextToTheFullscreenButtonAndAfterTheBadge() {
        val sheet = open()
        play(sheet)
        val button = requireNotNull(named(sheet, "Mute"))
        val full = requireNotNull(named(sheet, "Full screen"))
        val views = ArrayList<View>()
        fun all(v: View) { views += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i)) }
        all(sheet)
        val badge = views.single { it is dev.glassworks.engine.vitro.cards.CameraStreamBadge }
        assertEquals("before the fullscreen button", full.id, button.accessibilityTraversalBefore)
        for (v in listOf(button, full)) assertEquals("after the badge", badge.id, v.accessibilityTraversalAfter)
        assertEquals("three views, three ids", 3, setOf(badge.id, button.id, full.id).minus(View.NO_ID).size)
        assertEquals("the d-pad goes from one to the other", full to button, button.focusSearch(View.FOCUS_RIGHT) to full.focusSearch(View.FOCUS_LEFT))
        gone(sheet)
    }

    @Test fun withoutSoundThereIsNoButton() {
        val sheet = open()
        play(sheet, sound = false)
        assertNull(named(sheet, "Mute"))
        streams.single().sound.hasSound = true
        assertNotNull("once some comes", named(sheet, "Mute"))
        gone(sheet)
    }

    @Test fun whileItsMutedTheButtonStaysAndTakesTaps() {
        val sheet = open()
        play(sheet)
        requireNotNull(named(sheet, "Mute")).performClick()
        idle(5_000)
        val full = requireNotNull(named(sheet, "Full screen"))
        val button = requireNotNull(named(sheet, "Unmute"))
        assertEquals("the controls have gone, but it hasn't", 0f to 1f, full.alpha to button.alpha)
        val overlay = button.parent as View
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(0, 10, action, button.left + 20f, button.top + 20f, 0).let { overlay.dispatchTouchEvent(it); it.recycle() }
        }
        idle()
        assertFalse(streams.single().sound.muted)
        idle(5_000)
        assertEquals("heard, it goes with them", 0f, button.alpha, 0f)
        gone(sheet)
    }

    @Test fun mutedStaysMutedThroughANewPlayerAndANewDialogStartsWithSound() {
        val sheet = open("web_rtc", "hls")
        play(sheet, streams.first { it.kind == CameraStreamKind.WEB_RTC })
        requireNotNull(named(sheet, "Mute")).performClick()
        // WebRTC gives up, and HLS takes its place.
        streams.first { it.kind == CameraStreamKind.WEB_RTC }.listener!!.onError("ice_failed")
        idle(LiveCameraFeed.EXTRA_DELAY_MS + 300)
        val hls = streams.last { it.kind == CameraStreamKind.HLS }
        play(sheet, hls)
        assertTrue("still muted", hls.sound.muted)
        requireNotNull(named(sheet, "Unmute")).performClick()
        assertFalse("and HLS is heard too", hls.sound.muted)
        requireNotNull(named(sheet, "Mute")).performClick()
        gone(sheet)
        val next = open()
        play(next)
        assertFalse("nothing was remembered", streams.last().sound.muted)
        gone(next)
    }

    @Test fun onlyThePlayerThatShowsIsHeard() {
        val sheet = open("web_rtc", "hls")
        idle(LiveCameraFeed.EXTRA_DELAY_MS + 300)
        val hls = streams.first { it.kind == CameraStreamKind.HLS }
        play(sheet, hls)
        assertFalse(hls.sound.muted)
        play(sheet, streams.first { it.kind == CameraStreamKind.WEB_RTC })
        assertFalse(streams.first { it.kind == CameraStreamKind.WEB_RTC }.sound.muted)
        assertTrue("the one it replaced is silent or gone", hls.closed || hls.sound.muted)
        gone(sheet)
    }

    @Test fun itsSilentWhileNobodySeesThePageAndThenAsItWas() {
        val sheet = open()
        play(sheet)
        val sound = streams.single().sound
        val ways = listOf<Pair<String, (Boolean) -> Unit>>(
            "the screen goes off" to { off -> page.setScreenOn(!off) }, "the screensaver comes" to page::setCovered, "another page shows" to { other -> page.setActive(!other) })
        for ((what, set) in ways) {
            set(true)
            assertTrue(what, sound.muted)
            set(false)
            assertFalse("$what, and it's over", sound.muted)
        }
        requireNotNull(named(sheet, "Mute")).performClick()
        page.setCovered(true)
        page.setCovered(false)
        assertTrue("muted stays muted", sound.muted)
        gone(sheet)
        page.setCovered(false)
        assertTrue("nothing listens any more", streams.single().closed && page.onQuiet == null)
    }

    @Test fun dismissingTheOldSheetLeavesTheNewOneFollowingTheCover() {
        val first = open()
        play(first)
        val second = open()
        gone(first)
        play(second)
        val sound = streams.last().sound
        assertFalse(sound.muted)
        page.setCovered(true)
        assertTrue(sound.muted)
        page.setCovered(false)
        assertFalse(sound.muted)
        gone(second)
        assertNull(page.onQuiet)
    }

    @Test fun startTalkingLeavesTheSoundAsItIs() {
        val sheet = open()
        play(sheet)
        requireNotNull(named(sheet, "Mute")).performClick()
        named(sheet, "Start talking")?.performClick()
        idle()
        assertTrue(streams.last().sound.muted)
        gone(sheet)
    }

    @Test fun aCardIsNeverHeard() {
        val stream = LiveCameraFeedTest.FakeStream(CameraStreamKind.WEB_RTC, activity)
        assertTrue("a stream nobody asks is silent", stream.sound.muted)
        val sheet = open(twoWay = false)
        for (s in streams) assertTrue("nor is a one-way camera, whose dialog is Home Assistant's", s.sound.muted)
        gone(sheet)
    }
}
