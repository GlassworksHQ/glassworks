package dev.glassworks.s1

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.auth.StoredAuth
import dev.glassworks.s1.base.BaseBackend
import dev.glassworks.s1.base.BaseLayout
import dev.glassworks.s1.base.UartBaseLink
import dev.glassworks.s1.base.WallBase
import dev.glassworks.speaker.PrefsSsStore
import dev.glassworks.sendspin.SsPairingRecord
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerOverlay
import dev.glassworks.glassworks

/**
 * Pins every SharedPreferences file and key the app reads or writes, with its type and the default
 * the code passes when the key is absent. Panels update in place, so a moved key or file loses a
 * setting on every panel that has it.
 *
 * It runs every accessor of the prefs classes against a context that records each call to
 * SharedPreferences: every getter, every simple setter, and the calls listed in [exerciseComposite].
 * Reflection finds them, starting at [roots] and following every getter that returns a `*Prefs` or
 * `*Store` object, so a new property or a new per-pane prefs class is pinned without touching this
 * test. A public method with arguments that is neither a setter nor listed fails
 * [everyAccessorIsExercised]. The record is compared with `prefs.golden.txt`: one line per key,
 * `file|key|type|default`.
 *
 * When a key, file, type or default changes on purpose, regenerate the file and commit it with the
 * change: `./gradlew :kiosk:testDebugUnitTest --tests '*PrefsPinTest*' -Ps1RegenGolden=true`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PrefsPinTest {

    @Test fun keysMatchGolden() {
        val actual = record { ctx -> exerciseAll(ctx) }.describe()
        if (System.getProperty("s1.regenGolden") == "true") {
            goldenFile().writeText(actual)
            return
        }
        val golden = javaClass.getResourceAsStream("/$GOLDEN")?.bufferedReader()?.readText()
        assertNotNull("$GOLDEN missing; regenerate it (see the class KDoc)", golden)
        assertEquals(golden, actual)
    }

    @Test fun everyAccessorIsExercised() {
        val app = RuntimeEnvironment.getApplication()
        val unhandled = prefsObjects(app).flatMap { obj ->
            publicMethods(obj).filter { it.parameterCount > 0 && setterType(it) == null }
                .map { "${obj.javaClass.name}.${it.name}" }
                .filter { name -> COMPOSITE.none { name.endsWith(it) } }
        }
        assertTrue("not pinned by PrefsPinTest; call them in exerciseComposite: $unhandled", unhandled.isEmpty())
    }

    /** The prefs classes the app builds from a context. */
    private fun roots(ctx: Context): List<Any> = listOf(KioskPrefs(ctx), PanePrefs(ctx), PrefsSsStore(ctx), dev.glassworks.setup.SetupPrefs(ctx))

    /** [roots] and every prefs or store object reachable from them through getters. */
    private fun prefsObjects(ctx: Context): List<Any> {
        val found = java.util.IdentityHashMap<Any, Unit>()
        fun visit(obj: Any) {
            if (found.put(obj, Unit) != null) return
            for (m in publicMethods(obj)) {
                if (m.parameterCount != 0 || !isPrefsClass(m.returnType)) continue
                m.invoke(obj)?.let(::visit)
            }
        }
        roots(ctx).forEach(::visit)
        return found.keys.toList()
    }

    private fun isPrefsClass(c: Class<*>) = c.simpleName.endsWith("Prefs") || c.simpleName.endsWith("Store")

    private fun exerciseAll(ctx: Context) {
        for (obj in prefsObjects(ctx)) exerciseBeans(obj)
        exerciseComposite(ctx)
        exerciseViews(ctx)
    }

    /** Every method without arguments (getters and the like), then every setter with a sample value, then the first again. */
    private fun exerciseBeans(obj: Any) {
        val methods = publicMethods(obj)
        val getters = methods.filter { it.parameterCount == 0 && !isPrefsClass(it.returnType) }
        getters.forEach { it.invoke(obj) }
        for (m in methods) {
            val type = setterType(m) ?: continue
            m.invoke(obj, SAMPLES.getValue(type))
        }
        getters.forEach { it.invoke(obj) }
    }

    private fun exerciseComposite(ctx: Context) {
        val kiosk = KioskPrefs(ctx)
        val panes = PanePrefs(ctx)
        kiosk.setHaUrl("http://192.0.2.10:8123", "manual")
        kiosk.updateChannel = dev.glassworks.update.UpdateChannel.BETA // #605
        panes.voice.setWakeWords("okay_nabu", "hey_jarvis") // both words in one edit (#5422)
        panes.voice.replyAfter = dev.glassworks.assist.AfterQuestion.LENGTH // #5544
        kiosk.screenRotation = dev.glassworks.screen.ScreenRotation.PORTRAIT // #1420
        for (pick in listOf("glassworks/dark", dev.glassworks.theme.Themes.HA_PICK)) kiosk.overlayTheme = pick // the variant before Home Assistant's theme is kept
        kiosk.overlayDark
        kiosk.saverViewAt = dev.glassworks.screen.SaverView.At.TOP
        kiosk.saverViewWidth = dev.glassworks.screen.SaverView.Width.LARGE
        kiosk.shownHost("http://192.0.2.10:8123/")
        kiosk.route("http://homeassistant.local:8123/") // a sign-in's exchange, routed as the dashboard is
        kiosk.baseOf("http://homeassistant.local:8123/") // a new Home Assistant address, looked at before a PIN moves to it
        kiosk.wouldUse("http://192.0.2.66:8123") // another Home Assistant, before the panel offers it
        kiosk.mayOffer("http://192.0.2.66:8123")
        kiosk.shownHome("http://192.0.2.10:8123/")
        // Whose the panel is: another address whose home nobody knows, both answers, and a dashboard picked there.
        val left = dev.glassworks.discovery.LeftHome("http://192.0.2.10:8123", "Pin home", "pin-id")
        kiosk.apiEncryption = true
        for (another in listOf(false, true)) {
            kiosk.setUrlSetting("http://192.0.2.66:8123") { kiosk.leave(left, it) }
            kiosk.leftHomeToAsk()
            kiosk.answerLeftHome(another)
            kiosk.apiEncryption = true
        }
        kiosk.setUrlSetting("auto", kiosk::settle)
        kiosk.setUrlSetting("auto", kiosk::endPlace)
        kiosk.pickDashboard("http://192.0.2.10:8123/pin-board")
        kiosk.mayOffer("http://192.0.2.66:8123")
        kiosk.urlSetting = "auto"
        kiosk.auth = StoredAuth("http://192.0.2.10:8123", "http://192.0.2.20/", "pin-token")
        kiosk.auth
        kiosk.heardNameInHome("Pin panel", "http://192.0.2.10:8123") // what Home Assistant calls the panel (#5463)
        kiosk.nameInHome
        kiosk.carryOverRefreshToken("pin-token") // a switch's hand-over (#584): the same file and keys as the sign-in
        kiosk.storeAuth(null, retire = false, ending = kiosk.auth) // signed out, and Home Assistant hasn't heard of it
        exerciseSignOut(ctx)
        kiosk.noiseKeyStore.save(ByteArray(32))
        kiosk.noiseKeyStore.save(null)
        kiosk.carryOverApiKey(ByteArray(32) { 1 })
        kiosk.carryOverApiKey(ByteArray(32) { 1 })
        kiosk.markSetupUpAtRestart(true) // the setup screen across the app's own restart (#621's Mirror run)
        kiosk.takeSetupUpAtRestart()
        dev.glassworks.welcome.WelcomeSeen.run { seen(ctx); due(ctx) { false } } // #1878
        dev.glassworks.welcome.GlassTry.failed(ctx)
        // The end of setup across the restart it needs (#1878): the light the stack had, taken once.
        dev.glassworks.setup.SetupPrefs(ctx).run { extrasOutcome = "[]"; refusedPermissions = setOf("made.up"); closedPermissions = setOf("made.up"); laterPermissions = mapOf("made.up" to 1L); markOpening(dev.glassworks.ui.SetupLight.BRAND, 1); takeOpening() }
        kiosk.clockSeenAt = 1_700_000_000_000L // the clock when Home Assistant last answered, for the offline screen's time
        // VitroSentinel: Vitro turned off after crashes at start, its record, and the one-time notice
        kiosk.turnVitroOffAfterCrashes("ClassCastException in WeatherCardView.showMetric", 1_700_000_000_000L)
        kiosk.turnVitroOffAfterLateCrashes("ClassCastException in WeatherCardView.showMetric", 1_700_000_000_000L)
        kiosk.vitroTurnedOff
        kiosk.takeVitroOffNotice()
        // its boot marker: a start begun, drawn, then settled with a strike count
        kiosk.beginVitroStart(KioskPrefs.VitroStart(1, "count:7", 4_000, 1_000L, 1_700_000_000_000L))
        kiosk.markVitroStartDrawn()
        kiosk.recordVitroStrikes(1)
        kiosk.recordVitroStrikes(0)
        // Glassworks Pocket (#1878) keeps its own Vitro setting. PocketMode alone sets the mode, so it's written here.
        val mode = ctx.getSharedPreferences("kiosk", Context.MODE_PRIVATE)
        mode.edit().putBoolean("pocket", true).commit()
        kiosk.vitroEnabled = !kiosk.vitroEnabled
        mode.edit().putBoolean("pocket", false).commit()
        kiosk.checkCornerHint(setUpBefore = true) // the settings corner's hint, once per install (GlassworksRuntime)
        PanePrefs.PANE_FILES.keys.forEach(panes::paneFile)
        kiosk.remoteDebugging(BuildConfig.DEBUG) // the default the runtime passes (GlassworksRuntime.build)
        // #691: a custom theme's palettes, saved and cleared
        kiosk.customTheme = dev.glassworks.theme.Themes.custom(dev.glassworks.theme.Themes.GLASSWORKS.dark, dev.glassworks.theme.Themes.GLASSWORKS.light)
        kiosk.customTheme = null
        kiosk.haDark = true
        kiosk.haDark = null
        kiosk.haAccentChosen = true
        kiosk.haAccentChosen = null
        kiosk.setHaColors(dev.glassworks.theme.Themes.GLASSWORKS.dark, true)
        kiosk.setHaColors(null, null)
        panes.camera.use = dev.glassworks.camera.CameraUse.PRESENCE_AND_SNAPSHOTS
        panes.camera.signIn = "pin-user" to "pin-pass"
        panes.camera.signIn = null
        val relayNames = dev.glassworks.pane.RelayNames({ panes.paneFile("wall-base") }, {}, key = "base_relay_name_") // as WallBasePane makes it
        for (ch in 1..3) { // the wall base's relays, named and back to their numbers
            relayNames[ch] = "pin relay"
            relayNames[ch]
            relayNames[ch] = ""
        }
        // A listener reads no key and writes none.
        panes.camera.onPrivacyChanged {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> }
        kiosk.registerListener(listener)
        kiosk.unregisterListener(listener)

        val ss = PrefsSsStore(ctx)
        ss.putRecord(SsPairingRecord("pin-server", ByteArray(32), 1L), emptySet())
        ss.touchRecord("pin-server", 2L)
        ss.removeRecord("pin-server")
        kiosk.resetSettings(left)
    }

    /**
     * A deliberate sign-out gives the home another browser context (#4803). Once: the next one would name its key after this
     * one's random id. The copy of the page's storage goes on a thread of its own, at any time, so it isn't recorded.
     */
    private fun exerciseSignOut(ctx: Context) {
        val app = RuntimeEnvironment.getApplication()
        KioskPrefs(object : ContextWrapper(ctx) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                (if (name == "ha_page_storage") app else ctx).getSharedPreferences(name, mode)
        }).storeAuth(null, retire = true)
    }

    /** Prefs that live in a view or a driver rather than in a prefs class. */
    private fun exerciseViews(ctx: Context) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        TimerOverlay(Recorder.wrap(activity, ctx))

        // The wall base reads its energy counter when the UART link starts: the real port (blocked
        // here, so it is never opened) and the emulator's separate counter.
        for (transport in listOf(UartBaseLink.SERIAL_PATH, "tcp:127.0.0.1:1")) {
            val base = WallBase(ctx, BaseLayout.NONE, NoBase, WallBase.Config(BaseBackend.UART, transport) { "pin test" })
            base.start()
            base.stop()
        }
    }

    private object NoBase : WallBase.Listener {
        override fun onStates() {}
        override fun onLayout(layout: BaseLayout) {}
        override fun onButton(channel: Int, type: String) {}
    }

    /** By name: Java gives them in any order it likes, another one on another day, and what one of them leaves decides which keys the next comes by. */
    private fun publicMethods(obj: Any): List<Method> =
        obj.javaClass.methods.filter { it.declaringClass != Any::class.java && !it.isSynthetic && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .sortedBy(Method::toGenericString)
            .onEach { it.isAccessible = true }

    private fun setterType(m: Method): Class<*>? =
        m.parameterTypes.singleOrNull()?.takeIf { m.name.startsWith("set") && it in SAMPLES }

    private fun record(block: (Context) -> Unit): Recorder {
        val rec = Recorder(RuntimeEnvironment.getApplication())
        block(rec)
        return rec
    }

    /** A context whose SharedPreferences note every key read or written. */
    private class Recorder(base: Context) : ContextWrapper(base) {
        class Entry(val types: MutableSet<String> = sortedSetOf(), val defaults: MutableSet<String> = sortedSetOf())

        private val log = HashMap<Pair<String, String>, Entry>()

        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            proxy(name, super.getSharedPreferences(name, mode))

        private fun note(file: String, key: String?, type: String?, default: Any?, read: Boolean) {
            val e = log.getOrPut(file to (key ?: "<null>")) { Entry() }
            type?.let { e.types += it }
            if (read && type != null) e.defaults += render(file, key, default)
        }

        private fun proxy(file: String, real: SharedPreferences): SharedPreferences =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, m, args ->
                val a = args ?: emptyArray()
                when {
                    m.name == "edit" -> return@newProxyInstance editor(file, real.edit())
                    m.name == "contains" -> note(file, a[0] as String?, null, null, read = true)
                    m.name.startsWith("get") && m.name != "getAll" -> note(file, a[0] as String?, m.name.removePrefix("get"), a[1], read = true)
                }
                m.invoke(real, *a)
            } as SharedPreferences

        private fun editor(file: String, real: SharedPreferences.Editor): SharedPreferences.Editor {
            lateinit var self: SharedPreferences.Editor
            self = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { _, m, args ->
                val a = args ?: emptyArray()
                when {
                    m.name == "remove" -> note(file, a[0] as String?, null, null, read = false)
                    m.name.startsWith("put") -> note(file, a[0] as String?, m.name.removePrefix("put"), null, read = false)
                }
                val r = m.invoke(real, *a)
                if (r === real) self else r
            } as SharedPreferences.Editor
            return self
        }

        fun describe(): String = buildString {
            appendLine("# file|key|type|default (see PrefsPinTest)")
            for ((k, e) in log.entries.sortedWith(compareBy({ it.key.first }, { it.key.second }))) appendLine("${k.first}|${k.second}|${e.types.joinToString(",").ifEmpty { "-" }}|${e.defaults.joinToString(",").ifEmpty { "-" }}")
        }

        companion object {
            /** [view] supplies the theme a view needs; the prefs calls go to [rec]. */
            fun wrap(view: Context, rec: Context): Context = object : ContextWrapper(view) {
                override fun getSharedPreferences(name: String, mode: Int) = rec.getSharedPreferences(name, mode)
            }

            /** The remote-debugging default is the build type, so the debug and release runs share one golden. */
            fun render(file: String, key: String?, default: Any?): String = when {
                file == "kiosk" && key == "remote_debug" -> {
                    check(default == BuildConfig.DEBUG) { "remote_debug default is no longer BuildConfig.DEBUG" }
                    "BuildConfig.DEBUG"
                }
                default is String -> "\"$default\""
                else -> default.toString()
            }
        }
    }

    private fun goldenFile(): File = RepoFiles.inModule("src/test/resources/$GOLDEN")

    private companion object {
        const val GOLDEN = "prefs.golden.txt"

        val SAMPLES: Map<Class<*>, Any> = mapOf(
            java.lang.Boolean.TYPE to true, Integer.TYPE to 7, java.lang.Float.TYPE to 0.5f, String::class.java to "pin",
        )

        /** Methods with arguments that [exerciseComposite] calls by hand, by class suffix and name. */
        val COMPOSITE = setOf(
            "KioskPrefs.setHaUrl", "KioskPrefs.setUpdateChannel", "KioskPrefs.setScreenRotation", "KioskPrefs.setSaverViewAt", "KioskPrefs.setSaverViewWidth", "KioskPrefs.shownHost", "KioskPrefs.route", "KioskPrefs.baseOf", "KioskPrefs.wouldUse", "KioskPrefs.mayOffer", "KioskPrefs.shownHome", "KioskPrefs.setUrlSetting", "KioskPrefs.leave", "KioskPrefs.leftHomeToAsk", "KioskPrefs.answerLeftHome", "KioskPrefs.settle", "KioskPrefs.endPlace", "KioskPrefs.pickDashboard", "KioskPrefs.resetSettings", "KioskPrefs.heardNameInHome", "KioskPrefs.setAuth", "KioskPrefs.storeAuth", "KioskPrefs.remoteDebugging", "PanePrefs.paneFile", "KioskPrefs.registerListener", "KioskPrefs.unregisterListener",
            ".save", "PrefsSsStore.putRecord", "PrefsSsStore.touchRecord", "PrefsSsStore.removeRecord",
            "CameraPrefs.setUse", "CameraPrefs.setSignIn", "CameraPrefs.onPrivacyChanged", "KioskPrefs.carryOverRefreshToken", "KioskPrefs.carryOverApiKey", "KioskPrefs.markSetupUpAtRestart", "SetupPrefs.markOpening", "SetupPrefs.setRefusedPermissions", "SetupPrefs.setClosedPermissions", "SetupPrefs.setLaterPermissions",
            "KioskPrefs.checkCornerHint", "KioskPrefs.setClockSeenAt",
            "VoicePrefs.setWakeWords", "VoicePrefs.setReplyAfter",
            "KioskPrefs.setCustomTheme",
            "KioskPrefs.setHaDark",
            "KioskPrefs.setHaColors",
            "KioskPrefs.setHaAccentChosen",
            "KioskPrefs.turnVitroOffAfterCrashes",
            "KioskPrefs.turnVitroOffAfterLateCrashes",
            "KioskPrefs.beginVitroStart",
            "KioskPrefs.recordVitroStrikes",
        )
    }
}
