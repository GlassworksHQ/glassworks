/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.camera

import android.app.Application
import android.content.Context
import android.view.View
import dev.glassworks.pane.AsksAndroid
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.paneSections
import dev.glassworks.platform.PermissionAnswer
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The camera's setup card and step, and its page's controls, on a panel with a camera (#117). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CameraSetupTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val file get() = app.getSharedPreferences("camera-setup-test", Context.MODE_PRIVATE)

    @After fun tearDown() { file.edit().clear().commit() }

    private class Card : SetupCard {
        var status: Pair<String?, SetupCard.Tone>? = null
        var primaryText = ""; var primary: (() -> Unit)? = null; var secondary: (() -> Unit)? = null
        override fun title(text: String) {}
        override fun body(text: String?) {}
        override fun status(text: String?, tone: SetupCard.Tone) { status = text to tone }
        override fun qr(url: String?) {}
        var content: View? = null
        override fun content(view: View?) { content = view }
        fun pick(i: Int) = (content as android.view.ViewGroup).getChildAt(i).performClick()
        override fun primary(text: String, enabled: Boolean, onClick: () -> Unit) { primaryText = text; primary = onClick }
        override fun secondary(text: String?, onClick: () -> Unit) { secondary = if (text == null) null else onClick }
        override fun tightButtons() {}
    }

    private inner class Rig(var allowed: Boolean = false) {
        val def = CameraDefinition(file, granted = { allowed }, pickers = CameraUsePickers { CameraUseCards(it) })
        var next = 0
        fun host(preview: Boolean = false) = object : SetupHost {
            override val preview = preview
            override fun redraw() {}
            override fun next() { this@Rig.next++ }
        }
    }

    @Test fun aPanelWithACameraHasACardAndAStepTheS1HasNeither() {
        val r = Rig()
        assertEquals("Camera", r.def.setupChoice?.title)
        assertEquals(listOf("camera"), r.def.setupSteps.map { it.id })
        // The S1 has no camera: the app wraps the camera in CantRun (#23), which offers no card and no step.
        val s1 = dev.glassworks.pane.CantRun.unless(CameraDefinition(file), dev.glassworks.s1.frame.AqaraS1Plus().provides)
        assertNull(s1.setupChoice)
        assertTrue(s1.setupSteps.isEmpty())
    }

    @Test fun theStepIsDoneOncePickedAndAllowedOrWhenTheCameraIsOff() {
        val r = Rig()
        val step = r.def.setupSteps.single()
        assertTrue("the card is off by default: nothing to ask", step.done())
        r.def.switch.on = true
        assertFalse(step.done())
        r.def.prefs.use = CameraUse.PRESENCE
        assertFalse("not allowed yet", step.done())
        r.allowed = true
        assertTrue(step.done())
    }

    /** The lululemon Mirror (Input.NONE): nobody can pick a use or answer Android there, so setup never waits on it. */
    @Test fun onAScreenWithoutTouchTheStepNeverWaits() {
        val def = CameraDefinition(file, granted = { false }, touch = { false })
        val step = def.setupSteps.single()
        def.switch.on = true
        assertFalse("no use picked", def.prefs.useChosen)
        assertTrue("on, not picked, not allowed: still done", step.done())
        assertEquals("the use stays the safe one", CameraUse.PRESENCE, def.prefs.use)
        assertFalse("with touch it waits", CameraDefinition(file, granted = { false }, touch = { true }).setupSteps.single().done())
    }

    @Test fun allowAsksAndKeepsTheUseThenARefusalOffersToTurnItOff() {
        val r = Rig()
        r.def.switch.on = true
        val activity = asking()
        val screen = r.def.setupSteps.single().screen(activity, r.host())
        val card = Card()
        screen.bind(card, entered = true)
        assertEquals(CameraSetupStep.ALLOW, card.primaryText)
        assertNull(card.secondary)
        card.pick(1)
        card.primary!!()
        assertEquals("the picked use is kept", CameraUse.PRESENCE_AND_SNAPSHOTS, r.def.prefs.use)
        assertEquals(listOf(listOf(android.Manifest.permission.CAMERA)), activity.asked)
        screen.bind(card, entered = false)
        assertEquals("nothing's said behind Android's question", SetupCard.Tone.MUTED, card.status?.second)
        assertNull(card.secondary)
        activity.answer(PermissionAnswer.NO)
        screen.bind(card, entered = false)
        assertEquals(SetupCard.Tone.ROSE, card.status?.second)
        card.secondary!!()
        assertFalse("Turn the camera off", r.def.switch.on)
        assertEquals(1, r.next)
    }

    /** Back, or a tap beside the question: nobody said no, so nothing is red and the button asks again. */
    @Test fun closingAndroidsQuestionIsNotANo() {
        val r = Rig()
        r.def.switch.on = true
        val activity = asking()
        val screen = r.def.setupSteps.single().screen(activity, r.host())
        val card = Card()
        screen.bind(card, entered = true)
        repeat(3) { i ->
            card.primary!!()
            assertEquals(i + 1, activity.asked.size)
            activity.answer(PermissionAnswer.CLOSED)
            screen.bind(card, entered = false)
            assertEquals(CameraSetupStep.ALLOW, card.primaryText)
            assertEquals(SetupCard.Tone.MUTED, card.status?.second)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
        assertNotNull("there's a way on without it", card.secondary)
    }

    /** Android asks no more: its settings open, and only then. The next tap asks first, all the same. */
    @Test fun whereAndroidShowsNoQuestionItsSettingsOpen() {
        val r = Rig()
        r.def.switch.on = true
        val activity = asking()
        val screen = r.def.setupSteps.single().screen(activity, r.host())
        val card = Card()
        screen.bind(card, entered = true)
        card.primary!!()
        activity.answer(PermissionAnswer.NO)
        screen.bind(card, entered = false)
        assertEquals("after the first no Android asks once more", CameraSetupStep.ALLOW, card.primaryText)
        assertNull(shadowOf(activity).nextStartedActivity)
        repeat(2) {
            card.primary!!()
            assertNull("not before Android's answer", shadowOf(activity).nextStartedActivity)
            activity.answer(PermissionAnswer.NOT_SHOWN)
            val launched = shadowOf(activity).nextStartedActivity
            assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launched?.action)
            assertEquals("package:${activity.packageName}", launched?.dataString)
            screen.bind(card, entered = false)
            assertEquals(CameraSetupStep.OPEN_SETTINGS, card.primaryText)
            assertEquals(SetupCard.Tone.ROSE, card.status?.second)
        }
        // Set to ask every time there: the question comes, and it's allowed.
        card.primary!!()
        r.allowed = true
        activity.answer(null)
        screen.bind(card, entered = false)
        assertEquals("Continue", card.primaryText)
    }

    private fun asking() = org.robolectric.Robolectric.buildActivity(Asking::class.java).setup().get()

    /** The panel's activity, as far as a step asks it. */
    class Asking : android.app.Activity(), AsksAndroid {
        val asked = ArrayList<List<String>>()
        private var done: ((PermissionAnswer?) -> Unit)? = null
        override fun askAndroid(permissions: List<String>, done: (PermissionAnswer?) -> Unit) { asked += permissions; this.done = done }
        fun answer(why: PermissionAnswer?) = done!!(why)
    }

    @Test fun onceAllowedItContinues() {
        val r = Rig(allowed = true)
        r.def.switch.on = true
        val screen = r.def.setupSteps.single().screen(app, r.host())
        val card = Card()
        screen.bind(card, entered = true)
        assertEquals("Continue", card.primaryText)
        card.primary!!()
        assertTrue(r.def.prefs.useChosen)
        assertEquals(1, r.next)
    }

    @Test fun aPreviewChangesNothing() {
        val r = Rig()
        r.def.switch.on = true
        val activity = Mockup.activity()
        val screen = r.def.setupSteps.single().screen(activity, r.host(preview = true))
        val card = Card()
        screen.bind(card, entered = true)
        card.pick(1)
        card.primary!!()
        screen.bind(card, entered = false)
        assertFalse(r.def.prefs.useChosen)
        assertEquals("preview keeps Allow instead of switching to Open settings", CameraSetupStep.ALLOW, card.primaryText)
        assertNull("Android isn't asked", shadowOf(activity).lastRequestedPermission)
    }

    @Test fun thePageRefusesTheStreamInPresenceOnly() {
        val r = Rig(allowed = true)
        r.def.switch.on = true
        val page = paneSections(listOf(r.def)).single()
        assertEquals("the core lists every entity: the page covers none", emptySet<String>(), page.covers)
        val stream = page.items.filterIsInstance<SettingsItem.Group>().single { it.title == "ONVIF stream" }.items
            .filterIsInstance<SettingsItem.Switch>().single()
        var why: String? = "unset"
        stream.save(true) { why = it }
        assertEquals(CameraPage.NEEDS_CAMERA, why)
        assertFalse(r.def.prefs.onvif)
        r.def.prefs.use = CameraUse.PRESENCE_AND_SNAPSHOTS
        stream.save(true) { why = it }
        assertNull(why)
        assertTrue(r.def.prefs.onvif)
        assertNotNull(page.items.filterIsInstance<SettingsItem.Native>().singleOrNull { it.key == CameraDefinition.USE_KEY })
    }

    @Test fun withoutCardsTheUseIsAList() {
        val def = CameraDefinition(file)
        def.switch.on = true
        val use = paneSections(listOf(def)).single().items.filterIsInstance<SettingsItem.Choice>().single()
        use.save(CameraUse.PRESENCE_AND_SNAPSHOTS.name) {}
        assertEquals(CameraUse.PRESENCE_AND_SNAPSHOTS, def.prefs.use)
    }

    @Test fun aPreviewsTurnTheCameraOffChangesNothing() {
        val r = Rig()
        r.def.switch.on = true
        val activity = Mockup.activity()
        val screen = r.def.setupSteps.single().screen(activity, r.host(preview = true))
        val card = Card()
        screen.bind(card, entered = true)
        card.primary!!() // Allow: a preview walks on to the refusal without asking Android
        screen.bind(card, entered = false)
        assertNull(shadowOf(activity).lastRequestedPermission)
        card.secondary!!()
        assertTrue("the pane stays on", r.def.switch.on)
        assertEquals(1, r.next)
    }

    @Test fun presenceOnlyClearsTheStreamAndSnapshotsDoesntBringItBack() {
        val r = Rig(allowed = true)
        r.def.prefs.use = CameraUse.PRESENCE_AND_SNAPSHOTS
        r.def.prefs.onvif = true
        r.def.prefs.use = CameraUse.PRESENCE
        assertFalse(r.def.prefs.onvif)
        r.def.prefs.use = CameraUse.PRESENCE_AND_SNAPSHOTS
        assertFalse("the ports open only with a tap", r.def.prefs.onvif)
    }

    @Test fun underPrivacyTheStreamIsRefusedForPrivacy() {
        val r = Rig(allowed = true)
        r.def.switch.on = true
        r.def.prefs.use = CameraUse.PRESENCE_AND_SNAPSHOTS
        r.def.prefs.privacy = true
        val stream = paneSections(listOf(r.def)).single().items.filterIsInstance<SettingsItem.Group>().single { it.title == "ONVIF stream" }.items
            .filterIsInstance<SettingsItem.Switch>().single()
        assertEquals(CameraPage.PRIVACY_ON, stream.detail)
        var why: String? = null
        stream.save(true) { why = it }
        assertEquals(CameraPage.PRIVACY_ON, why)
        assertFalse(r.def.prefs.onvif)
    }

    @Test fun theSignInShowsTheUsernameAndNeverThePassword() {
        val r = Rig(allowed = true)
        r.def.switch.on = true
        val section = paneSections(listOf(r.def)).single()
        val signIn = section.items.filterIsInstance<SettingsItem.Group>().single { it.title == "ONVIF stream" }.items
            .filterIsInstance<SettingsItem.SignIn>().single()
        assertFalse(signIn.isSet())
        assertEquals(CameraPage.SIGN_IN_NOT_SET, signIn.shown(false))
        assertEquals("the sheet starts with the usual user name", "glassworks", signIn.user())
        r.def.prefs.signIn = "glassworks" to "made-up-pass-1234"
        assertTrue(signIn.isSet())
        assertTrue(signIn.shown(true).startsWith("glassworks"))
        assertFalse(signIn.shown(true).contains("made-up-pass-1234"))
        val read = SettingsItem.SignIn::class.java.methods.filter { it.parameterCount == 0 && it.returnType == Function0::class.java }
        assertTrue(read.size >= 2)
        for (m in read) assertFalse("${m.name} never gives it", ((m.invoke(signIn) as () -> Any?)()).toString().contains("made-up-pass-1234"))
        // Editable, through the shared checks (#242): a new one saves, Clear removes it.
        var answer: String? = "none"
        dev.glassworks.pane.SettingsChange.signIn(signIn, "viewer", "made-up-new-5678") { answer = it }
        assertEquals(null, answer)
        assertEquals("viewer" to "made-up-new-5678", r.def.prefs.signIn)
        dev.glassworks.pane.SettingsChange.signIn(signIn, "viewer2", "") { answer = it }
        assertEquals("an empty password keeps the stored one", "viewer2" to "made-up-new-5678", r.def.prefs.signIn)
        // Cleared elsewhere (Home Assistant, the other surface) between opening the sheet and Save: nothing to keep.
        r.def.prefs.signIn = null
        signIn.save("viewer2" to null) { answer = it }
        assertEquals(dev.glassworks.pane.SettingsChange.TYPE_PASSWORD, answer)
        assertEquals("never a sign-in with an empty password", null, r.def.prefs.signIn)
        r.def.prefs.signIn = "viewer2" to "made-up-new-5678"
        dev.glassworks.pane.SettingsChange.clear(signIn) { answer = it }
        assertEquals(null, r.def.prefs.signIn)
        r.def.prefs.signIn = "glassworks" to "made-up-pass-1234"

        // The Manage page draws the same item, and shows the user name, never the password.
        val page = dev.glassworks.manage.ManagePages().section(
            dev.glassworks.manage.ManageFixture().status, dev.glassworks.manage.ManagePages.Viewer("someone", "csrf"),
            "/camera", "Camera", null, section,
        )
        assertTrue(page.contains("glassworks"))
        assertFalse("never on the Manage page", page.contains("made-up-pass-1234"))
    }

    @Test fun theAddressIsReadOncePerPage() {
        var asked = 0
        val readout = object : CameraReadout {
            override fun reading() = CameraReading(CameraUse.PRESENCE, false, false, false, true, null, true, true, 1L, false, null, true, emptyList())
            override fun address(): StreamAddress { asked++; return StreamAddress("192.0.2.41", 8554, 8000) }
        }
        val pane = object : dev.glassworks.pane.Pane, CameraReadout by readout { override val id = "camera" }
        val r = Rig(allowed = true)
        r.def.switch.on = true
        val items = paneSections(listOf(r.def)) { pane }.single().items.filterIsInstance<SettingsItem.Group>().single { it.title == "ONVIF stream" }.items
            .filterIsInstance<SettingsItem.Info>()
        repeat(3) { items.forEach { it.detail() } }
        assertEquals(1, asked)
        assertTrue(items.single { it.title() == "Stream" }.detail().startsWith("rtsp://192.0.2.41:8554/live"))
    }
}
