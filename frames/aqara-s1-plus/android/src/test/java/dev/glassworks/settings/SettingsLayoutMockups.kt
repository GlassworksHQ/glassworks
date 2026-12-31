package dev.glassworks.settings

import android.app.Application
import android.content.pm.PackageManager
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.Tile
import dev.glassworks.manage.paneRow
import dev.glassworks.pane.Pane
import dev.glassworks.platform.AppBuild
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild
import dev.glassworks.s1.KioskApp
import dev.glassworks.KioskPrefs
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup

/**
 * The settings menu's layout (approved 2026-11-15) on both frames at their own size: the S1 at 1440x720
 * (960x480 dp) and a made-up Pixel Tablet at 1280x800 (1280x800 dp, mdpi so the shot is 1:1). The
 * Overview, the core's pages, a pane's page and the Off fold. Illustrative values only. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*SettingsLayoutMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsLayoutMockups {
    @get:Rule val lightInPlace = LightInPlace()
    private val S1DeviceApps = dev.glassworks.s1.frame.S1Device.AQARA_APPS.keys
    private val app = RuntimeEnvironment.getApplication()
    private val panes = PaneFixtures(app)

    @Before fun setUp() {
        Mockup.interFromSources()
        KioskPrefs(app).apply { urlSetting = "http://homeassistant.local:8123/lovelace/panel"; zoom = 1.25f; presenceRangeM = 1.8f; screenMode = "presence" }
    }

    @After fun shutdown() = panes.shutdown()

    /** The radio's mode as the root helper has it, for the S1's Device page. */
    private val props = object : dev.glassworks.radio.SysProps {
        override fun get(name: String) = when (name) {
            "persist.s1kiosk.radio_mode" -> "thread_router"
            "sys.s1kiosk.update.version" -> "1"
            else -> ""
        }
        override fun set(name: String, value: String) {}
    }

    private val volume = MenuFixture.volume()

    /** The menu on [frame] with [running] panes, [off] turned off, on its Overview. */
    private fun menu(frame: Frame, frameName: String, running: List<Pane>, off: Set<String>, memory: String): KioskSettingsOverlay {
        val radio = radioDefinition(app, FixedReadout(null, running = true))
        val defs = KioskApp.runtime(frame, build = AppBuild("1.0.0", 10000, debug = false)).paneDefinitions(app).map { if (it.id == "radio" && frame is AqaraS1Plus) radio else it }
        defs.forEach { d -> d.switch?.on = d.id !in off }
        val byId = running.associateBy { it.id }
        fun model(): KioskSettingsOverlay.Model {
            val device = if (frame is AqaraS1Plus) dev.glassworks.s1.frame.S1Device(dev.glassworks.s1.frame.AqaraCloud(run = {
                if (it == listOf("getprop", dev.glassworks.s1.frame.AqaraCloud.BLOCK_STATUS)) "on: 4 uids local only, names blocked" else "stopped"
            }), props, reader = { it.run() },
                // #139's boot writer, half way (illustrative)
                record = { dev.glassworks.s1.frame.BootWriter.Record("checking", 1_800_000_000, "patching a copy of boot") })
                .section(app, frame.frameRelease) { byId[it] }
                else frame.deviceSection(app) { byId[it] }
            val m = MenuFixture.model(app, radio, volume = volume, status = "screen on · presence near · voice=idle", wifi = MenuFixture.network(), panes = defs, running = { byId[it] }, device = device)
                .copy(frame = frameName)
            m.sections.firstOrNull { it.id == "device" }?.let { lastDevice = it; lastFrame = frameName }
            return m
        }
        val f = ManageFixture()
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.reload = ::model
        o.overview = KioskSettingsOverlay.Overview({
            val m = model()
            f.status.copy(
                frame = frameName, version = "0.4.3",
                tiles = f.status.tiles.map { if (it.label == "Memory") Tile("Memory", memory, "Free 0.9 GB", null) else it },
                panes = m.sections.filter { it.id in m.panes }.map { paneRow(it.id, it) }, sections = m.sections,
            )
        }, f.actions)
        o.show(model())
        Mockup.idle()
        return o
    }

    @Test @Config(qualifiers = Mockup.PORTRAIT)
    fun portraitFit() = pagesFit()

    @Test @Config(qualifiers = Mockup.LANDSCAPE)
    fun landscapeFit() = pagesFit()

    private fun pagesFit() {
        val o = menu(AqaraS1Plus(), "S1 Plus", panes.all(), emptySet(), "1.1 of 2 GB")
        Mockup.assertFits("settings", o)
        val model = checkNotNull(o.reload).invoke()
        for (id in listOf(dev.glassworks.manage.SettingsNav.OVERVIEW) + model.sections.map { it.id }) {
            o.previewSection(id)
            Mockup.assertFits("settings-$id", o)
        }
        o.previewSection("screen")
        o.previewEdit("Idle timeout")
        Mockup.assertFits("idle-picker", o)
        o.back()
        o.previewSection("dashboard")
        o.previewEdit("Home Assistant")
        Mockup.assertFits("address-sheet", o)
    }

    /** Uplight (#4449): the first looks on each glass, all fine and with something to fix. Set -Ps1MockupDir to keep the pictures. */
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun uplightWide() = uplight("wide", 1440, 720)
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun uplightSquare() = uplight("square", 480, 480)
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun uplightUpright() = uplight("upright", 800, 1280)
    @Test @Config(qualifiers = "w320dp-h320dp-hdpi") fun uplightDense() = uplight("dense", 480, 480)

    private fun uplight(name: String, w: Int, h: Int) {
        for (bad in listOf(false, true)) {
            val o = menu(AqaraS1Plus(), "S1 Plus", panes.all(), setOf("diagnostics"), "1.1 of 2 GB")
            if (bad) o.overview = o.overview!!.let { v ->
                KioskSettingsOverlay.Overview({
                    v.status().let { s -> s.copy(sections = s.sections.map { if (it.id == "radio") on(it) else it }, panes = s.panes.map { if (it.id == "radio") it.copy(state = dev.glassworks.pane.PaneState(dev.glassworks.pane.PaneState.Kind.PROBLEM, "ZHA disconnected")) else it }) }
                }, v.actions)
            }
            o.refresh()
            val shot = "uplight-$name" + if (bad) "-problem" else ""
            Mockup.idle()
            Mockup.layout(o, w, h)
            if (Mockup.dir != null) Mockup.save(shot, o, w, h)
            if (w > 600 && !bad && Mockup.dir != null) {
                // Reached with a keyboard or a remote: the ring on the second card's switch.
                fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) }.flatMap(::all) }.orEmpty())
                val t = all(o).filterIsInstance<dev.glassworks.ui.Glass.Toggle>().filter { it.isShown }[1]
                t.requestFocusFromTouch()
                Mockup.save("$shot-focus", o, w, h)
                t.clearFocus()
            }
            if (w < 600 && bad && Mockup.dir != null) {
                // Keep exercising the long label even when the catalog uses a shorter one.
                val caption = dev.glassworks.i18n.Catalog("manage")("manage.overview.openSettings")
                val button = Mockup.label(o, caption)
                button.text = "Einstellungen öffnen"
                Mockup.layout(o, w, h)
                Mockup.save("$shot-long", o, w, h)
                button.text = caption
            }
            if (w < 600) {
                o.previewSection(dev.glassworks.manage.SettingsNav.OVERVIEW)
                Mockup.idle()
                Mockup.layout(o, w, h)
                if (Mockup.dir != null) Mockup.save("$shot-page", o, w, h)
            }
            if (Mockup.dir != null) Mockup.save("$shot-tall", o, w, h * 2)
        }
        // The pages under their lamps: numbers to set, a pane that's on, one that's off, one that can't run, and one with no lamp.
        val o = menu(AqaraS1Plus(), "S1 Plus", panes.all(), setOf("diagnostics"), "1.1 of 2 GB")
        for (id in listOf("screen", "sound", "assist", "diagnostics", "bluetooth-proxy", "about", CoreSettings.APPEARANCE, CoreSettings.NETWORK)) {
            o.previewSection(id)
            Mockup.idle()
            Mockup.layout(o, w, h)
            if (Mockup.dir != null) { Mockup.save("page-$name-$id", o, w, h); Mockup.save("page-$name-$id-tall", o, w, h * 2) }
        }
        // Another theme picked, with Home Assistant's own among them.
        KioskPrefs(app).apply { haColors = dev.glassworks.theme.Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xff111111.toInt()); overlayTheme = "dune/dark" }
        o.previewSection(CoreSettings.APPEARANCE)
        Mockup.idle()
        Mockup.layout(o, w, h)
        if (Mockup.dir != null) { Mockup.save("page-$name-appearance-dune", o, w, h); Mockup.save("page-$name-appearance-dune-tall", o, w, h * 2) }
        // The last in the row, at the page's other edge.
        KioskPrefs(app).apply {
            customTheme = dev.glassworks.theme.Themes.custom(dev.glassworks.theme.Themes.Palette(0xffe0608e.toInt(), 0xfff2b632.toInt(), 0xff0a0b0f.toInt()), dev.glassworks.theme.Themes.GLASSWORKS.light)
            overlayTheme = "custom/dark"
        }
        o.previewSection(CoreSettings.APPEARANCE)
        Mockup.idle()
        Mockup.layout(o, w, h)
        if (Mockup.dir != null) Mockup.save("page-$name-appearance-custom", o, w, h)
        KioskPrefs(app).apply { haColors = null; customTheme = null; overlayTheme = "glassworks/dark" }
        // And a pane that's on with something wrong: its lamp stands low.
        val fine = o.reload!!
        o.reload = { fine().let { m -> m.copy(sections = m.sections.map { if (it.id == "radio") on(it) { dev.glassworks.pane.PaneState(dev.glassworks.pane.PaneState.Kind.PROBLEM, "ZHA disconnected") } else it }) } }
        o.refresh()
        o.previewSection("radio")
        Mockup.idle()
        Mockup.layout(o, w, h)
        if (Mockup.dir != null) Mockup.save("page-$name-problem", o, w, h)
        // The panel off its network: the lamp is out.
        o.reload = { fine().let { m -> m.copy(sections = m.sections.map { if (it.id == CoreSettings.NETWORK) dev.glassworks.pane.SettingsSection(it.id, it.title, MenuFixture.network(connected = false)) else it }) } }
        o.refresh()
        o.previewSection(CoreSettings.NETWORK)
        Mockup.idle()
        Mockup.layout(o, w, h)
        if (Mockup.dir != null) Mockup.save("page-$name-offline", o, w, h)
        if (Mockup.dir == null) return
        // The sheets: options, a typed value and a question; then the PIN.
        val words = dev.glassworks.i18n.Catalog("settings")
        fun sheet(shot: String, id: String, open: () -> Unit) {
            o.previewSection(id); open(); Mockup.idle(); Mockup.layout(o, w, h)
            Mockup.save("sheet-$name-$shot", o, w, h)
            o.back(); Mockup.idle()
        }
        fun title(id: String, of: (dev.glassworks.pane.SettingsItem) -> String?) = fine().sections.first { it.id == id }.items.firstNotNullOf(of)
        sheet("options", "screen") { o.previewEdit(title("screen") { (it as? dev.glassworks.pane.SettingsItem.Duration)?.title }) }
        sheet("field", "dashboard") { o.previewEdit(title("dashboard") { (it as? dev.glassworks.pane.SettingsItem.Text)?.title }) }
        val lock = PinLock(app.getSharedPreferences("kiosk", android.content.Context.MODE_PRIVATE))
        // The update channel asks before Beta: the question takes the list's place.
        sheet("question", "device") {
            o.previewEdit(dev.glassworks.update.UpdateChannelRow.TITLE)
            all(o.previewSheet()!!).last { it.accessibilityClassName == android.widget.RadioButton::class.java.name }.performClick()
            all(o.previewSheet()!!).first { (it as? android.widget.TextView)?.text?.toString() == words("settings.edit.save") }.performClick()
        }
        fun type(digits: String) { for (d in digits) all(o.previewPad()!!).filterIsInstance<android.widget.TextView>().first { it.text.toString() == "$d" }.performClick() }
        fun pin(shot: String) { Mockup.idle(); Mockup.layout(o, w, h); Mockup.save("pin-uplight-$name-$shot", o, w, h) }
        lock.set("2580")
        o.hide(); Mockup.idle()
        o.lock = lock
        o.reload = fine
        o.show(fine())
        pin("empty")
        type("1234"); pin("four")
        type("5678"); pin("eight")
        fun enter() {
            all(o.previewPad()!!).first { it.contentDescription == words("settings.nav.done") }.performClick()
            val until = System.currentTimeMillis() + 10_000
            // The panel's clock runs with it: a long wait here would be over before its picture.
            do { org.robolectric.shadows.ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(5) } while (all(o).any { it.isShown && (it as? android.widget.TextView)?.text?.toString() == words("settings.pin.checking") } && System.currentTimeMillis() < until)
        }
        enter(); pin("wrong")
        repeat(PinLock.FREE_TRIES - 1) { type("1111"); enter() }
        pin("wait")
        lock.clear()
        o.hide(); Mockup.idle()
        o.show(fine())
    }

    private fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) }.flatMap(::all) }.orEmpty())

    /** [s] turned on: a pane that's off has no problem. */
    private fun on(s: dev.glassworks.pane.SettingsSection, status: () -> dev.glassworks.pane.PaneState? = s.status) = dev.glassworks.pane.SettingsSection(s.id, s.title, s.items, s.heading,
        dev.glassworks.pane.SettingsItem.Switch(s.title, "", { true }) { _, done -> done(null) }, status, s.unavailable, s.source, s.covers)

    private var lastDevice: dev.glassworks.pane.SettingsSection? = null
    private var lastFrame = ""

    /** The same Device page on the Manage page (#269), as HTML to render beside the panel's. */
    private fun manageDevice(name: String) {
        val device = lastDevice ?: return
        val f = ManageFixture()
        f.statusFn = { f.status.copy(frame = lastFrame, sections = listOf(device)) }
        val b = f.Browser().also { it.signInWithHa() }
        java.io.File(Mockup.dir!!, "$name-manage.html").writeBytes(b.get("/device").body)
    }

    /** #605: the Manage page's question before Beta, as HTML. */
    private fun manageAskBeta(name: String) {
        val device = lastDevice ?: return
        val f = ManageFixture()
        f.statusFn = { f.status.copy(frame = lastFrame, sections = listOf(device)) }
        val b = f.Browser().also { it.signInWithHa() }
        val form = mapOf("csrf" to b.csrf(), "section" to "device", "key" to dev.glassworks.update.UpdateChannelRow.TITLE, "value" to "beta")
        java.io.File(Mockup.dir!!, "$name-manage.html").writeBytes(b.post("/settings", form).body)
    }

    private fun shots(prefix: String, w: Int, h: Int, open: () -> KioskSettingsOverlay) {
        fun shot(name: String, id: String?, then: (KioskSettingsOverlay) -> Unit = {}) {
            val o = open()
            id?.let { o.previewSection(it) }
            then(o)
            Mockup.idle()
            Mockup.save("$prefix-$name", o, w, h)
        }
        shot("01-overview", null)
        // A narrow screen opens on the list (01); its Overview is a page like any other.
        if (w < h) shot("01b-overview-page", dev.glassworks.manage.SettingsNav.OVERVIEW)
        shot("02-dashboard", "dashboard")
        shot("03-screen", "screen")
        shot("04-voice", "assist")
        shot("05-off-pane", "diagnostics")
        shot("06-about", "about")
        shot("07-edit-a-value", "dashboard") { it.previewEdit("Home Assistant") }
        shot("08-device", "device")
        manageDevice("$prefix-08-device")
        // #139: the Frame version row, last on a frame with releases of its own.
        if (lastDevice?.items?.any { it is dev.glassworks.pane.SettingsItem.Info && it.title() == "Frame version" } == true) {
            shot("08b-device-frame-version", "device") { Mockup.idle(); it.previewScrollTo(Mockup.label(it, "Frame version"), alignBottom = true) }
        }
        // #605: the Update channel row, its choices, and the row on Beta.
        val channel = dev.glassworks.update.UpdateChannelRow.TITLE
        shot("08c-device-update-channel", "device") { Mockup.idle(); it.previewScrollTo(Mockup.label(it, channel), alignBottom = true) }
        shot("08d-update-channel-pick", "device") { it.previewEdit(channel) }
        manageAskBeta("$prefix-08d-update-channel-ask-beta")
        KioskPrefs(app).updateChannel = dev.glassworks.update.UpdateChannel.BETA
        shot("08e-update-channel-beta", "device") { Mockup.idle(); it.previewScrollTo(Mockup.label(it, channel), alignBottom = true) }
        manageDevice("$prefix-08e-update-channel-beta")
        KioskPrefs(app).updateChannel = dev.glassworks.update.UpdateChannel.STABLE
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun s1() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        // Aqara's apps as debloat.sh leaves them: all but the launcher turned off.
        for (pkg in S1DeviceApps) {
            shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply { packageName = pkg; applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = pkg } })
            if (pkg != "com.aqara.inhome.launcher") app.packageManager.setApplicationEnabledSetting(pkg, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, 0)
        }
        shots("layout-s1", Mockup.W, Mockup.H) {
            menu(AqaraS1Plus(), "S1 Plus", listOf(panes.voice(), panes.music(), panes.radio(), panes.wallBase(), panes.timeZone()), setOf("diagnostics"), "1.1 of 2 GB")
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tablet() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        aPixelTablet()
        shots("layout-tablet", 1280, 800) {
            menu(GenericAndroid(app), "Pixel Tablet", listOf(panes.voice(), panes.music(), panes.timeZone()), setOf("diagnostics"), "2.4 of 8 GB")
        }
    }

    /** Its Device page below Android 12: updates install without a tap only as device owner or as a system app (#198). */
    @Test
    @Config(sdk = [30], qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tabletOnAndroid11() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        aPixelTablet()
        val o = menu(GenericAndroid(app), "Pixel Tablet", listOf(panes.voice()), setOf("diagnostics"), "2.4 of 8 GB")
        o.previewSection("device")
        Mockup.idle()
        Mockup.save("layout-tablet-android11-08-device", o, 1280, 800)
        manageDevice("layout-tablet-android11-08-device")
    }

    /** The lululemon Mirror's Device page, portrait: its frame version from before Kiln's stamp (#139). */
    @Test
    @Config(qualifiers = "w480dp-h960dp-port-hdpi")
    fun mirror() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        app.applicationInfo.targetSdkVersion = 35
        val o = menu(dev.glassworks.s1.frame.TestFrames.mirror(app), "lululemon Studio Mirror", listOf(panes.voice()), setOf("diagnostics"), "1.1 of 2 GB")
        o.previewSection("device")
        Mockup.idle()
        Mockup.save("layout-mirror-08-device", o, Mockup.H, Mockup.W)
        manageDevice("layout-mirror-08-device")
    }

    /**
     * A phone (the generic app on a made-up Pixel 8), 360x640 dp at xhdpi, the smallest common phone: portrait, the way a phone
     * is held, and on its side.
     */
    @Test
    @Config(qualifiers = "w360dp-h640dp-port-xhdpi")
    fun phonePortrait() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        app.applicationInfo.targetSdkVersion = 35
        shots("layout-phone", 720, 1280) {
            menu(dev.glassworks.s1.frame.TestFrames.phone(app), "Pixel 8", listOf(panes.voice(), panes.music(), panes.timeZone()), setOf("diagnostics"), "3.1 of 8 GB")
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun phoneLandscape() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        app.applicationInfo.targetSdkVersion = 35
        shots("layout-phone-land", 1280, 720) {
            menu(dev.glassworks.s1.frame.TestFrames.phone(app), "Pixel 8", listOf(panes.voice(), panes.music(), panes.timeZone()), setOf("diagnostics"), "3.1 of 8 GB")
        }
    }

    private fun aPixelTablet() {
        app.applicationInfo.targetSdkVersion = 35 // the app's; Robolectric's bare Application says 23
        ShadowBuild.setManufacturer("Google")
        ShadowBuild.setModel("Pixel Tablet")
        for (f in listOf(PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_AUDIO_OUTPUT, PackageManager.FEATURE_BLUETOOTH_LE, PackageManager.FEATURE_CAMERA_ANY)) {
            shadowOf(app.packageManager).setSystemFeature(f, true)
        }
    }

    @Test
    @Config(qualifiers = "w500dp-h889dp-port-hdpi")
    fun nsPanelPortrait() {
        assumeTrue(Mockup.dir != null)
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        KioskPrefs(app).apply {
            urlSetting = KioskPrefs.AUTO
            setHaUrl("http://192.0.2.100:8123", "mdns")
            zoom = 0f
        }
        o.show(MenuFixture.model(app, radioDefinition(app, FixedReadout(null, running = true))).copy(frame = "SONOFF NSPanel Pro 120"))
        Mockup.idle()
        o.previewSection("dashboard")
        Mockup.idle()
        Mockup.save("dashboard", o, 750, 1334)
        o.previewSection(CoreSettings.SECURITY)
        o.previewRestart()
        Mockup.idle()
        Mockup.save("restart", o, 750, 1334)
    }
}
