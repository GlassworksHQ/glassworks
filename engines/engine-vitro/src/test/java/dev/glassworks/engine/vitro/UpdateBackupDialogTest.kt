/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.UpdateBackupDialog
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** "Create backup?" (`dialog-update-backup`), which an update's tile asks with `backup: ask` (#4088): only No and Create install. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class UpdateBackupDialogTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity: Activity = controller.get()
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val session = testSession(store = store, haConfig = { JSONObject().put("version", "2026.12.0") }, callService = { d, s, data, _ -> calls += "$d.$s $data" })

    @After fun close() = ShadowDialog.getShownDialogs().forEach { runCatching { it.dismiss() } }

    private fun idle(ms: Long = 600) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun update(state: String = "on", features: Int = 1 or 8, vararg more: Pair<String, Any?>) {
        store.putLocal(EntityState("update.router", state, mapOf<String, Any?>("supported_features" to features, "latest_version" to "2", "installed_version" to "1") + more))
        idle()
    }

    private fun install(backup: String = "ask"): View {
        val tile = TileCardView(testContext(activity, store, session = session), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"update.router","features":[{"type":"update-actions","backup":"$backup"}]}""")))
        activity.setContentView(FrameLayout(activity).apply { addView(tile, FrameLayout.LayoutParams(360, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        idle()
        return all(tile).filterIsInstance<ButtonGroup>().single().getChildAt(1)
    }

    private fun ask(button: View = install()): UpdateBackupDialog.Question {
        button.performClick()
        idle()
        assertTrue("it asks", UpdateBackupDialog.lastShown!!.isShowing)
        assertEquals("and does nothing yet", emptyList<String>(), calls)
        return UpdateBackupDialog.lastView!!
    }

    private fun installed(backup: Boolean) = listOf("""update.install {"entity_id":"update.router","backup":$backup}""")

    @Test fun createInstallsWithABackupAndNoWithoutOne() {
        update()
        for (backup in listOf(true, false)) {
            calls.clear()
            val q = ask()
            val button = if (backup) q.create else q.no
            button.performClick()
            button.performClick()
            q.closeButton.performClick()
            idle()
            assertEquals("once", installed(backup), calls)
            assertFalse(UpdateBackupDialog.lastShown!!.isShowing)
        }
    }

    @Test fun closingItInAnyWayInstallsNothing() {
        update()
        val ways = mapOf<String, (UpdateBackupDialog.Question) -> Unit>(
            "the close button" to { it.closeButton.performClick() },
            "the scrim" to { it.performClick() },
            "Back" to { q -> for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) q.dispatchKeyEvent(KeyEvent(a, KeyEvent.KEYCODE_BACK)) },
            "Android's cancel" to { UpdateBackupDialog.lastShown!!.cancel() },
            "its window gone" to { UpdateBackupDialog.lastShown!!.dismiss() },
        )
        for ((how, close) in ways) {
            val q = ask()
            close(q)
            idle()
            assertFalse("$how closes it", UpdateBackupDialog.lastShown!!.isShowing)
            // A finger that was on its way there.
            q.create.performClick(); q.no.performClick()
            idle()
            assertEquals(how, emptyList<String>(), calls)
        }
    }

    @Test fun onlyAnUpdateThatCanMakeOneAsks() {
        update(features = 1)
        install().performClick()
        idle()
        assertEquals("at once, as Home Assistant does", installed(false), calls)
        calls.clear()
        // Any other word is a no there.
        update()
        install("later").performClick()
        idle()
        assertEquals(installed(false), calls)
    }

    @Test fun askedTwiceThereIsOneQuestionAndOneAnswer() {
        update()
        val button = install()
        val q = ask(button)
        val first = UpdateBackupDialog.lastShown
        button.performClick()
        idle()
        assertSame(first, UpdateBackupDialog.lastShown)
        assertEquals("the second asking is no answer", emptyList<String>(), calls)
        q.create.performClick()
        idle()
        assertEquals(installed(true), calls)
        // The next is a new one.
        calls.clear()
        assertNotSame(q, ask(button))
    }

    @Test fun theSecondTapOfADoubleTapAnswersNothing() {
        update()
        install().performClick()
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
        val q = UpdateBackupDialog.lastView!!
        val at = SystemClock.uptimeMillis()
        for (b in listOf(q.create, q.no)) for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(at, at, a, 5f, 5f, 0).let { b.dispatchTouchEvent(it); it.recycle() }
        idle()
        assertEquals(emptyList<String>(), calls)
        assertTrue(UpdateBackupDialog.lastShown!!.isShowing)
    }

    @Test fun whatTheUpdateCanDoIsAskedAgainWithTheAnswer() {
        val since = mapOf<String, () -> Unit>(
            "installed elsewhere" to { update(state = "off") },
            "under way" to { update(more = arrayOf("in_progress" to true)) },
            "unavailable" to { update(state = "unavailable") },
        )
        for ((what, change) in since) {
            update()
            val q = ask()
            change()
            q.create.performClick()
            idle()
            assertEquals(what, emptyList<String>(), calls)
        }
    }

    @Test fun oneThatCantOpenInstallsNothing() {
        update()
        val button = install()
        activity.finish()
        controller.pause().stop().destroy()
        val before = ShadowDialog.getShownDialogs().size
        val answers = ArrayList<UpdateBackupDialog.Answer>()
        UpdateBackupDialog.ask(testContext(object : android.content.ContextWrapper(activity) { override fun getSystemService(name: String): Any? = error("no windows here") }, store, session = session)) { answers += it }
        button.performClick()
        idle()
        assertEquals(listOf(UpdateBackupDialog.Answer.NONE), answers)
        assertEquals(before, ShadowDialog.getShownDialogs().count { it.isShowing })
        assertEquals(emptyList<String>(), calls)
    }
}
