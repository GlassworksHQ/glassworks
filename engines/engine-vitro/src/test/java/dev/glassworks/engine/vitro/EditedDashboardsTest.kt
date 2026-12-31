/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An edit in HA's page (#3454) stays to be looked at until it was, whatever comes between ([EditedDashboards]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EditedDashboardsTest {
    private val base = "http://192.0.2.10:8123"
    private var at: String? = "$base/one/a"
    private var visiting = false
    private val config = LovelaceParser.parseDashboard(JSONObject("""{"views": []}"""))
    private var draws = true

    /** The reads on their way, answered by the test. */
    private val reads = ArrayList<Pair<String?, (DashboardConfig?, Boolean) -> Unit>>()
    private val log = ArrayList<String>()
    /** The failed dashboards the client was asked to read again. */
    private val loads = ArrayList<String?>()
    private val waits = ArrayList<Pair<Long, () -> Unit>>()
    private var panelListed = true
    private val edited = EditedDashboards(
        listed = { panelListed },
        at = { at }, mine = { !visiting && it.startsWith(base) }, fetch = { path, done -> reads += path to done }, draws = { _, _ -> draws },
        load = { loads += it }, release = { log += "released" },
        later = { ms, again -> waits += ms to again }, whenIdle = { log += "asked" }, again = { log += "again $it" }, takeBack = { log += "back $it" },
    )

    private fun answer(config: DashboardConfig?, none: Boolean = false) = reads.removeAt(0).second(config, none)

    @Test fun energyRetriesOnlyAFailedReadAfterTheEditorIsClosed() {
        at = "$base/energy/gas?historyBack=1&backPath=%2Fhome"
        edited.reconnected(failed = false)
        edited.updated("energy")
        assertTrue("no Lovelace config read for Energy", reads.isEmpty())
        edited.reconnected(failed = true)
        assertTrue("HA's page isn't asked before Energy is read", log.isEmpty())
        assertTrue(edited.reread("energy", config))
        visiting = true
        edited.idle()
        assertEquals(listOf("asked"), log)
        visiting = false
        edited.look()
        edited.idle()
        assertEquals("back $at", log.last())
    }

    @Test fun aPanelLosingItsConnectionWhileWaitingForIdleNeedsFreshConfirmation() {
        at = "$base/light"
        edited.reconnected(failed = true)
        edited.reread("light", config)
        panelListed = false
        edited.idle()
        edited.reconnected(failed = false)
        edited.updated("light")
        edited.idle()
        assertEquals(listOf("asked", "released"), log)
        assertTrue(reads.isEmpty())
        assertEquals(listOf("light"), loads)
        panelListed = true
        edited.look()
        assertEquals("read on the new connection", listOf("light", "light"), loads)
        edited.idle()
        assertEquals("not from the old connection's answer", listOf("asked", "released"), log)
        edited.reread("light", config)
        edited.idle()
        assertEquals(listOf("asked", "released", "asked", "back $at"), log)
    }

    @Test fun theConfigIsReadThenThePageIsAskedThenItGoesOnce() {
        edited.updated("one")
        assertEquals(listOf("one"), reads.map { it.first })
        edited.idle()
        answer(config)
        assertEquals("a word from before it was asked is no answer", listOf("asked"), log)
        edited.idle()
        edited.idle()
        edited.look()
        assertEquals(listOf("asked", "back $base/one/a"), log)
        assertTrue(reads.isEmpty())
    }

    @Test fun whatWasReadIsKeptForTheOtherPagesOfThatDashboard() {
        draws = false
        edited.updated("one")
        answer(config)
        assertTrue("page a is still Home Assistant's", log.isEmpty())
        draws = true
        at = "$base/one/b"
        edited.look()
        assertTrue("not read again", reads.isEmpty())
        assertEquals("page b is asked for, never just taken", listOf("asked"), log)
        assertEquals(config, edited.newer("$base/one/b"))
        assertEquals(null, edited.newer("$base/two/b"))
        edited.idle()
        assertEquals(listOf("asked", "back $base/one/b"), log)
        assertEquals("drawn from it", null, edited.newer("$base/one/b"))
        // Another edit with Vitro's view up, or a connection that was down: what was read is out of date.
        for (stale in listOf({ at = null; edited.updated("one") }, { edited.reconnected(failed = false) }, { edited.shown("one") })) {
            draws = false
            at = "$base/one/a"
            edited.updated("one")
            answer(config)
            stale()
            assertEquals(null, edited.newer("$base/one/b"))
            reads.clear()
        }
    }

    @Test fun aSecondEditPutsTheFirstOnesAnswerOutOfDate() {
        draws = false
        edited.updated("one")
        answer(config)
        edited.updated("one")
        assertEquals("while it's read again", null, edited.newer("$base/one/b"))
        answer(null)
        assertEquals("and while that waits for another try", null, edited.newer("$base/one/b"))
        val second = LovelaceParser.parseDashboard(JSONObject("""{"title": "Second", "views": []}"""))
        waits.removeAt(0).second()
        answer(second)
        assertTrue(edited.newer("$base/one/b") === second)
        // One of another dashboard leaves it alone.
        edited.updated("two")
        assertTrue(edited.newer("$base/one/b") === second)
    }

    @Test fun aReadThatFailedOrWasOvertakenIsMadeAgain() {
        edited.updated("one")
        answer(null)
        assertTrue(log.isEmpty())
        // Another dashboard's edit, read while the first one's is on its way.
        edited.look()
        at = "$base/two/a"
        edited.updated("two")
        answer(config)
        answer(config)
        assertEquals("only the page on screen", listOf("asked"), log)
        at = "$base/one/a"
        edited.look()
        assertEquals("the first one's is still to be looked at", listOf("one"), reads.map { it.first })
        edited.idle()
        assertEquals("an answer about the page before", listOf("asked"), log)
        answer(config)
        edited.idle()
        assertEquals(listOf("asked", "asked", "back $base/one/a"), log)
    }

    @Test fun aReadThatFailedIsTriedAgainByItselfAFewTimes() {
        edited.updated("one")
        val after = ArrayList<Long>()
        repeat(3) {
            answer(null)
            val (ms, again) = waits.removeAt(0)
            after += ms
            again()
        }
        assertEquals("further apart", after.sorted().distinct(), after)
        answer(null)
        assertTrue("then no more", waits.isEmpty() && reads.isEmpty())
        // Something new to look at starts over.
        edited.updated("one")
        answer(null)
        val stale = waits.removeAt(0).second
        edited.look()
        answer(config)
        stale()
        assertTrue("a retry whose turn has passed", reads.isEmpty())
        edited.idle()
        assertEquals(listOf("asked", "back $base/one/a"), log)
    }

    @Test fun thePageMovingOnAsItAnswersKeepsTheEdit() {
        edited.updated("one")
        answer(config)
        for (elsewhere in listOf("$base/one/a?edit=1", "$base/two/a", "https://example.com/one/a", null)) {
            at = elsewhere
            edited.idle()
        }
        at = "$base/one/a"; visiting = true
        edited.idle()
        assertEquals(listOf("asked"), log)
        visiting = false
        edited.look()
        answer(config)
        edited.idle()
        assertEquals(listOf("asked", "asked", "back $base/one/a"), log)
    }

    @Test fun oneThatIsStillHomeAssistantsIsNotReadAgainUntilTheNextEdit() {
        draws = false
        edited.updated("one")
        answer(config)
        edited.look()
        assertTrue(reads.isEmpty() && log.isEmpty())
        edited.updated("one")
        assertEquals(1, reads.size)
    }

    @Test fun theConnectionComingBackLooksAtTheDashboardOnScreen() {
        edited.reconnected(failed = false)
        assertEquals(listOf("one"), reads.map { it.first })
        reads.clear()
        // Its config failed to read on the last connection: Vitro's client tries that again itself, more than once.
        edited.reconnected(failed = true)
        assertTrue(reads.isEmpty())
        assertEquals(listOf("one"), loads)
        assertTrue(log.isEmpty())
        edited.reread("one", config)
        edited.idle()
        assertEquals(listOf("asked", "back $base/one/a"), log)
        edited.forget()
        for (elsewhere in listOf("$base/one/a?edit=1", "https://example.com/one/a", null)) {
            at = elsewhere
            edited.reconnected(failed = false)
            edited.reconnected(failed = true)
        }
        assertTrue(reads.isEmpty())
        assertEquals(2, log.size)
    }

    @Test fun oneThatFailedIsAskedForUntilVitroHasThePage() {
        // Not read: Home and HA's panels have no config HA would give ([HomeDashboardStrategy]).
        at = "$base/one/a?more-info-entity-id=light.a"
        edited.reconnected(failed = true)
        assertTrue("a dialog is open", log.isEmpty() && loads.isEmpty())
        at = "$base/one/b"
        edited.look()
        edited.look()
        assertEquals("one read at a time", listOf("one"), loads)
        edited.reread("one", config)
        edited.look()
        assertEquals("the page can have loaded again", listOf("asked", "asked"), log)
        log.clear()
        edited.reconnected(failed = false)
        assertEquals("again on the new connection", listOf("one", "one"), loads)
        edited.reread("one", config)
        assertTrue(reads.isEmpty())
        edited.idle()
        edited.look()
        assertEquals("once", listOf("released", "asked", "back $base/one/b"), log)
        log.clear()
        // The native view came back another way, or it's another Home Assistant: HA's next visit there is one of its own.
        for (gone in listOf(edited::nativeIsBack, edited::forget)) {
            edited.reconnected(failed = true)
            gone()
            log.clear()
            edited.look()
            edited.idle()
            assertTrue(log.isEmpty() && reads.isEmpty())
        }
        // An edit since: its config says who draws it now.
        edited.reconnected(failed = true)
        edited.updated("one")
        assertEquals(listOf("one"), reads.map { it.first })
        assertFalse("the edit's answer counts", edited.reread("one", config))
    }

    @Test fun oneThatFailsAgainOrIsStillHomeAssistantsKeepsItsPage() {
        edited.reconnected(failed = true)
        assertTrue(edited.failedAgain("one"))
        edited.look()
        edited.idle()
        assertEquals("not asked, and read no more", listOf("released"), log)
        assertEquals(listOf("one"), loads)
        assertFalse("the native view's own failure", edited.failedAgain("one"))
        // Read, and still nothing Vitro draws. A later change of it can be.
        draws = false
        edited.reconnected(failed = true)
        assertTrue(edited.reread("one", config))
        edited.idle()
        assertEquals(listOf("released"), log)
        draws = true
        edited.reread("one", config)
        edited.idle()
        assertEquals(listOf("released", "asked", "back $at"), log)
    }

    @Test fun anotherDashboardInHomeAssistantsPageEndsTheRead() {
        edited.reconnected(failed = true)
        at = "$base/two/a"
        edited.look()
        assertEquals(listOf("released"), log)
        assertFalse(edited.reread("one", config))
        // HA sends this one to its Home panel: only the native view follows that.
        edited.reconnected(failed = true)
        edited.unread("one")
        assertEquals(listOf("released"), log)
        edited.unread("two")
        edited.look()
        edited.idle()
        assertEquals(listOf("released", "asked", "asked", "back $at"), log)
    }

    @Test fun aDashboardHomeAssistantHasNoConfigForIsNotAskedAgain() {
        edited.updated("one")
        answer(null, none = true)
        edited.look()
        assertTrue(waits.isEmpty() && reads.isEmpty() && log.isEmpty())
    }

    @Test fun anEditBehindTheNativeViewOnlyMakesTheNextVisitAskVitro() {
        at = null
        edited.updated("one")
        assertEquals(listOf("again one"), log)
        at = "$base/one/a"
        edited.look()
        assertTrue(reads.isEmpty())
    }

    @Test fun reloadTriesTheListedPanelsOfThisHomeAssistantAgain() {
        val d = FrontendDashboards()
        val other = "https://other.example"
        val all = listOf(base to "energy", base to "light", base to "one", other to "energy")
        all.forEach { d.keep(it, VitroDrawing.NO_CONFIG) }
        d.reload(base) { it == "energy" }
        assertEquals("an unlisted panel, a dashboard and another server's stay", listOf(false, true, true, true), all.map { it in d })
    }

    @Test fun whatHomeAssistantsFrontendDrawsAndWhy() {
        val d = FrontendDashboards()
        val (one, two, admin) = listOf(base to "one", base to "two", base to "admin")
        d.keep(one, "a strategy")
        d.fail(two, "an error")
        d.keep(admin, VitroDrawing.ADMIN_ONLY)
        assertEquals(listOf("a strategy", "an error", VitroDrawing.ADMIN_ONLY, null), listOf(one, two, admin, base to null).map(d::why))
        assertEquals(listOf(false, true, false), listOf(one, two, admin).map(d::failed))
        d.retryFailed()
        assertEquals("the next connection tries only the one that failed", listOf(true, false, true), listOf(one, two, admin).map { it in d })
        d.edited(one); d.edited(admin)
        assertEquals("no edit opens an admin-only one", listOf(false, true), listOf(one, admin).map { it in d })
        // The latest word is the one that counts, whatever it was before.
        d.fail(admin, "an error")
        assertEquals("an error" to true, d.why(admin) to d.failed(admin))
        d.keep(admin, VitroDrawing.ADMIN_ONLY)
        assertEquals(VitroDrawing.ADMIN_ONLY to false, d.why(admin) to d.failed(admin))
        d.edited(admin)
        assertTrue("still not theirs to open", admin in d)
        d.clear()
        assertFalse(admin in d)
    }
}
