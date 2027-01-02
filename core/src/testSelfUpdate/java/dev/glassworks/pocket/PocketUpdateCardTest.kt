/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import android.content.Intent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.i18n.Language
import dev.glassworks.theme.Themes
import dev.glassworks.ui.OverlayLook
import dev.glassworks.update.ApkDownload
import dev.glassworks.update.AppVersion
import dev.glassworks.update.ReleaseAsset
import dev.glassworks.update.ReleaseLine
import dev.glassworks.update.UpdateChannel
import dev.glassworks.update.UpdateHttp
import dev.glassworks.update.UpdateOffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** An update in each of its states, for [PocketUpdateCardTest] and [PocketUpdateMockups]. */
internal object UpdateStates {
    private val apk = ReleaseAsset("app.apk", "https://github.com/GlassworksHQ/glassworks/releases/download/t/app.apk", 84_200_000)
    val offer = UpdateOffer(AppVersion(1, 3, 1), "generic-android-v1.3.1", "", "", apk, apk)
    val all: Map<String, PocketUpdates.State> = linkedMapOf(
        "none" to PocketUpdates.State.None(),
        "newest" to PocketUpdates.State.None(asked = true),
        "checking" to PocketUpdates.State.Checking,
        "offline" to PocketUpdates.State.CheckFailed(network = true),
        "later" to PocketUpdates.State.CheckFailed(network = false),
        "available" to PocketUpdates.State.Available(offer),
        "metered" to PocketUpdates.State.AsksSize(offer),
        "permission" to PocketUpdates.State.AsksPermission(offer),
        "permission-lost" to PocketUpdates.State.AsksPermission(offer, lost = true),
        "downloading" to PocketUpdates.State.Downloading(offer, 0.45),
        "ready" to PocketUpdates.State.Ready(offer, File("a"), ByteArray(0)),
        "installing" to PocketUpdates.State.Installing(offer),
    ) + PocketUpdates.Why.entries.associate { "failed-${it.name.lowercase()}" to PocketUpdates.State.Failed(offer, it) }

    private object Idle : UpdateWork {
        override fun releases(etag: String?) = UpdateHttp.Answer.None
        override fun download(offer: UpdateOffer, progress: ApkDownload.Progress) = ApkDownload.Result.Stopped
        override fun recheck(apk: File, sha256: ByteArray, offer: UpdateOffer): String? = null
        override fun install(apk: File, session: (Int) -> Unit) = Unit
        override fun tidy(keep: Boolean, committed: Int) = Unit
        override fun here(offer: UpdateOffer) = false
        override fun fits(apk: File) = true
        override fun installing(session: Int) = false
        override fun mayInstall() = true
        override fun metered() = false
        override fun allowScreens() = emptyList<Intent>()
        override fun picked(): UpdateChannel? = null
        override val abis = listOf("arm64-v8a")
        override fun now() = 0L
    }

    fun updates(state: PocketUpdates.State) = PocketUpdates(
        "1.3.0", ReleaseLine.GENERIC_ANDROID, PocketUpdateStore(RuntimeEnvironment.getApplication()), Idle, background = {}, later = { _, _ -> },
    ).also { it.state = state }

