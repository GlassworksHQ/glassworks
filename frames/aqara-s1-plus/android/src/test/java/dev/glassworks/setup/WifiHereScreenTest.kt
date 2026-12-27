package dev.glassworks.setup

import android.app.Application
import android.graphics.drawable.PictureDrawable
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.improv.ImprovState
import dev.glassworks.improv.WifiProvisioner
import dev.glassworks.platform.HotspotNetwork
import dev.glassworks.provisioning.ImprovDone.Via
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.setup.SetupEyes.can
import dev.glassworks.setup.SetupEyes.sees
import dev.glassworks.setup.SetupEyes.tap
import dev.glassworks.setup.SetupEyes.texts
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock

/** The Wi-Fi step where the panel can join a network by itself: pick yours, type the password, and what goes wrong. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WifiHereScreenTest {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun interFromSources() = Mockup.interFromSources()

    private val harbour = WifiNetwork("Harbour", -40, true, "WPA2")
    private val guest = WifiNetwork("Harbour Guest", -50, false, "NO")
    private val office = WifiNetwork("Office", -60, true, "WPA2 EAP")
    private val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)
    private val online = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Lighthouse")
    private val offer = HotspotStep.card(SetupHotspot.View.Off(null, null), HotspotPermission.Step.Ready, null)

    private val joins = mutableListOf<Pair<String, String>>()
    private var settings = 0
    private val asked = mutableListOf<HotspotStep.Action>()
    private var choosing = 0
    private lateinit var s: SetupOverlay

    private fun show(nets: List<WifiNetwork> = listOf(harbour, guest, office), spot: HotspotStep.Card? = offer, wifi: WifiSetupStatus.Snapshot = offline, step: String = SetupFlow.WIFI, done: Set<String> = emptySet(), before: (SetupOverlay) -> Unit = {}) {
        val a = Mockup.activity()
        s = SetupOverlay(a, TestFrames.s1()).apply {
            onJoinNetwork = { n, p -> joins += n to p }
            onChooseNetwork = { settings++ }
            onHotspotAction = { asked += it }
            onChoosingNetwork = { choosing++ }
        }
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        before(s)
        render(SetupOverlay.Model(step = step, done = done, wifi = wifi, haUrl = null, haSource = "", panelIp = null, signedIn = false, networks = Networks(nets), hotspot = spot))
    }

    private fun render(m: SetupOverlay.Model) { s.render(m); Mockup.idle(); Mockup.layout(s) }
    private fun change(f: SetupOverlay.Model.() -> SetupOverlay.Model) = render(s.model!!.f())
    private fun at(phase: InstallerWifi.Phase, why: String? = null, on: String = "Harbour", via: Via = Via.PANEL, back: String? = null) = change { copy(installer = InstallerWifi(on, phase, why, back, via)) }
    private fun fails(why: String, on: String = "Harbour", back: String? = null) { at(InstallerWifi.Phase.CONNECTING, on = on); at(InstallerWifi.Phase.FAILED, why, on, back = back) }
    private val field get() = SetupEyes.views(s).filterIsInstance<EditText>().first { it.isShown }
    private val anyField get() = SetupEyes.views(s).filterIsInstance<EditText>().firstOrNull { it.isShown }
    private fun type(text: String) = field.setText(text)

    @Test fun theNetworksAreRightThereAndAPasswordIsAllItTakes() {
        show()
        assertTrue(texts(s).toString(), sees(s, "Which Wi-Fi is yours?"))
        tap(s, "Harbour")
        assertTrue(texts(s).toString(), sees(s, "Password for Harbour"))
        type("harbour-lights")
        tap(s, "Join")
        assertEquals(listOf("Harbour" to "harbour-lights"), joins)
        at(InstallerWifi.Phase.CONNECTING)
        assertTrue(texts(s).toString(), sees(s, "Joining Harbour") && sees(s, "This takes a few seconds."))
        assertNull("nothing to type meanwhile", anyField)
    }

    /** What fades from one scene to the next is a recording of it. One with a password would outlive its field. */
    @Test fun noPictureIsKeptOfAPassword() {
        fun pictures() = SetupEyes.views(s).filterIsInstance<ImageView>().count { it.drawable is PictureDrawable }
        show()
        s.can = SetupMove.ALL
        SetupEyes.button(s, "Harbour").performClick()
        assertEquals("the list fades", 1, pictures())
        Mockup.idle()
        type("harbour-lights")
        SetupEyes.button(s, "Show password").performClick()
        Mockup.idle()
        s.render(s.model!!.copy(installer = InstallerWifi("Harbour", InstallerWifi.Phase.CONNECTING, via = Via.PANEL)))
        assertTrue(texts(s).toString(), sees(s, "Joining Harbour"))
        assertEquals("the password doesn't", 0, pictures())
    }

    /** Another language makes Android build the screen anew: the network and the half-typed password are there again, and nothing that Android would keep has them. */
    @Test fun aScreenInAnotherLanguageGoesOnWithWhatWasTyped() {
        show()
        assertNull("nothing typed, nothing handed over", s.typed())
        tap(s, "Harbour")
        type("harbour-li")
        val typed = s.typed()!!
        assertFalse("$typed", "harbour" in "$typed".lowercase())
        s.hide()
        assertNull("closed: whoever comes next types it anew", s.typed())
        show(before = { it.again(typed) })
        assertTrue(texts(s).toString(), sees(s, "Password for Harbour"))
        assertEquals("harbour-li", field.text.toString())
        change { copy(closable = true) }
        assertNull("nor what somebody typed who came past the PIN", s.typed())
    }

    /** Android makes the activity anew, or it goes: the field isn't on any window then, and has nothing in it. */
    @Test fun aScreenThatGoesTakesThePasswordAlong() {
        show()
        tap(s, "Harbour")
        type("harbour-lights")
        val it = field
        (s.parent as ViewGroup).removeView(s)
        assertEquals("", it.text.toString())
    }

    @Test fun anOpenNetworkIsJoinedWithTheTap() {
        show()
        tap(s, "Harbour Guest")
        assertEquals(listOf("Harbour Guest" to ""), joins)
    }

    @Test fun theKeyboardsGoJoinsToo() {
        show()
        tap(s, "Harbour")
        type("harbour-lights")
        field.onEditorAction(EditorInfo.IME_ACTION_GO)
        assertEquals(1, joins.size)
    }

    @Test fun thePasswordIsDotsUntilTheEyeIsTappedAndAndroidKeepsNoneOfIt() {
        show()
        tap(s, "Harbour")
        assertTrue(field.transformationMethod is PasswordTransformationMethod)
        assertFalse("not in the saved state", field.isSaveEnabled)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, field.importantForAutofill)
        assertTrue("the keyboard learns nothing", field.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        type("harbour-lights")
        SetupEyes.button(s, "Show password").performClick()
        assertNull(field.transformationMethod)
        SetupEyes.button(s, "Hide password").performClick()
        assertTrue(field.transformationMethod is PasswordTransformationMethod)
        assertEquals("harbour-lights", field.text.toString())
    }

    @Test fun aPasswordThatIsTooShortIsSaidBeforeTheJoin() {
        show()
        tap(s, "Harbour")
        tap(s, "Join")
        assertFalse("nothing typed: nothing said", texts(s).any { "too short" in it })
        type("1234567")
        tap(s, "Join")
        assertTrue(texts(s).toString(), sees(s, "That password is too short. Wi-Fi passwords have at least 8 characters."))
        assertEquals("nothing went out", 0, joins.size)
    }

    @Test fun aWrongPasswordIsThereToCorrect() {
        show()
        tap(s, "Harbour")
        type("harbour-light")
        tap(s, "Join")
        fails(WifiProvisioner.WRONG_PASSWORD)
        assertTrue(texts(s).toString(), sees(s, "Password for Harbour") && sees(s, "That password didn't work. Check it and try again. Capital letters count."))
        assertEquals("harbour-light", field.text.toString())
        type("harbour-lights")
        tap(s, "Join")
        assertEquals("harbour-lights", joins.last().second)
        fails(WifiProvisioner.WRONG_PASSWORD)
        assertTrue("wrong again is said again", texts(s).any { it.startsWith("That password didn't work") })
    }

    @Test fun everyFailureThePasswordCausesEndsAtThePassword() {
        for (why in listOf(WifiProvisioner.WRONG_PASSWORD, WifiProvisioner.PSK_PASSWORD, WifiProvisioner.SAE_PASSWORD, WifiProvisioner.WEP_KEY, WifiProvisioner.UNUSABLE_PASSWORD)) {
            show()
            tap(s, "Harbour")
            type("harbour-lights")
            tap(s, "Join")
            fails(why)
            assertTrue("$why: ${texts(s)}", sees(s, "Password for Harbour") && sees(s, WifiWords.reason(why)))
        }
    }

    @Test fun aNetworkThatDidntAnswerIsTriedAgainWithoutTyping() {
        show()
        tap(s, "Harbour")
        type("harbour-lights")
        tap(s, "Join")
        fails(WifiProvisioner.TIMED_OUT, back = "Lighthouse")
        assertTrue(texts(s).toString(), sees(s, "Harbour didn't answer") && texts(s).any { it.endsWith("You're still on Lighthouse.") })
        tap(s, "Try again")
        assertEquals(listOf("Harbour" to "harbour-lights", "Harbour" to "harbour-lights"), joins)
        fails(WifiProvisioner.TIMED_OUT)
        tap(s, "Choose another network")
        assertTrue(texts(s).toString(), sees(s, "Which Wi-Fi is yours?"))
        tap(s, "Harbour")
        assertEquals("the password went with the network", "", field.text.toString())
        assertFalse(texts(s).any { "answer" in it })
    }

    @Test fun everyOtherFailureHasAWayOnAndItsReasonUnderMore() {
        for (why in listOf(WifiProvisioner.NOT_RECORDED, WifiProvisioner.RADIO_DIDNT_COME_BACK, WifiProvisioner.NO_LOCATION, WifiProvisioner.NO_SUGGESTIONS, "enableNetwork refused")) {
            show()
            tap(s, "Harbour")
            type("harbour-lights")
            tap(s, "Join")
            fails(why)
            assertTrue("$why: ${texts(s)}", sees(s, "That didn't work") && can(s, "Try again") && can(s, "Choose another network"))
            assertFalse("not in the library's words", texts(s).any { "enableNetwork" in it })
            tap(s, "More")
            assertTrue(why, sees(s, why))
            tap(s, "Close")
            assertFalse(sees(s, "What the panel saw"))
        }
    }

    @Test fun anOpenNetworksFailureIsNoQuestionForAPassword() {
        show()
        tap(s, "Harbour Guest")
        fails(WifiProvisioner.TIMED_OUT, on = "Harbour Guest")
        assertTrue(texts(s).toString(), sees(s, "Harbour Guest didn't answer"))
        tap(s, "Try again")
        assertEquals(2, joins.size)
    }

    @Test fun aNetworkThatAsksForAUserNameSaysSoAndIsNeverTried() {
        show()
        tap(s, "Office")
        assertTrue(texts(s).toString(), texts(s).any { it.startsWith("This network needs a user name too") })
        assertEquals(0, joins.size)
        tap(s, "Harbour")
        assertFalse(texts(s).any { it.startsWith("This network needs a user name") })
    }

    @Test fun wifiOff() {
        var on = 0
        show()
        s.onTurnOnWifi = { on++ }
        change { copy(networks = Networks(off = true)) }
        assertTrue(texts(s).toString(), sees(s, "Wi-Fi is off"))
        tap(s, "Turn on Wi-Fi")
        assertEquals(1, on)
        change { copy(networks = Networks(looking = true)) }
        assertTrue(texts(s).toString(), sees(s, "Looking for Wi-Fi around you."))
    }

    @Test fun moreThanAFewWaitBehindOneRow() {
        val nets = (1..6).map { WifiNetwork("Quay $it", -40 - it, true, "WPA2") }
        show(nets)
        assertEquals(listOf("Quay 1", "Quay 2", "Quay 3"), texts(s).filter { it.startsWith("Quay") })
        tap(s, "More networks")
        assertEquals(listOf("Quay 4", "Quay 5", "Quay 6"), texts(s).filter { it.startsWith("Quay") })
        tap(s, "My network isn't here")
        assertEquals("Android's own page", 1, settings)
        assertTrue(s.back())
        assertTrue(texts(s).toString(), sees(s, "Quay 1"))
        assertFalse("the first scene has none before it", s.back())
    }

    @Test fun backLeavesThePasswordAndForgetsIt() {
        show()
        tap(s, "Harbour")
        type("harbour-lights")
        val letters = field
        SetupEyes.button(s, "Back").performClick()
        Mockup.idle()
        assertTrue(texts(s).toString(), sees(s, "Which Wi-Fi is yours?"))
        assertEquals("", letters.text.toString())
    }

    /** Not longer than it's needed: once the panel is online, and when the screen goes, there's none left anywhere on it. */
    @Test fun thePasswordGoesOnceItWorkedAndWithTheScreen() {
        for (end in listOf({ change { copy(wifi = online.copy(ssid = "Harbour"), installer = InstallerWifi("Harbour", InstallerWifi.Phase.CONNECTED, via = Via.PANEL), step = SetupFlow.SIGNIN, done = setOf(SetupFlow.WIFI)) } }, { s.hide() })) {
            show()
            tap(s, "Harbour")
            type("harbour-lights")
            val letters = field
            tap(s, "Join")
            at(InstallerWifi.Phase.CONNECTING)
            assertEquals("kept while it joins", "harbour-lights", letters.text.toString())
            end()
            assertEquals("", letters.text.toString())
        }
    }

    @Test fun whoeverChoosesHasTheRadio() {
        show()
        assertEquals(0, choosing)
        tap(s, "Harbour")
        assertEquals(1, choosing)
    }

    @Test fun theListWantsScansOnlyWhileItsUp() {
        show()
        assertTrue(s.listsNetworks)
        tap(s, "Harbour")
        assertFalse("not under the keyboard", s.listsNetworks)
        s.back()
        at(InstallerWifi.Phase.CONNECTING)
        assertFalse("nor while it joins", s.listsNetworks)
        change { copy(installer = null, step = SetupFlow.SIGNIN, done = setOf(SetupFlow.WIFI), wifi = online) }
        assertFalse(s.listsNetworks)
        val on = SetupHotspot.View.On(HotspotNetwork("Example-Setup", "abcdefghjkmn"), 60_000, asked = true)
        show(spot = HotspotStep.card(on, HotspotPermission.Step.Ready, null))
        assertFalse("the radio is the panel's own Wi-Fi", s.listsNetworks)
    }

    @Test fun thePhoneIsOneTapAwayAndItsPermissionIsExplainedFirst() {
        show()
        tap(s, "Use your phone instead")
        assertEquals(listOf(HotspotStep.Action.OPEN), asked)
        show(spot = HotspotStep.card(SetupHotspot.View.Off(null, null), HotspotPermission.Step.Explain("android.permission.NEARBY_WIFI_DEVICES", "why"), null))
        assertFalse("nobody asked yet", sees(s, "why"))
        tap(s, "Use your phone instead")
        assertEquals("nothing but the reason so far", 1, asked.size)
        assertTrue(sees(s, "why"))
        tap(s, "Allow")
        assertEquals(HotspotStep.Action.ALLOW, asked.last())
        tap(s, "Choose Wi-Fi here instead")
        assertTrue(sees(s, "Which Wi-Fi is yours?"))
    }

    @Test fun aCodeNobodyScannedSaysSoAndCanComeBack() {
        val shut = HotspotStep.card(SetupHotspot.View.Off(SetupHotspotPolicy.Stop.TIMED_OUT, null), HotspotPermission.Step.Ready, null)
        show(spot = shut)
        assertTrue(texts(s).toString(), sees(s, shut.status!!))
        tap(s, "Show the code again")
        assertEquals(listOf(HotspotStep.Action.OPEN), asked)
    }

    @Test fun aJoinFromElsewhereSaysWhereItCameFrom() {
        for ((via, says) in listOf(Via.COMPUTER to "Your computer sent it over.", Via.SETUP_PAGE to "Your phone sent it over.")) {
            show()
            at(InstallerWifi.Phase.CONNECTING, via = via)
            assertTrue(texts(s).toString(), sees(s, "Joining Harbour") && sees(s, says))
            at(InstallerWifi.Phase.FAILED, WifiProvisioner.WRONG_PASSWORD, via = via)
            assertTrue("the list, with the reason: ${texts(s)}", sees(s, "Which Wi-Fi is yours?") && texts(s).any { it.startsWith("Couldn't join Harbour. That password didn't work.") })
        }
    }

    @Test fun aLongJoinSaysHowLongItMayTake() {
        show()
        at(InstallerWifi.Phase.CONNECTING)
        ShadowSystemClock.advanceBy(Duration.ofMillis(SetupTimes.JOIN_LONG_MS))
        change { copy() }
        assertTrue(texts(s).toString(), sees(s, "This can take up to a minute."))
        at(InstallerWifi.Phase.CONNECTING, WifiProvisioner.APPROVE_SUGGESTION)
        assertTrue(texts(s).toString(), sees(s, "Android asks if that's OK. Pull down from the top and tap Allow."))
    }

    @Test fun anotherNetworkOnAPanelThatIsOnline() {
        show(wifi = online, done = setOf(SetupFlow.WIFI))
        assertTrue(texts(s).toString(), sees(s, "You're online") && sees(s, "Lighthouse"))
        tap(s, "Use another network")
        assertEquals("not Android's page", 0, settings)
        assertFalse("the panel is no access point while it's online", sees(s, "Use your phone instead"))
        tap(s, "Harbour")
        type("harbour-lights")
        tap(s, "Join")
        fails(WifiProvisioner.WRONG_PASSWORD, back = "Lighthouse")
        assertTrue(texts(s).toString(), texts(s).any { it.endsWith("You're still on Lighthouse.") })
        tap(s, "Join")
        at(InstallerWifi.Phase.CONNECTING)
        change { copy(installer = InstallerWifi("Harbour", InstallerWifi.Phase.CONNECTED, via = Via.PANEL), wifi = online.copy(ssid = "Harbour")) }
        assertTrue(texts(s).toString(), sees(s, "You're online") && sees(s, "Harbour"))
    }

    @Test fun elsewhereAndroidsOwnPageDoesItAsBefore() {
        show()
        change { copy(networks = null) }
        assertTrue(texts(s).toString(), can(s, "Choose a network"))
        tap(s, "Choose a network")
        assertEquals(1, settings)
    }

    @Test fun aPhoneThatAsksOverBluetoothDoesntInterruptTyping() {
        val asks = WifiStep.improv(ImprovFacts(running = true, advertising = true, clients = 1, state = ImprovState.AUTHORIZATION_REQUIRED))
        show()
        tap(s, "Harbour")
        type("harbour")
        change { copy(improv = asks) }
        assertEquals("harbour", field.text.toString())
        s.back()
        change { copy() }
        assertTrue(texts(s).toString(), sees(s, asks.title))
    }

    /** "More" is over everything: what's under it is out of reach for keys and TalkBack until it closes. */
    @Test fun moreCoversTheStepAndBackClosesIt() {
        show()
        tap(s, "More")
        val under = SetupEyes.views(s).filterIsInstance<TextView>().first { it.text.toString() == "Which Wi-Fi is yours?" }
        val hidden = { SetupEyes.up(under).any { it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS } }
        assertTrue(hidden())
        assertTrue(s.back())
        assertFalse(hidden())
        Mockup.idle()
        assertTrue("still on the list", sees(s, "Which Wi-Fi is yours?") && !sees(s, "Other ways to connect"))
    }

    @Test fun aScanWhileTheListIsUpKeepsTheKeysWhereTheyAre() {
        show()
        val row = SetupEyes.button(s, "Harbour Guest")
        assertTrue(row.requestFocusFromTouch())
        change { copy(networks = Networks(listOf(harbour.copy(rssi = -70), guest, office))) }
        assertTrue(SetupEyes.button(s, "Harbour Guest").isFocused)
    }
}
