package dev.glassworks.setup

import org.robolectric.RuntimeEnvironment
import dev.glassworks.frame.Frame
import dev.glassworks.s1.frame.TestFrames
import android.app.Application
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.platform.HotspotNetwork
import dev.glassworks.setup.HotspotPermission
import dev.glassworks.setup.HotspotStep
import dev.glassworks.setup.SetupHotspot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import dev.glassworks.ui.Mockup

/**
 * The setup hotspot on the setup screen's Wi-Fi step (#197): while it is on, the card shows its join QR code and
 * Close it; while it is off, one button offers it. A screen without touch shows the QR code and takes no tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SetupHotspotScreenTest {
    private val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)
    private val net = HotspotNetwork("Example-Setup", "abcdefghjkmn")
    private val on = HotspotStep.card(SetupHotspot.View.On(net, 14 * 60_000L, asked = true), HotspotPermission.Step.Ready, "http://192.0.2.1:8099/setup")
    private val offer = HotspotStep.card(SetupHotspot.View.Off(null, null), HotspotPermission.Step.Ready, null)

    private fun mirror() = TestFrames.mirror(RuntimeEnvironment.getApplication())

    private fun screen(card: HotspotStep.Card?, frame: Frame = TestFrames.s1(), installer: InstallerWifi? = null): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, frame)
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(SetupOverlay.Model(step = SetupFlow.WIFI, done = emptySet(), wifi = offline, haUrl = null, haSource = "",
            panelIp = null, signedIn = false, hotspot = card, installer = installer, networks = Networks(listOf(WifiNetwork("Harbour", -40, true, "WPA2")))))
        Mockup.idle()
        Mockup.layout(s)
        return s
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun qrShown(s: View) = views(s).any { it is ImageView && it.isShown && it.drawable is BitmapDrawable }
    private fun texts(s: View) = views(s).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun button(s: View, label: String) = SetupEyes.button(s, label)

    @Test fun whileOnTheCardShowsTheJoinQrCodeAndCloseIt() {
        val s = screen(on)
        val asked = mutableListOf<HotspotStep.Action>()
        s.onHotspotAction = { asked += it }
        assertTrue(qrShown(s))
        assertTrue(texts(s).toString(), "Scan with your phone" in texts(s))
        button(s, "Choose Wi-Fi here instead").performClick()
        assertEquals(listOf(HotspotStep.Action.STOP), asked)
    }

    private val starting = HotspotStep.card(SetupHotspot.View.Starting, HotspotPermission.Step.Ready, null)

    @Test fun startingFillsTheCardAtOnceWithTheSpinnerThenTheQrCode() {
        val s = screen(starting)
        val asked = mutableListOf<HotspotStep.Action>()
        s.onHotspotAction = { asked += it }
        assertTrue(texts(s).toString(), "One moment" in texts(s))
        assertTrue("the spinner's line", starting.waiting!! in texts(s))
        assertTrue("no Set up from a phone, no Bluetooth tile", texts(s).none { it == "Use your phone instead" || it == "Allow" })
        assertTrue("no QR code yet", !qrShown(s))
        button(s, "Choose Wi-Fi here instead").performClick()
        assertEquals(listOf(HotspotStep.Action.STOP), asked)
        s.render(s.model!!.copy(hotspot = on))
        Mockup.idle()
        Mockup.layout(s)
        assertTrue(qrShown(s))
        assertTrue(texts(s).toString(), starting.waiting!! !in texts(s) && "One moment" !in texts(s))
    }

    @Test fun withoutTouchStartingShowsTheSpinnerToo() {
        val s = screen(starting, mirror())
        assertTrue(texts(s).toString(), "One moment" in texts(s) && starting.waiting!! in texts(s))
    }

    @Test fun aFailedAskSaysWhyInTheSameCardAndTryAgainAsksAgain() {
        val failed = HotspotStep.card(SetupHotspot.View.Off(dev.glassworks.setup.SetupHotspotPolicy.Stop.FAILED, dev.glassworks.platform.HotspotFailure.TETHERING_ON),
            HotspotPermission.Step.Ready, null, asked = true)
        val s = screen(failed)
        val asked = mutableListOf<HotspotStep.Action>()
        s.onHotspotAction = { asked += it }
        assertTrue(texts(s).toString(), "That didn't work" in texts(s) && dev.glassworks.platform.HotspotFailure.TETHERING_ON.text in texts(s))
        button(s, "Try again").performClick()
        assertEquals(listOf(HotspotStep.Action.RETRY), asked)
        s.render(s.model!!.copy(hotspot = starting))
        Mockup.idle()
        assertTrue("the reason goes once it starts again", dev.glassworks.platform.HotspotFailure.TETHERING_ON.text !in texts(s))
    }

    @Test fun onceAPhoneIsOnItTheQrCodeIsTheSetupPage() {
        val url = "http://192.0.2.1:8099/setup"
        val s = screen(on)
        val join = (views(s).first { it is ImageView && it.isShown && it.drawable is BitmapDrawable } as ImageView).drawable as BitmapDrawable
        s.render(s.model!!.copy(hotspot = HotspotStep.card(SetupHotspot.View.On(net, 14 * 60_000L, asked = true, phone = true), HotspotPermission.Step.Ready, url)))
        Mockup.idle()
        Mockup.layout(s)
        val page = (views(s).first { it is ImageView && it.isShown && it.drawable is BitmapDrawable } as ImageView).drawable as BitmapDrawable
        assertTrue("a new QR code", !join.bitmap.sameAs(page.bitmap))
        assertTrue(texts(s).toString(), "Your phone is connected" in texts(s) && texts(s).any { url in it })
    }

    private val wifiOff = HotspotStep.card(SetupHotspot.View.Off(null, dev.glassworks.platform.HotspotFailure.WIFI_OFF), HotspotPermission.Step.Ready, null)

    @Test fun wifiOffSaysWhyAndTurnOnWifiOpensTheSettings() {
        val s = screen(wifiOff)
        val asked = mutableListOf<HotspotStep.Action>()
        s.onHotspotAction = { asked += it }
        assertTrue(texts(s).toString(), "Wi-Fi is off" in texts(s))
        assertTrue("no QR code", !qrShown(s))
        button(s, "Turn on Wi-Fi").performClick()
        assertEquals(listOf(HotspotStep.Action.WIFI_SETTINGS), asked)
    }

    @Test fun wifiOffWithoutTouchSaysWhyAndTakesNoTap() {
        val s = screen(wifiOff, mirror())
        assertTrue(texts(s).toString(), dev.glassworks.platform.HotspotFailure.WIFI_OFF.text in texts(s))
        assertTrue(views(s).none { it.isShown && it is TextView && it.text.toString() == "Turn on Wi-Fi" })
    }

    /** Android's own page chooses the network there: the panel's Wi-Fi goes off for it all the same ([MainActivity]). */
    @Test fun withoutAListOfItsOwnChoosingHereOpensAndroids() {
        val s = screen(on)
        var opened = 0
        s.onChooseNetwork = { opened++ }
        s.render(s.model!!.copy(networks = null))
        button(s, "Choose Wi-Fi here instead").performClick()
        assertEquals(1, opened)
    }

    /** What nobody can do anything about is under More, not on the screen. */
    @Test fun aReasonNobodyCanFixIsUnderMore() {
        val no = dev.glassworks.platform.HotspotFailure.NO_CHANNEL
        val s = screen(HotspotStep.card(SetupHotspot.View.Off(SetupHotspotPolicy.Stop.FAILED, no), HotspotPermission.Step.Ready, null, asked = true))
        assertTrue(texts(s).toString(), "That didn't work" in texts(s) && no.text !in texts(s))
        SetupEyes.tap(s, "More")
        assertTrue(texts(s).toString(), no.text in texts(s))
    }

    @Test fun whileOffOneButtonOffersIt() {
        val s = screen(offer)
        val asked = mutableListOf<HotspotStep.Action>()
        s.onHotspotAction = { asked += it }
        assertTrue("no QR code until it is on", !qrShown(s))
        button(s, "Use your phone instead").performClick()
        assertEquals(listOf(HotspotStep.Action.OPEN), asked)
    }

    @Test fun withoutTouchItShowsTheQrCodeAndTakesNoTap() {
        val s = screen(on, mirror())
        assertTrue(qrShown(s))
        assertTrue("Scan with your phone" in texts(s))
        assertTrue("nothing takes a tap", views(s).none { it.isShown && it.hasOnClickListeners() && it is TextView && it.text.toString() == "Choose Wi-Fi here instead" })
    }

    @Test fun withoutAHotspotTheWifiStepIsAsBefore() {
        val s = screen(null)
        assertTrue(texts(s).none { it == "Use your phone instead" || it == "Scan with your phone" })
    }
}