    fun texts(v: View): List<TextView> = when {
        v.visibility != View.VISIBLE -> emptyList()
        v is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> listOfNotNull(v as? TextView)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h568dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PocketUpdateCardTest {
    private val look = OverlayLook(Themes.DEFAULT.palette)

    @After fun reset() {
        Language.reset()
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun draw(state: PocketUpdates.State, widthDp: Int = 228): PocketUpdateCard = PocketUpdateCard(RuntimeEnvironment.getApplication(), look, UpdateStates.updates(state)).apply {
        val w = (widthDp * resources.displayMetrics.density).toInt()
        measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layout(0, 0, w, measuredHeight)
    }

    /** In the sidebar's width on a small phone, with Android's largest text. */
    @Test fun everyWordFitsInEveryLanguage() {
        val wrong = sortedSetOf<String>()
        fun expect(what: String, ok: Boolean) { if (!ok) wrong += what }
        for (scale in listOf(1f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            for (language in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) {
                Language.setProfile(language)
                for ((name, state) in UpdateStates.all) {
                    val card = draw(state)
                    for (t in UpdateStates.texts(card)) {
                        val where = "$language $name at $scale: ${t.text}"
                        expect("$where: a missing text", !t.text.startsWith("pocket."))
                        val lines = t.layout
                        expect("$where: cut at the bottom", lines.height <= t.height - t.paddingTop - t.paddingBottom)
                        for (i in 0 until lines.lineCount) {
                            expect("$where: too wide", lines.getLineMax(i) <= t.width - t.paddingLeft - t.paddingRight + 1)
                            expect("$where: cut", lines.getEllipsisCount(i) == 0)
                            val end = lines.getLineEnd(i)
                            if (i < lines.lineCount - 1) expect("$where: broken at ${t.text.substring(0, end).takeLast(12)}", t.text[end - 1].let { it == ' ' || it == '\n' || it == '-' || it == '\u00a0' })
                        }
                    }
                }
            }
        }
        if (wrong.isNotEmpty()) System.err.println(wrong.joinToString("\n"))
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** TalkBack reads what's going on and what to do about it, and not each megabyte. */
    @Test fun everyChangeIsReadOutButTheMegabytes() {
        fun around(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(around(v.getChildAt(i))) }
        fun read(card: View) = around(card).filter { it.accessibilityLiveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE && it.visibility == View.VISIBLE }.map { (it as TextView).text.toString() }.toList()
        assertEquals(listOf("Downloading the update"), read(draw(UpdateStates.all.getValue("downloading"))))
        for ((name, state) in UpdateStates.all - "downloading") {
            val card = draw(state)
            assertEquals(name, UpdateStates.texts(card).filter { !it.isClickable }.map { it.text.toString() }, read(card))
        }
        val updates = UpdateStates.updates(UpdateStates.all.getValue("downloading"))
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val card = PocketUpdateCard(activity, look, updates).also(activity::setContentView)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        updates.state = PocketUpdates.State.Failed(UpdateStates.offer, PocketUpdates.Why.NETWORK)
        assertTrue(read(card).any { it.startsWith("Check your internet connection") })
    }

    /** What to do comes first, and every state someone could be stuck in has a button. */
    @Test fun everyProblemHasAWayOn() {
        for ((name, state) in UpdateStates.all) {
            val buttons = UpdateStates.texts(draw(state)).filter { it.isClickable }.map { it.text.toString() }
            if (name in listOf("checking", "installing")) assertEquals(name, emptyList<String>(), buttons)
            else assertTrue(name, buttons.isNotEmpty())
        }
    }

    @Test fun itFollowsWhatGoesOnWhileItIsShown() {
        val updates = UpdateStates.updates(UpdateStates.all.getValue("available"))
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val card = PocketUpdateCard(activity, look, updates)
        activity.setContentView(card)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        updates.state = PocketUpdates.State.Downloading(UpdateStates.offer, 0.5)
        assertTrue(UpdateStates.texts(card).any { it.text.toString().substringBefore("\n") == "43\u00a0MB of 85\u00a0MB" })
        UpdateStates.texts(card).single { it.isClickable }.performClick()
        assertTrue(updates.state is PocketUpdates.State.Available)
        assertEquals("Update", UpdateStates.texts(card).single { it.isClickable }.text.toString())
    }

    @Test fun nothingHasArrivedBeforeTheFirstByte() {
        fun says(fraction: Double) = UpdateStates.texts(draw(PocketUpdates.State.Downloading(UpdateStates.offer, fraction)))[1].text.toString().substringBefore("\n")
        assertEquals("0\u00a0MB of 85\u00a0MB", says(0.0))
        assertEquals("1\u00a0MB of 85\u00a0MB", says(0.000_01))
        assertEquals("85\u00a0MB of 85\u00a0MB", says(1.0))
    }

    @Test fun itsButtonsAreLargeEnoughToHit() {
        for ((name, state) in UpdateStates.all) for (b in UpdateStates.texts(draw(state)).filter { it.isClickable }) {
            assertTrue("$name: ${b.text} is ${b.height} px", b.height >= 44 * b.resources.displayMetrics.density)
        }
    }

    @Test fun theSidebarSaysItInAFewWords() {
        fun said(name: String) = UpdateStates.updates(UpdateStates.all.getValue(name)).news?.let { Triple(it.label, it.under, it.percent) }
        assertNull(said("none"))
        assertNull(said("offline"))
        assertEquals(Triple("Update Glassworks", "Version 1.3.1, 85\u00a0MB", null), said("available"))
        assertEquals(Triple("Downloading the update", "Then Glassworks closes", 45), said("downloading"))
        assertEquals(Triple("Allow updates", "Version 1.3.1", null), said("permission"))
        assertEquals(Triple("Install the update", "Version 1.3.1", null), said("ready"))
        assertNotNull(said("failed-network"))
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xxhdpi")
    fun fittingNeverShrinksBelowMinimumSpAtHighDensityAndLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        Language.setProfile("de")
        val card = draw(UpdateStates.all.getValue("failed-network"), widthDp = 96)
        val dm = card.resources.displayMetrics
        assertEquals(3f, dm.density, 0.01f)
        val floorPx = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 9f, dm)
        for (t in UpdateStates.texts(card)) {
            assertTrue("${t.text}: ${t.textSize}px < ${floorPx}px", t.textSize >= floorPx - 0.5f)
        }
    }
}
