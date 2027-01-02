/* SPDX-License-Identifier: MIT */

package dev.glassworks.shards

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.i18n.Language
import dev.glassworks.shard.Claim
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.PanelVolume
import dev.glassworks.shard.SecretStore
import dev.glassworks.shard.SettingsHost
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.Words
import dev.glassworks.shard.format.ShardWords
import dev.glassworks.shard.intercom.CallAction
import dev.glassworks.shard.intercom.CallVolume
import dev.glassworks.shard.intercom.CallPicture
import dev.glassworks.shard.intercom.CallVideo
import dev.glassworks.shard.intercom.CameraButton
import dev.glassworks.shard.intercom.OverlayCallScreen
import dev.glassworks.shard.intercom.Pairing
import dev.glassworks.shard.intercom.PairingCards
import dev.glassworks.shard.intercom.SelfView
import dev.glassworks.KioskPrefs
import dev.glassworks.testing.FreshFrames
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Uplight
import org.junit.Rule
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * The intercom's call card (#940): the shard's own OverlayCallScreen in Core's overlay frame (ShardOverlays), with the
 * shard's words, at the S1's 1440x720 and at phone width. Incoming, in a call, and muted; then, for calls between
 * panels (#2289), a call that couldn't reach the other panel and the two pairing cards. Callers and panels are fictional.
 * Core's frame is internal, so this runs in Core's tests with the shard's sources added, only when asked:
 *   ./gradlew :glassworks-core:testDebugUnitTest -PintercomMockups --tests '*IntercomMockups*' -Ps1MockupDir=<dir> [-Ps1MockupLang=de]
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IntercomMockups {
    @get:Rule val frames = FreshFrames()
    private val app get() = RuntimeEnvironment.getApplication()
    private val dir: String? = System.getProperty("s1.mockupDir")
    private val lang = System.getProperty("s1.mockupLang")?.takeIf { it.isNotBlank() } ?: "en"
    private val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shards/intercom").isDirectory }

    private val bakeOn = Uplight.bakeOn
    private val pictureFactory = Uplight.picture

    @Before fun setUp() {
        Uplight.bakeOn = { it.run() }
        if (pictureFactory(1, 1, byteArrayOf(-1, 0, 0, -1)).getPixel(0, 0) == Color.BLUE) {
            Uplight.picture = { w, h, rgba ->
                for (i in rgba.indices step 4) {
                    val r = rgba[i]; rgba[i] = rgba[i + 2]; rgba[i + 2] = r
                }
                pictureFactory(w, h, rgba)
            }
        }
        val font = File(repo, "core/src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
        Language.setProfile(lang)
    }

    @After fun reset() {
        Uplight.bakeOn = bakeOn
        Uplight.picture = pictureFactory
        Language.reset()
    }

    /** A dark layer standing in for the dashboard, with Core's overlays on it and one shard's host. */
    private inner class Panel {
        val layer = FrameLayout(app).apply { setBackgroundColor(Color.rgb(0x1B, 0x1F, 0x24)) }
        val overlays = ShardOverlays().apply { attach(layer, { false }, {}) }
        val host = overlays.Host("intercom", "Intercom") { it() }
        var commands = 0
        private val cards = dev.glassworks.shard.intercom.IntercomCards({ host })
        val screen = OverlayCallScreen(Context(host), cards, { commands++ }, { error("no calls in a mock-up") }, CallVolume(Level, apply = {}), {})
        val pairing = PairingCards(Context(host), cards) {}
    }

    /** The panel's volume in the mock-ups: 60%. */
    private object Level : PanelVolume {
        override val level = 0.6f
        override fun set(level: Float) {}
        override fun stepUp() {}
        override fun stepDown() {}
    }

    private val words: Words by lazy {
        val catalogs = File(repo, "shards/intercom/src/main/shard/words").listFiles { f -> f.name.endsWith(".json") }!!
            .associate { f -> f.name.removeSuffix(".json") to ShardWords.parse(f.name.removeSuffix(".json"), f.readText()) }
        ShardCatalog("intercom", catalogs)
    }

    /** Only what the call card uses: its words, the context, and the overlays. */
    private inner class Context(private val host: OverlayHost) : ShardContext {
        override val apiVersion = 1
        override val id = "intercom"
        override val appContext: android.content.Context get() = app
        override val prefs: SharedPreferences get() = app.getSharedPreferences("intercom-mockup", 0)
        override val files: File get() = app.filesDir
        override val secrets: SecretStore get() = error("unused")
        override val assets: dev.glassworks.shard.ShardAssets get() = error("unused")
        override val words: Words get() = this@IntercomMockups.words
        override val device: DeviceIdentity get() = error("unused")
        override val speaker: Claim get() = error("unused")
        override val microphone: Claim get() = error("unused")
        override val camera: dev.glassworks.shard.ShardCamera get() = error("unused")
        override val overlays: OverlayHost get() = host
        override val fullScreen: dev.glassworks.shard.FullScreenHost get() = error("unused")
        override val mediaPlayers: dev.glassworks.shard.MediaPlayers get() = error("unused")
        override val volume: PanelVolume get() = Level
        override val panel: dev.glassworks.shard.PanelControls get() = NoPanel
        override val peers: dev.glassworks.shard.PeerDirectory = NoPeers("intercom-peer/")
        override val settings: SettingsHost get() = error("unused")
        override val status: dev.glassworks.shard.ShardStatus = object : dev.glassworks.shard.ShardStatus {
            override fun show(text: String, state: dev.glassworks.shard.ShardStatus.State) {}
            override fun clear() {}
        }
        override val diagnostics: dev.glassworks.shard.ShardDiagnostics = object : dev.glassworks.shard.ShardDiagnostics {
            override fun publish(snapshot: dev.glassworks.shard.ShardDiagnostics.Snapshot) {}
            override fun clear() {}
        }
        override val screensaver: dev.glassworks.shard.ScreensaverHost get() = error("unused")
        override val theme: dev.glassworks.shard.ShardTheme get() = PanelShardTheme(app)
        override fun entitiesChanged() {}
        override fun publishStates() {}
        override fun sendEvent(entity: EventEntity, type: String) {}
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))

    private fun save(name: String, v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val out = File(dir!!).apply { mkdirs() }
        val language = if (name.startsWith("stage-1440-")) "de" else lang
        File(out, "$name-$language.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun states(width: String, w: Int, h: Int) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        val p = Panel()
        p.screen.incoming("Front door", camera = false)
        idle()
        save("intercom-incoming-$width", p.layer, w, h)
        p.screen.inCall("Front door", android.os.SystemClock.elapsedRealtime() - 42_000, muted = false)
        idle()
        save("intercom-in-call-$width", p.layer, w, h)
        p.screen.inCall("Front door", android.os.SystemClock.elapsedRealtime() - 42_000, muted = true)
        idle()
        save("intercom-muted-$width", p.layer, w, h)
        p.screen.calling("Kitchen", camera = false)
        idle()
        p.screen.failed("Kitchen", words("intercom.panel.unreachable", "name" to "Kitchen", "port" to 5060))
        idle()
        save("intercom-unreachable-$width", p.layer, w, h)
        // That card goes by itself after a few seconds.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        p.pairing.confirmThere("Kitchen", "482915")
        idle()
        save("intercom-pair-adder-$width", p.layer, w, h)
        p.pairing.askHere("Hallway", "482915")
        idle()
        save("intercom-pair-other-$width", p.layer, w, h)
        p.pairing.done("Hallway", Pairing.Outcome.PAIRED)
        idle()
        save("intercom-paired-$width", p.layer, w, h)
        p.screen.dismiss()
        idle()
        p.overlays.detach(p.layer)
    }

    private fun View.picture(): CallPicture? = when (this) {
        is CallPicture -> this
        is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).picture() }
        else -> null
    }

    private fun View.findText(label: String): TextView? = when (this) {
        is TextView -> takeIf { text.toString() == label }
        is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).findText(label) }
        else -> null
    }

    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi")
    fun callButton() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        val p = Panel()
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        activity.get().setContentView(p.layer)
        var presses = 0
        val label = words("intercom.action.default")
        val action = CallAction(CallAction.Config(label), android.os.SystemClock::elapsedRealtime) { presses++ }
        fun tap(text: String) = checkNotNull(p.layer.findText(text)) { text }.performClick()
        fun shot(name: String) {
            idle()
            save("intercom-action-$name", p.layer, 1024, 600)
        }
        p.screen.incoming("8001", camera = false)
        shot("before")
        check(p.layer.findText(label) == null)
        p.screen.incoming("8001", camera = false, action)
        shot("incoming")
        tap(label)
        check(presses == 1)
        val stream = CallVideo {}
        val start = android.os.SystemClock.elapsedRealtime() - 42_000
        p.screen.inCall("8001", start, false, stream, action = action)
        idle()
        check(p.layer.findText(label) == null)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        val picture = checkNotNull(p.layer.picture())
        picture.removeViewAt(0)
        picture.addView(ImageView(app).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(BitmapFactory.decodeFile(File(repo, "tools/showcase/photos/front-garden.jpg").path))
        }, 0, FrameLayout.LayoutParams(-1, -1))
        shot("video")
        val button = checkNotNull(p.layer.findText(label))
        button.performClick()
        button.performClick()
        shot("requested")
        check(presses == 2 && p.layer.picture() === picture && picture.height > 0)
        check(!button.isEnabled)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        check(button.isEnabled && button.text == label)
        p.screen.dismiss()
        idle()
        p.overlays.detach(p.layer)
        activity.pause().stop().destroy()
    }

    private fun calls(w: Int, h: Int) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        val p = Panel()
        val start = android.os.SystemClock.elapsedRealtime() - 42_000
        p.screen.inCall("Front door", start, muted = false)
        idle()
        check(p.layer.picture() == null)
        save("intercom-audio-$w", p.layer, w, h)

        val stream = CallVideo {}
        p.screen.inCall("Front door", start, muted = false, video = stream)
        idle()
        val picture = checkNotNull(p.layer.picture())
        val texture = picture.getChildAt(0) as TextureView
        p.screen.inCall("Front door", start, muted = true, video = stream)
        idle()
        check(p.layer.picture()?.getChildAt(0) === texture)
        p.screen.inCall("Front door", start, muted = false, video = stream)
        idle()
        // Robolectric has no MediaCodec output. Substitute only the pixels inside the real video area.
        picture.removeView(texture)
        picture.addView(ImageView(app).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(BitmapFactory.decodeFile(File(repo, "tools/showcase/photos/front-garden.jpg").path))
        }, -1, -1)
        save("intercom-video-$w", p.layer, w, h)
        check(picture.width > 0 && picture.height > 0 && picture.width <= w)
        p.screen.dismiss()
        idle()
        twoWay(p, start, w, h)
        p.screen.inCall("8001", start, muted = false, video = stream,
            action = CallAction(CallAction.Config(words("intercom.action.default")), android.os.SystemClock::elapsedRealtime) {})
        idle()
        save("intercom-button-$w", p.layer, w, h)
        check(checkNotNull(p.layer.picture()).height > 0)
        idle()
        p.overlays.detach(p.layer)
    }

    /** With this panel's camera: what the cards say before the call, both pictures, only its own, and it off. */
    private fun twoWay(p: Panel, start: Long, w: Int, h: Int) {
        p.screen.incoming("Kitchen", camera = true)
        idle()
        save("intercom-incoming-camera-$w", p.layer, w, h)
        p.screen.dismiss()
        idle()
        val stream = CallVideo {}
        p.screen.inCall("Kitchen", start, muted = false, video = stream, camera = CameraButton(on = true))
        idle()
        val picture = checkNotNull(p.layer.picture())
        val texture = picture.getChildAt(0)
        p.screen.selfView(photo("driveway.jpg", 320, 180))
        idle()
        check(p.layer.picture() === picture && picture.getChildAt(0) === texture)
        picture.removeView(texture)
        picture.addView(ImageView(app).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(BitmapFactory.decodeFile(File(repo, "tools/showcase/photos/front-garden.jpg").path))
        }, 0, FrameLayout.LayoutParams(-1, -1))
        save("intercom-two-way-$w", p.layer, w, h)
        p.screen.inCall("Kitchen", start, muted = false, video = stream, camera = CameraButton(on = false))
        idle()
        check(p.layer.picture() === picture)
        save("intercom-two-way-off-$w", p.layer, w, h)
        p.screen.inCall("Kitchen", start, muted = false, video = null, camera = CameraButton(on = true))
        idle()
        p.screen.selfView(photo("driveway.jpg", 320, 180))
        idle()
        save("intercom-only-mine-$w", p.layer, w, h)
    }

    private fun photo(name: String, w: Int, h: Int): SelfView {
        val b = Bitmap.createScaledBitmap(BitmapFactory.decodeFile(File(repo, "tools/showcase/photos/$name").path), w, h, true)
        return SelfView(w, h, IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) })
    }

    private fun stage(w: Int, h: Int, palette: Themes.Palette, caller: String) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        KioskPrefs(app).haColors = palette
        val p = Panel()
        p.layer.setBackgroundColor(palette.ground)
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        activity.get().setContentView(p.layer)
        fun shot(state: String) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            save("stage-$w-$state", p.layer, w, h)
        }
        p.screen.incoming(caller, camera = false)
        shot("incoming")
        p.screen.incoming(caller, camera = true)
        shot("camera")
        val answer = checkNotNull(p.layer.findText(words("intercom.answer")))
        check(answer.isFocusable && answer.lineCount == 1 && answer.height > 0)
        val bounds = Rect(0, 0, answer.width, answer.height)
        p.layer.offsetDescendantRectToMyCoords(answer, bounds)
        check(Rect(0, 0, w, h).contains(bounds))
        val now = android.os.SystemClock.uptimeMillis()
        for (event in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val tap = MotionEvent.obtain(now, now, event, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            p.layer.dispatchTouchEvent(tap)
            tap.recycle()
        }
        idle()
        check(p.commands == 1)
        val start = android.os.SystemClock.elapsedRealtime() - 42_000
        p.screen.inCall(caller, start, muted = false)
        shot("audio")
        p.screen.inCall(caller, start, muted = false, video = CallVideo {}, camera = CameraButton(on = true))
        p.screen.selfView(photo("driveway.jpg", 320, 180))
        idle()
        val picture = checkNotNull(p.layer.picture())
        picture.removeViewAt(0)
        picture.addView(ImageView(app).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(BitmapFactory.decodeFile(File(repo, "tools/showcase/photos/front-garden.jpg").path))
        }, 0, FrameLayout.LayoutParams(-1, -1))
        shot("video")
        p.screen.dismiss()
        idle()
        p.overlays.detach(p.layer)
        activity.pause().stop().destroy()
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun stageWide() {
        Language.setProfile("de")
        stage(1440, 720, Themes.Palette(0xff03a9f4.toInt(), 0xff966cff.toInt(), 0xff13151a.toInt()), "Haustür")
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun stageSquare() = stage(480, 480, Themes.Palette(0xff03a9f4.toInt(), 0xff966cff.toInt(), 0xfffafafa.toInt()), "Front door")

    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    fun stagePortrait() = stage(800, 1280, Themes.Palette(0xff6af6cb.toInt(), 0xff628cff.toInt(), 0xff092626.toInt()), "Kitchen")

    @Test @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    fun call360() = calls(360, 800)

    @Test @Config(qualifiers = "w600dp-h960dp-port-mdpi")
    fun call600() = calls(600, 960)

    @Test @Config(qualifiers = "w900dp-h600dp-land-mdpi")
    fun call900() = calls(900, 600)

    @Test @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    fun call1280() = calls(1280, 720)

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun callS1() = calls(1440, 720)

    /** Android's largest text: a video call with a button for the door, sound alone, and pairing. */
    private fun large(w: Int, h: Int) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        RuntimeEnvironment.setFontScale(2f)
        KioskPrefs(app).haColors = Themes.Palette(0xff03a9f4.toInt(), 0xff966cff.toInt(), 0xff13151a.toInt())
        val p = Panel()
        val start = android.os.SystemClock.elapsedRealtime() - 42_000
        val door = CallAction(CallAction.Config(words("intercom.action.default")), android.os.SystemClock::elapsedRealtime) {}
        p.screen.inCall("Front door", start, muted = false, video = CallVideo {}, camera = CameraButton(on = true), action = door)
        p.screen.selfView(photo("driveway.jpg", 320, 180))
        idle()
        checkNotNull(p.layer.picture()).apply {
            removeViewAt(0)
            addView(ImageView(app).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(BitmapFactory.decodeFile(File(repo, "tools/showcase/photos/front-garden.jpg").path))
            }, 0, FrameLayout.LayoutParams(-1, -1))
        }
        save("large-video-$w", p.layer, w, h)
        for (label in listOf("intercom.hang_up", "intercom.action.default")) {
            val button = checkNotNull(p.layer.findText(words(label)))
            val at = Rect(0, 0, button.width, button.height).also { p.layer.offsetDescendantRectToMyCoords(button, it) }
            check(Rect(0, 0, w, h).contains(at)) { "$label at $at" }
        }
        p.screen.dismiss()
        idle()
        p.screen.inCall("Front door", start, muted = false)
        idle()
        save("large-audio-$w", p.layer, w, h)
        p.screen.failed("Kitchen", words("intercom.ended.no_answer", "name" to "Kitchen"))
        idle()
        save("large-no-answer-$w", p.layer, w, h)
        p.pairing.askHere("Hallway", "482915")
        idle()
        save("large-pair-$w", p.layer, w, h)
        p.overlays.detach(p.layer)
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun large480() = large(480, 480)

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun largeS1() = large(1440, 720)

    @Test @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    fun largePhone() = large(360, 800)

    /** The S1 Plus: 1440x720 px at hdpi. */
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun panel() = states("panel", 1440, 720)

    /** A phone running the generic frame: 412x892 dp at xxhdpi. */
    @Test @Config(qualifiers = "w412dp-h892dp-port-xxhdpi")
    fun phone() = states("phone", 1236, 2676)
}
