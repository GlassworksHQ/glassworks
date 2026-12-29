/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.os.Handler
import android.os.Looper
import dev.glassworks.engine.PagePort
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.time.Duration

/** Where Home Assistant's own More Info dialog leads on a panel (#4302): each case with its two events in either order. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DashboardHandBackTest {
    private val view = "https://homeassistant.local/wall/0"
    private val dialog = "$view?more-info-entity-id=light.desk&more-info-view=related"
    private val device = "/config/devices/device/0f1e2d"
    private var sidebar = false
    private val back = ArrayList<Pair<String, String?>>()
    private val handBack = DashboardHandBack(Handler(Looper.getMainLooper()), { sidebar }, { it == "/office-tools" }, { url, closed -> back += url to closed }) { true }

    private inner class Doc(override val url: String = dialog, override val topLevel: Boolean = true) : PagePort {
        val messages = ArrayList<JSONObject>()
        val visits = ArrayList<Int>()
        override fun post(message: JSONObject) {
            messages += message
            visits += message.getInt("visit")
        }
        fun says(to: String?, visit: Int = visits.last()) = handBack.closed(this, JSONObject().put("visit", visit).put("to", to ?: JSONObject.NULL))
    }

    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun scriptFieldsAreReadableOnlyDuringTheFirstMatchingPost() {
        val target = "$view?more-info-entity-id=script.ask"
        val fields = ScriptFields.capture("script.ask", JSONObject().put("message", "Welcome"))!!
        val request = MoreInfoTarget(null, fields = fields)
        handBack.openDialog(view, target, request, "owner")
        val page = object : PagePort {
            override val url = target
            override val topLevel = true
            var received = false
            var posted: JSONObject? = null
            override fun post(message: JSONObject) {
                if (message.optString("type") != "watchMoreInfo") return
                posted = message
                val payload = message.getJSONObject("continuation")
                received = JSONObject(payload.getString("scriptFields")).optString("message") == "Welcome"
                for (text in listOf(message.toString(), message.toString(2), payload.toString(), fields.toString(), request.toString())) {
                    assertFalse(text.contains("Welcome"))
                }
            }
        }
        handBack.connect(page, "owner")
        assertTrue(page.received && fields.take() == null)
        assertFalse(page.posted!!.getJSONObject("continuation").has("scriptFields"))
        val again = Doc(target)
        handBack.connect(again, "owner")
        assertFalse(again.messages.single().has("continuation"))
    }

    @Test fun leavingBeforeTheScriptPageConnectsDropsItsValues() {
        val target = "$view?more-info-entity-id=script.ask"
        for (leave in listOf({ handBack.clear() }, { handBack.userChanged(null) }, { handBack.openDialog(view, dialog) })) {
            val fields = ScriptFields.capture("script.ask", JSONObject().put("message", "Welcome"))!!
            handBack.openDialog(view, target, MoreInfoTarget(null, fields = fields), "owner")
            leave()
            assertTrue(fields.take() == null)
        }
    }

    @Test fun onlyTheFirstMatchingTopDocumentCanContinueTheSignedInUsersRequest() {
        val target = "$view?more-info-entity-id=media_player.den"
        val request = MoreInfoTarget("browse_media", listOf("scene.evening"))
        handBack.openDialog(view, target, request, "owner")
        for (wrong in listOf(Doc(target, false), Doc(target.replace("homeassistant", "other")), Doc(dialog))) {
            handBack.connect(wrong, "owner")
            assertTrue(wrong.messages.isEmpty())
        }
        val page = Doc(target)
        handBack.connect(page, "owner")
        val command = page.messages.single().getJSONObject("continuation")
        assertEquals("https://homeassistant.local", command.getString("origin"))
        assertEquals("owner", command.getString("userId"))
        assertEquals("media_player.den", command.getString("entityId"))
        assertEquals("browse_media", command.getString("kind"))
        assertEquals("scene.evening", command.getJSONArray("parents").getString(0))
        val reload = Doc(target)
        handBack.connect(reload, "owner")
        assertFalse(reload.messages.single().has("continuation"))
        assertEquals("cancelMoreInfo", page.messages.last().getString("type"))
        assertEquals(page.visits.first(), page.visits.last())
    }

    @Test fun backAndAUserChangeCancelEvenBeforeTheDialogIsReady() {
        val target = "$view?more-info-entity-id=siren.door"
        val request = MoreInfoTarget("siren_controls")
        handBack.openDialog(view, target, request, "owner")
        val other = Doc(target)
        handBack.connect(other, "member")
        assertFalse(other.messages.single().has("continuation"))
        for (cancel in listOf({ handBack.clear() }, { handBack.userChanged("member") }, { handBack.openDialog(view, dialog) })) {
            handBack.openDialog(view, target, request, "owner")
            val page = Doc(target)
            handBack.connect(page, "owner")
            cancel()
            assertEquals(listOf("watchMoreInfo", "cancelMoreInfo"), page.messages.map { it.getString("type") })
        }
    }

    /** The page reports an address as [VitroEngine] hands it on. True: it stays with Home Assistant's page. */
    private fun at(url: String): Boolean {
        if (handBack.turnsBack(url)) return false
        handBack.location(url)
        if (url == view) handBack.schedule(url)
        return url != view
    }

    /** The dialog is open and has shown. */
    private fun open(extension: Boolean = true): Doc = Doc().also {
        handBack.openDialog(view, dialog)
        assertTrue(at(dialog))
        if (extension) handBack.connect(it)
        // HA takes the query away as it opens, and puts it back (more-info-mixin.ts).
        at(view)
        assertTrue(at(dialog))
        after(100)
        assertEquals(emptyList<Any>(), back)
    }

    @Test fun aDialogThatOnlyClosesGivesTheDashboardBackAtOnce() {
        for (wordFirst in listOf(false, true)) {
            sidebar = true
            back.clear()
            val doc = open()
            if (wordFirst) { doc.says(null); at(view) } else { at(view); after(5); assertEquals("not before the page said so", 0, back.size); doc.says(null) }
            after(0)
            assertEquals("the word first: $wordFirst", listOf(view to view), back)
            assertFalse(handBack.active)
        }
        // Without the sidebar it leads back wherever it goes, so nobody waits for the word: with the extension or not.
        sidebar = false
        for (extension in listOf(true, false)) {
            back.clear()
            open(extension)
            at(view)
            after(0)
            assertEquals("extension $extension", listOf(view to view), back)
        }
    }

    @Test fun aLinkInItOpensItsPageWhereTheSidebarIs() {
        sidebar = true
        for (wordFirst in listOf(false, true)) {
            val doc = open()
            at(view)
            after(5)
            if (wordFirst) doc.says(device)
            after(5)
            assertTrue(at("https://homeassistant.local$device"))
            if (!wordFirst) doc.says(device)
            after(5_000)
            assertEquals("the word first: $wordFirst", emptyList<Any>(), back)
            assertFalse("the visit is over", handBack.active)
        }
    }

    @Test fun withoutASidebarItGivesTheDashboardBackWhateverComesFirst() {
        for (wordFirst in listOf(false, true)) for (stripped in listOf(false, true)) {
            back.clear()
            val doc = open()
            if (stripped) at(view)
            if (wordFirst) doc.says(device) else assertFalse(at("https://homeassistant.local$device"))
            // Gecko tells it again, and the other of the two comes as well.
            if (wordFirst) assertFalse(at("https://homeassistant.local$device")) else doc.says(device)
            assertFalse(at("https://homeassistant.local$device"))
            after(5_000)
            assertEquals("the word first: $wordFirst, the query gone before: $stripped", listOf(view to view), back)
        }
        val said = ShadowLog.getLogsForTag("VitroHandBack").map { it.msg }
        assertTrue(said.toString(), said.isNotEmpty() && said.all { "/config," in it && "0f1e2d" !in it && "devices" !in it })
    }

    /** A panel of the owner's own has a path like a dashboard's. */
    @Test fun aPanelThatLooksLikeADashboardIsAWayOutToo() {
        for (shown in listOf(false, true)) for (wordFirst in listOf(false, true)) {
            sidebar = shown
            back.clear()
            val doc = open()
            if (wordFirst) doc.says("/office-tools")
            assertEquals("sidebar $shown, the word first: $wordFirst", shown, at("https://homeassistant.local/office-tools"))
            if (!wordFirst) doc.says("/office-tools")
            after(5_000)
            assertEquals("sidebar $shown, the word first: $wordFirst", if (shown) emptyList() else listOf(view to view), back)
        }
        val said = ShadowLog.getLogsForTag("VitroHandBack").map { it.msg }
        assertTrue("$said", said.size == 2 && said.none { "office" in it })
    }

    /** Someone goes elsewhere before the queued return has run: the old dashboard doesn't take its place. */
    @Test fun aNavigationInBetweenEndsTheReturn() {
        for (wordFirst in listOf(false, true)) {
            val doc = open()
            if (wordFirst) doc.says(device) else assertFalse(at("https://homeassistant.local$device"))
            handBack.clear()
            after(5_000)
            assertEquals("the word first: $wordFirst", emptyList<Any>(), back)
            assertTrue("and nothing is kept back any more", at("https://homeassistant.local$device"))
        }
        // The page's own: its session has ended meanwhile.
        open().says(device)
        assertFalse("told again", at("https://homeassistant.local$device"))
        assertTrue(at("https://homeassistant.local/auth/authorize"))
        after(5_000)
        assertEquals(emptyList<Any>(), back)
        // The next dialog is as good as the first.
        open().says(device)
        after(0)
        assertEquals(listOf(view to view), back)
    }

    @Test fun anotherDashboardAndASignInAreNobodysWayOut() {
        sidebar = true
        val doc = open()
        at(view)
        doc.says("/other/1")
        handBack.location("https://homeassistant.local/other/1")
        after(5_000)
        assertEquals("its own address says what happens there", emptyList<Any>(), back)
        sidebar = false
        val again = open()
        assertTrue("Home Assistant's session has ended", at("https://homeassistant.local/auth/authorize"))
        again.says("/auth/authorize")
        after(5_000)
        assertEquals(emptyList<Any>(), back)
    }

    @Test fun aWordThatNeverComesHoldsTheDashboardForASecondAtMost() {
        sidebar = true
        open()
        at(view)
        after(900)
        assertEquals(0, back.size)
        after(100)
        assertEquals(listOf(view to view), back)
        // It said where it goes, and never got there.
        back.clear()
        val doc = open()
        at(view)
        doc.says(device)
        after(1_000)
        assertEquals(1, back.size)
    }

    @Test fun anEngineWithoutTheExtensionWaitsAShortWhile() {
        sidebar = true
        open(extension = false)
        at(view)
        after(140)
        assertEquals(0, back.size)
        after(10)
        assertEquals(1, back.size)
        back.clear()
        open(extension = false)
        at(view)
        after(20)
        assertTrue(at("https://homeassistant.local$device"))
        after(5_000)
        assertEquals("a page that comes in time stays", 0, back.size)
    }

    @Test fun anEarlierDialogsWordMovesNothing() {
        val first = open()
        handBack.clear()
        val second = open()
        assertTrue(second.visits.last() > first.visits.last())
        first.says(device)
        second.says(device, visit = first.visits.last())
        second.says(null, visit = first.visits.last())
        after(5_000)
        assertEquals(emptyList<Any>(), back)
        assertTrue("the open one is still there", handBack.active)
    }
}
