package dev.glassworks.setup

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.frame.AqaraS1Plus
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * A preview of setup (`--ez show_setup true --es setup_step <id>`) on a panel that's in use changes nothing: every step is
 * opened, everything on it that takes a tap is tapped, and then everything that shows, and the app's saved settings are
 * the same after as before. Nor does it open anything of Android's, ask for a permission or load a page.
 *
 * Two buttons are left out, for they act outside the preview on purpose: "Choose a network" opens Android's Wi-Fi, and
 * "Sign in on this panel instead" closes the preview and opens Home Assistant's login page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class PreviewChangesNothingTest {
    private val base = "http://192.0.2.10:8123"
    private val outside = setOf("Choose a network", "Use another network", "Turn on Wi-Fi", "Sign in on this panel instead")

    private var shards: TestShards? = null

    /** On the S1: the app's runtime takes its frame from this when it's first used. */
    private fun onTheS1() = ShadowBuild.setHardware(AqaraS1Plus.HARDWARE)

    private fun online() {
        val cm = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    /** Every preferences file of the app with all that's in it, once what was being written is. */
    private fun saved(h: GeckoPinHarness): Map<String, Map<String, *>> {
        Class.forName("android.app.QueuedWork").getDeclaredMethod("waitToFinish").apply { isAccessible = true }.invoke(null)
        val dir = File(h.app.applicationInfo.dataDir, "shared_prefs")
        return dir.listFiles().orEmpty().filter { it.name.endsWith(".xml") }.map { it.name.removeSuffix(".xml") }.sorted()
            .associateWith { h.app.getSharedPreferences(it, Context.MODE_PRIVATE).all.toSortedMap() }
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun name(v: View) = views(v).filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.isNotBlank() }?.text?.toString()
        ?: v.contentDescription?.toString().orEmpty()

    private fun GeckoPinHarness.setup() = rootChildren().filterIsInstance<SetupOverlay>().single()

    private fun GeckoPinHarness.taps() = setup().let { s ->
        views(s).filter { it !== s && it.isShown && it.isEnabled && it.hasOnClickListeners() && name(it) !in outside && !name(it).startsWith("Preview") }.toList()
    }

    private fun GeckoPinHarness.preview(step: String?) {
        newIntent(Intent().putExtra("show_setup", step != null).apply { step?.let { putExtra("setup_step", it) } })
        advance(2_500)
    }

    /** Opens each step, taps each thing on it, then each thing that shows after that. Says what it tapped. */
    private fun walk(h: GeckoPinHarness): Map<String, Set<String>> {
        val app = h.app
        val panes = app.glassworks.panesStep(app).panes
        val steps = SetupFlow.ids(panes.isNotEmpty(), panes.flatMap { p -> p.steps.map { it.id } }, app.glassworks.deviceSetupSteps(app).map { it.id }.filter { it != ShardsStep.ID || shards != null })
        h.advance(5_000)
        val before = saved(h)
        val events = h.events.size
        val started = shadowOf(h.activity).run { generateSequence { nextStartedActivity }.count(); lastRequestedPermission }
        val tapped = LinkedHashMap<String, MutableSet<String>>()
        for (step in steps) {
            h.preview(step)
            assertEquals("$step is on screen", step, h.setup().model?.step)
            assertEquals(true, h.setup().model?.preview)
            val on = tapped.getOrPut(step) { LinkedHashSet() }
            for (i in h.taps().indices) {
                h.preview(null)
                h.preview(step)
                val first = h.taps().getOrNull(i) ?: continue
                on += name(first)
                views(h.setup()).filterIsInstance<EditText>().filter { it.isShown }.forEach { it.setText("homeassistant.local") }
                first.performClick()
                h.advance(1_000)
                // What shows now, once each, as long as the preview is up.
                val seen = HashSet<String>()
                repeat(12) {
                    if (!h.setup().isShowing) return@repeat
                    val next = h.taps().firstOrNull { seen.add(name(it)) } ?: return@repeat
                    on += name(next)
                    views(h.setup()).filterIsInstance<EditText>().filter { it.isShown }.forEach { it.setText("homeassistant.local") }
                    next.performClick()
                    h.advance(1_000)
                }
                assertEquals("$step, after \"${name(first)}\" and $seen: a saved setting changed", before, saved(h))
            }
        }
        h.preview(null)
        h.advance(5_000)
        assertEquals("a saved setting changed", before, saved(h))
        shards?.let {
            assertTrue("the shards' tiles were tapped: $tapped", tapped.getValue(ShardsStep.ID).containsAll(listOf("Photos", "Intercom", "Continue")))
            assertEquals("nothing is downloaded", emptyList<String>(), it.installs.map { i -> i.first })
            assertEquals("nor picked for later", emptyList<String>(), it.offers.map { o -> o.id }.filter { id -> it.shards.picked(id) || it.shards.picked(id, preview = true) })
        }
        assertNull("something of Android's was opened", shadowOf(h.activity).nextStartedActivity)
        assertEquals("a permission was asked for", started, shadowOf(h.activity).lastRequestedPermission)
        assertEquals("a page was loaded", emptyList<String>(), h.events.drop(events).filter { ".load " in it })
        return tapped
    }

    /** A panel in use: signed in, added, every step answered. This is what the previews on a real panel run on. */
    @Test fun onAPanelInUse() = GeckoPinHarness(prefs = { onTheS1(); shards = TestShards(RuntimeEnvironment.getApplication()).put(); online(); it.urlSetting = "$base/lovelace/0"; it.haSeen = true }).use { h ->
        h.signIn(base)
        h.advance(2_500)
        assertTrue("set up: no setup of its own", h.rootChildren().none { it is SetupOverlay })
        val tapped = walk(h)
        for (step in listOf("wifi", "signin", "ha", "panes", "radio", "extras", "silent_updates", "dashboard", "done")) assertTrue("$step was walked: ${tapped.keys}", step in tapped)
        assertTrue("the panes were tapped: $tapped", "Voice" in tapped.getValue("panes") && "Continue" in tapped.getValue("panes"))
        assertTrue("the radio's tiles were tapped: $tapped", tapped.getValue("radio").containsAll(listOf("Connect new devices here", "Not now", "Continue")))
        assertTrue("the setup screen is gone after", !h.setup().isShowing)
        assertEquals("still signed in", base, KioskPrefs(h.app).auth?.haBase)
    }

    /** A tablet has steps of its own that ask Android for things: in a preview they ask for nothing. */
    @Test fun onATabletInUse() = GeckoPinHarness(prefs = { online(); it.urlSetting = "$base/lovelace/0"; it.haSeen = true }).use { h ->
        h.signIn(base)
        h.advance(2_500)
        val tapped = walk(h)
        assertTrue("$tapped", tapped.getValue(ThisDeviceStep.ID).containsAll(listOf(ThisDeviceStep.HOME, ThisDeviceStep.SCREEN, "Continue")))
    }

    /** A new one, where the steps ask rather than say they're done. */
    @Test fun onANewPanel() = GeckoPinHarness(prefs = { onTheS1(); shards = TestShards(RuntimeEnvironment.getApplication()).put(); online() }).use { h ->
        val tapped = walk(h)
        assertTrue("an address was sent: $tapped", "Connect" in tapped.getValue("signin"))
        assertEquals("and not taken", null, KioskPrefs(h.app).haBase)
    }
}
