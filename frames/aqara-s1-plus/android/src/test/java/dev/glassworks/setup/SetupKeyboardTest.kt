package dev.glassworks.setup

import android.app.Application
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import dev.glassworks.improv.WifiProvisioner
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.provisioning.ImprovDone.Via
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Settings and setup share one window and one keyboard (#4644). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SetupKeyboardTest {
    @get:Rule val lightInPlace = LightInPlace()
    private val a = Mockup.activity()
    private val setup = SetupOverlay(a, TestFrames.s1())
    private val settings = KioskSettingsOverlay(a)
    private val dashboard = EditText(a)
    private val keyboard = a.getSystemService(InputMethodManager::class.java)
    private val offline = SetupOverlay.Model(
        step = SetupFlow.WIFI, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED),
        haUrl = null, haSource = "", panelIp = null, signedIn = false,
        networks = Networks(listOf(WifiNetwork("Harbour", -40, true, "WPA2"))),
    )
    private val online = offline.copy(step = SetupFlow.SIGNIN, done = setOf(SetupFlow.WIFI),
        wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Harbour"))

    init {
        setup.mayTakeInput = { !settings.isShowing }
        a.setContentView(FrameLayout(a).apply {
            // The dashboard can take focus as soon as setup removes the active field.
            addView(dashboard)
            addView(setup)
            addView(settings)
        })
    }

    private fun typeHere(field: EditText) {
        assertTrue(field.requestFocus())
        keyboard.showSoftInput(field, 0)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
    }

    private fun openSettings() {
        val name = SettingsItem.Text("Panel name", "", SettingsItem.TextKind.PLAIN, { "" }) { _, done -> done(null) }
        settings.show(KioskSettingsOverlay.Model(listOf(SettingsSection("panel", "Panel", listOf(name))), "1.0.0", setOf("panel")))
        Mockup.idle()
    }

    private fun inSettings(): EditText {
        openSettings()
        SetupEyes.tap(settings, "Panel name")
        return SetupEyes.views(settings).filterIsInstance<EditText>().first { it.isShown }.also(::typeHere)
    }

    private fun inSetup(button: String): EditText {
        Mockup.idle()
        SetupEyes.tap(setup, button)
        return SetupEyes.views(setup).filterIsInstance<EditText>().first { it.isShown }.also(::typeHere)
    }

    @Test fun settingsKeepsTheKeyboardThroughSetupRefreshes() {
        setup.render(offline)
        val field = inSettings()
        for (part in listOf("Read", "ing ", "room")) {
            field.append(part)
            setup.render(offline)
            Mockup.idle()
            assertTrue(field.isFocused)
            assertTrue(shadowOf(keyboard).isSoftInputVisible)
        }
        assertEquals("Reading room", field.text.toString())
    }

    @Test fun setupAppearingChangingAndLeavingUnderSettingsKeepsItsKeyboard() {
        val field = inSettings()
        setup.render(offline)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
        setup.render(offline.copy(step = SetupFlow.SIGNIN))
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
        setup.hide()
        assertTrue(field.isFocused)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun thePasswordKeepsTheKeyboardUntilSetupChangesSteps() {
        setup.render(offline)
        val field = inSetup("Harbour")
        repeat(3) {
            field.append("x")
            setup.render(offline)
            Mockup.idle()
            assertTrue(field.isFocused)
            assertTrue(shadowOf(keyboard).isSoftInputVisible)
        }
        setup.render(online)
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun setupAppearingOverTheDashboardClosesItsKeyboard() {
        typeHere(dashboard)
        setup.render(offline)
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun changingStepsDismissesTheKeyboardEvenWhenBothAskForTheHomeAddress() {
        setup.render(online)
        val field = inSetup("Type the address instead")
        field.append("homeassistant.local")
        setup.render(online)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
        setup.render(online.copy(step = SetupFlow.HA))
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun backFromThePasswordClosesTheKeyboardEvenAfterMovingFocusToTheEye() {
        setup.render(offline)
        val field = inSetup("Harbour")
        assertTrue(SetupEyes.button(setup, "Show password").requestFocusFromTouch())
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
        assertTrue(setup.back())
        assertFalse(field.isShown)
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun backFromTheAddressClosesTheKeyboardWhenTheDashboardCanTakeFocus() {
        setup.render(online)
        val field = inSetup("Type the address instead")
        assertTrue(setup.back())
        assertFalse(field.isShown)
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun connectClosesTheKeyboardWhenTheAddressLeavesTheSameStep() {
        setup.render(online)
        val field = inSetup("Type the address instead")
        field.append("homeassistant.local")
        assertTrue(SetupEyes.button(setup, "Connect").requestFocusFromTouch())
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
        SetupEyes.tap(setup, "Connect")
        assertFalse(field.isShown)
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun aHomeDisappearingWhileTypingKeepsTheSameAddressFieldAndKeyboard() {
        setup.render(online.copy(haUrl = "http://homeassistant.local:8123"))
        val field = inSetup("Use a different one")
        field.append("homeassistant.local")
        setup.render(online)
        assertTrue(field.isShown && field.isFocused)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun closingMoreBehindSettingsLeavesTheKeyboardAndFocusWithSettings() {
        setup.render(offline)
        Mockup.idle()
        assertTrue(SetupEyes.button(setup, "More").requestFocusFromTouch())
        SetupEyes.tap(setup, "More")
        val name = inSettings()
        setup.hideNow()
        Mockup.idle()
        assertTrue(name.isFocused)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun closingMoreReturnsFocusToItsButtonWhileSetupHasTheKeys() {
        setup.render(offline)
        Mockup.idle()
        val more = SetupEyes.button(setup, "More")
        assertTrue(more.requestFocusFromTouch())
        SetupEyes.tap(setup, "More")
        assertTrue(setup.back())
        Mockup.idle()
        assertTrue(more.isFocused)
    }

    private fun startJoin(): EditText {
        setup.render(offline)
        val password = inSetup("Harbour")
        setup.render(offline.copy(installer = InstallerWifi("Harbour", InstallerWifi.Phase.CONNECTING, via = Via.PANEL)))
        assertFalse(password.isShown)
        return password
    }

    private fun wrongPassword() {
        setup.render(offline.copy(installer = InstallerWifi("Harbour", InstallerWifi.Phase.FAILED,
            WifiProvisioner.WRONG_PASSWORD, via = Via.PANEL)))
        Mockup.idle()
    }

    @Test fun aFailedJoinDoesNotMoveTypingFromSettingsIntoThePassword() {
        val password = startJoin()
        val name = inSettings()
        wrongPassword()
        assertTrue(password.isShown)
        assertTrue(name.isFocused)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun aFailedJoinDoesNotOpenTheKeyboardOverTheSettingsMenu() {
        val password = startJoin()
        openSettings()
        assertTrue(settings.hasFocus())
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
        wrongPassword()
        assertTrue(password.isShown)
        assertTrue(settings.hasFocus())
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun afterCancelTheSettingsMenuStillCoversAJoinThatFails() {
        val password = startJoin()
        inSettings()
        SetupEyes.tap(settings, "Cancel")
        assertTrue(settings.isShowing)
        assertTrue(dashboard.requestFocus())
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
        wrongPassword()
        assertTrue(password.isShown)
        assertFalse(password.isFocused)
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun aFailedJoinBringsTheKeyboardBackWhenOnlyTheDashboardHasFocus() {
        val password = startJoin()
        assertTrue(dashboard.requestFocus())
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
        wrongPassword()
        assertTrue(password.isFocused)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
    }
}
