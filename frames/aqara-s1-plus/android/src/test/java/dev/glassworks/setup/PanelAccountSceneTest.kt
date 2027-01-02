/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.PanelAccountCoordinator
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsItem
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.settings.CoreSettings
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Verifies the real [SetupFlow.ACCOUNT] / [PanelAccountScene] UI across S1 (1440x720), 480x480,
 * large text (1.6x), TalkBack accessibility metadata, keyboard navigation, RTL, and all 9 languages.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelAccountSceneTest {
    private val T = Catalog("onboarding")

    @Before
    fun fonts() {
        Mockup.interFromSources()
    }

    @After
    fun resetLanguage() {
        Language.setProfile(null)
    }

    private fun model(state: PanelAccountCoordinator.UiState) = SetupOverlay.Model(
        step = SetupFlow.ACCOUNT,
        done = setOf(SetupFlow.WIFI, SetupFlow.SIGNIN, SetupFlow.HA),
        wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Maple Street"),
        haUrl = "http://homeassistant.local:8123",
        haSource = "mdns",
        panelIp = "192.0.2.10",
        signedIn = true,
        homeChosen = true,
        account = state,
    )

    private fun buildOverlay(w: Int, h: Int, fontScale: Float = 1f, rtl: Boolean = false): SetupOverlay {
        val a = Mockup.activity()
        if (fontScale != 1f) {
            val cfg = Configuration(a.resources.configuration).apply { this.fontScale = fontScale }
            @Suppress("DEPRECATION")
            a.resources.updateConfiguration(cfg, a.resources.displayMetrics)
        }
        val s = SetupOverlay(a, if (w == h) TestFrames.tablet(a) else TestFrames.s1())
        if (rtl) {
            RuntimeEnvironment.getApplication().applicationInfo.flags =
                RuntimeEnvironment.getApplication().applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            s.layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        SetupEyes.stage(s).inPlace = true
        return s
    }

    private fun render(s: SetupOverlay, state: PanelAccountCoordinator.UiState, w: Int, h: Int) {
        s.render(model(state))
        Mockup.idle()
        Mockup.layout(s, w, h)
    }

    private fun shownTexts(v: View): List<TextView> = when {
        !v.isShown -> emptyList()
        v is TextView -> listOf(v).filter { it.text.isNotBlank() }
        v is ViewGroup -> (0 until v.childCount).flatMap { shownTexts(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test
    @Config(qualifiers = "w480dp-h480dp-land-mdpi")
    fun allStatesFit480x480WithButtonsInBoundsAndExpectedCopy() {
        val s = buildOverlay(480, 480)
        val states = listOf(
            PanelAccountCoordinator.UiState.Offer(false, null),
            PanelAccountCoordinator.UiState.Offer(true, "Admin Panel"),
            PanelAccountCoordinator.UiState.Working,
            PanelAccountCoordinator.UiState.Done("Wall panel"),
            PanelAccountCoordinator.UiState.FailedClean,
            PanelAccountCoordinator.UiState.FailedLeftover("Wall panel"),
            PanelAccountCoordinator.UiState.FailedLeftover("Wall panel", maybeOtherPanel = true),
            PanelAccountCoordinator.UiState.SupersededLeftover("Wall panel"),
            PanelAccountCoordinator.UiState.SupersededLeftover("Wall panel", maybeOtherPanel = true),
            PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"),
            PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false),
            PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false, busy = true),
        )
        for (st in states) {
            render(s, st, 480, 480)
            val texts = shownTexts(s)
            assertTrue("has visible texts for $st", texts.isNotEmpty())
            SetupEyes.assertWhole("480x480 $st", s, 480, 480)
        }
        // Admin-only dashboard warning shown when flagged
        render(s, PanelAccountCoordinator.UiState.Offer(true, "Admin Panel"), 480, 480)
        assertTrue(shownTexts(s).any { "Admin Panel" in it.text.toString() && "administrators" in it.text.toString() })

        // Leftover failure: confirmed-owned names unfinished user; found-by-name-only warns not to delete another panel's user
        render(s, PanelAccountCoordinator.UiState.FailedLeftover("Wall panel 2"), 480, 480)
        val leftover = shownTexts(s).joinToString(" ") { it.text.toString() }
        assertTrue("names leftover user", "Wall panel 2" in leftover)
        assertTrue("confirmed-owned keeps unfinished-user wording", "unfinished user" in leftover)
        assertFalse("never claims nothing is left", "nothing is left of it" in leftover)

        render(s, PanelAccountCoordinator.UiState.FailedLeftover("Wall panel 2", maybeOtherPanel = true), 480, 480)
        val leftoverUncertain = shownTexts(s).joinToString(" ") { it.text.toString() }
        assertTrue("names possible leftover user", "Wall panel 2" in leftoverUncertain)
        assertTrue("warns about other panels", "no other panel uses it" in leftoverUncertain)
        assertFalse("does not call another panel's possible user unfinished", "unfinished user" in leftoverUncertain)

        // Superseded leftover: same distinction when user was only found by name
        render(s, PanelAccountCoordinator.UiState.SupersededLeftover("Wall panel 3"), 480, 480)
        val supLeftover = shownTexts(s).joinToString(" ") { it.text.toString() }
        assertTrue("names superseded leftover user", "Wall panel 3" in supLeftover)
        assertTrue("shows Continue", T("onboarding.continue") in shownTexts(s).map { it.text.toString() })
        assertFalse("never claims panel still uses yours", "still uses yours" in supLeftover)

        render(s, PanelAccountCoordinator.UiState.SupersededLeftover("Wall panel 3", maybeOtherPanel = true), 480, 480)
        val supUncertain = shownTexts(s).joinToString(" ") { it.text.toString() }
        assertTrue("names superseded uncertain user", "Wall panel 3" in supUncertain)
        assertTrue("superseded uncertain warns about other panels", "no other panel uses it" in supUncertain)
        assertFalse("superseded uncertain never claims panel still uses yours", "still uses yours" in supUncertain)

        // RevokeUnconfirmed: confirmed switch tells user to end their sign-in; unconfirmed switch stays neutral
        render(s, PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = true), 480, 480)
        val notEnded = shownTexts(s).joinToString(" ") { it.text.toString() }
        assertTrue("confirmed switch says panel uses its own account", "uses its own account now" in notEnded)
        assertTrue("confirmed switch points to Security", "Security" in notEnded)

        render(s, PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false), 480, 480)
        val notEndedUncertain = shownTexts(s).joinToString(" ") { it.text.toString() }
        assertTrue("unconfirmed switch explains panel can't check yet", "can't check yet" in notEndedUncertain)
        assertFalse("unconfirmed switch never claims panel switched", "uses its own account now" in notEndedUncertain)
        assertFalse("unconfirmed switch never advises ending sign-in", "Security" in notEndedUncertain || "End it" in notEndedUncertain)
        assertTrue("unconfirmed switch keeps Try again", T("onboarding.again") in shownTexts(s).map { it.text.toString() })
        assertTrue("unconfirmed switch keeps Continue", T("onboarding.continue") in shownTexts(s).map { it.text.toString() })

        // Unconfirmed switch while Continue is checking: same neutral text, buttons off, no "Creating the account" words, back disabled
        render(s, PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false, busy = true), 480, 480)
        val waitingLabels = shownTexts(s).map { it.text.toString() }
        val waitingText = waitingLabels.joinToString(" ")
        assertTrue("keeps neutral heading", T("onboarding.account.not_ended.title") in waitingLabels)
        assertTrue("keeps neutral body", "can't check yet" in waitingText)
        assertFalse("never shows Creating the account", T("onboarding.account.working.title") in waitingLabels)
        assertFalse("never shows 15 seconds wait text", "15 seconds" in waitingText)
        assertFalse("Try again hidden while busy", T("onboarding.again") in waitingLabels)
        assertFalse("Continue hidden while busy", T("onboarding.continue") in waitingLabels)
        assertFalse("back disabled while busy", s.back())
    }

    @Test
    @Config(qualifiers = "w480dp-h480dp-land-mdpi")
    fun largeTextKeepsAllActionsReachableAndMoreSheetWorks() {
        val s = buildOverlay(480, 480, fontScale = 1.6f)
        render(s, PanelAccountCoordinator.UiState.Offer(true, null), 480, 480)
        val texts = shownTexts(s).map { it.text.toString() }
        assertTrue("create button visible at 1.6x", T("onboarding.account.create") in texts)
        assertTrue("use mine visible at 1.6x", T("onboarding.account.use_mine") in texts)
        assertTrue("more visible at 1.6x", T("onboarding.more") in texts)

        // Open More sheet and verify all 3 items + TalkBack focus + Escape/Back closes it
        SetupEyes.tap(s, T("onboarding.more"))
        Mockup.idle()
        Mockup.layout(s, 480, 480)
        val moreTexts = shownTexts(s).map { it.text.toString() }
        assertTrue("What changes title", T("onboarding.account.more.title") in moreTexts)
        assertTrue("Won't open here", T("onboarding.account.more.open.lead") in moreTexts)
        assertTrue("Won't work here", T("onboarding.account.more.work.lead") in moreTexts)
        assertTrue("To undo it", T("onboarding.account.more.undo.lead") in moreTexts)
        assertTrue("Back closes More", s.back())
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun talkBackKeyboardAndWorkingBackLock() {
        var created = 0
        var dismissed = 0
        var retried = 0
        val s = buildOverlay(1440, 720).apply {
            onAccountCreate = { created++ }
            onAccountDismiss = { dismissed++ }
            onAccountRetryRevoke = { retried++ }
        }
        render(s, PanelAccountCoordinator.UiState.Offer(false, null), 1440, 720)

        // TalkBack: heading has polite live region, buttons are focusable and clickable
        val heading = shownTexts(s).first { it.text.toString() == T("onboarding.account.title") }
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, heading.accessibilityLiveRegion)
        val createBtn = shownTexts(s).first { it.text.toString() == T("onboarding.account.create") }
        assertTrue("primary button focusable for keyboard/TalkBack", createBtn.isFocusable && createBtn.isClickable)
        createBtn.performClick()
        assertEquals(1, created)

        // Working blocks back navigation so user cannot leave mid-creation
        render(s, PanelAccountCoordinator.UiState.Working, 1440, 720)
        assertFalse("back disabled while Working", s.back())

        // RevokeUnconfirmed routes Try again -> retryRevoke, Continue -> dismiss
        render(s, PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), 1440, 720)
        SetupEyes.tap(s, T("onboarding.again"))
        assertEquals(1, retried)
        SetupEyes.tap(s, T("onboarding.continue"))
        assertEquals(1, dismissed)

        // Keyboard Back key closes More sheet
        render(s, PanelAccountCoordinator.UiState.Offer(false, null), 1440, 720)
        SetupEyes.tap(s, T("onboarding.more"))
        Mockup.idle()
        assertTrue("More is open", T("onboarding.account.more.title") in shownTexts(s).map { it.text.toString() })
        val moreView = (0 until s.childCount).map(s::getChildAt).first { it.javaClass.simpleName == "SetupMore" }
        moreView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        Mockup.idle()
        assertFalse("KEYCODE_BACK closed More", T("onboarding.account.more.title") in shownTexts(s).map { it.text.toString() })
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun rtlLayoutRendersAllActionsInBounds() {
        val s = buildOverlay(1440, 720, rtl = true)
        render(s, PanelAccountCoordinator.UiState.Offer(false, null), 1440, 720)
        SetupEyes.assertWhole("RTL 1440x720 Offer", s, 1440, 720)
        for (label in listOf(T("onboarding.account.create"), T("onboarding.account.use_mine"), T("onboarding.more"))) {
            val box = SetupEyes.box(s, SetupEyes.button(s, label))
            assertTrue("RTL action '$label' unclipped in 1440x720: $box", box.left >= 0 && box.right <= 1440 && box.top >= 0 && box.bottom <= 720)
        }
    }

    @Test
    @Config(qualifiers = "w480dp-h480dp-land-mdpi")
    fun allNineLanguagesRenderCleanlyAt480x480() {
        val langs = listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")
        for (lang in langs) {
            Language.setProfile(lang)
            val s = buildOverlay(480, 480)
            val defaultName = T("onboarding.account.default_name")
            for (st in listOf(
                PanelAccountCoordinator.UiState.Offer(false, null),
                PanelAccountCoordinator.UiState.Working,
                PanelAccountCoordinator.UiState.Done(defaultName),
                PanelAccountCoordinator.UiState.FailedClean,
                PanelAccountCoordinator.UiState.FailedLeftover(defaultName, maybeOtherPanel = true),
                PanelAccountCoordinator.UiState.SupersededLeftover(defaultName, maybeOtherPanel = true),
                PanelAccountCoordinator.UiState.RevokeUnconfirmed(defaultName),
                PanelAccountCoordinator.UiState.RevokeUnconfirmed(defaultName, switchConfirmed = false),
            )) {
                render(s, st, 480, 480)
                assertTrue("$lang $st rendered", shownTexts(s).isNotEmpty())
                SetupEyes.assertWhole("$lang 480x480 $st", s, 480, 480)
            }
        }
    }

    @Test
    fun signOutAndFactoryResetConfirmationsMentionPanelAccountOnlyWhenActive() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = KioskPrefs(app)
        fun confirms(panelName: String?): Pair<String, String> {
            val core = CoreSettings(
                prefs = prefs,
                version = "1.0.0",
                status = { "" },
                deviceSettings = null,
                licences = SettingsItem.Link("Licences", "", section = "licences"),
                live = CoreSettings.Live(
                    signOut = { done -> done(null) },
                    factoryReset = { done -> done(null) },
                ),
                hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = false, pane = null), light = false, touch = true),
                account = { panelName ?: "Alex" },
                panelAccountName = { panelName },
            )
            val all = core.sections().values.flatMap { it.items }
            val signOut = all.filterIsInstance<SettingsItem.Action>().first { it.title == CoreSettings.ACCOUNT_TITLE }.confirm!!.detail
            val reset = all.filterIsInstance<SettingsItem.Action>().first { it.title.contains("Reset", ignoreCase = true) }.confirm!!.detail
            return signOut to reset
        }

        val (plainOut, plainReset) = confirms(null)
        assertFalse("personal account sign-out has no panel-user note", "stays in Home Assistant" in plainOut)
        assertFalse("personal account reset has no panel-user note", "stays in Home Assistant" in plainReset)

        val (panelOut, panelReset) = confirms("Wall panel")
        assertTrue("panel-account sign-out mentions panel user", "Wall panel" in panelOut && "delete it there" in panelOut)
        assertTrue("panel-account reset mentions panel user", "Wall panel" in panelReset && "delete it there" in panelReset)
    }
}
