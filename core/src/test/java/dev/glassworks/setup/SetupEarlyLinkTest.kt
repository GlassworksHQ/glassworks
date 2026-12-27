/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.testing.FreshFrames
import dev.glassworks.ui.SetupLight
import dev.glassworks.ui.Uplight
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** Early GPU program linking driven end-to-end through [SetupOverlay] (#4726). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupEarlyLinkTest {
    @get:Rule val frames = FreshFrames()

    private val bakeOn = Uplight.bakeOn
    private val picture = Uplight.picture

    @Before fun setUp() {
        Uplight.warmedPrograms = 0
        SetupLight.now = SetupLight.BRAND
        Uplight.bakeOn = { it.run() }
        val plain = picture
        if (plain(1, 1, byteArrayOf(-1, 0, 0, -1)).getPixel(0, 0) == Color.BLUE) {
            Uplight.picture = { w, h, rgba ->
                for (i in rgba.indices step 4) { val r = rgba[i]; rgba[i] = rgba[i + 2]; rgba[i + 2] = r }
                plain(w, h, rgba)
            }
        }
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
    }

    @After fun tearDown() {
        Uplight.warmedPrograms = 0
        SetupLight.now = SetupLight.BRAND
        Uplight.bakeOn = bakeOn
        Uplight.picture = picture
        ShadowChoreographer.setPaused(false)
    }

    private data class ProgramKey(val draw: String, val shader: String, val filter: String, val modulate: Boolean)

    private class DrawProbe(bitmap: Bitmap) : Canvas(bitmap) {
        val keys = mutableListOf<ProgramKey>()
        var zeroAlphaDraws = 0
        private var probing = false

        private inline fun probe(draw: String, paint: Paint?, call: () -> Unit) {
            if (probing) { call(); return }
            probing = true
            try {
                if (paint != null && paint.alpha == 0) {
                    zeroAlphaDraws++
                } else {
                    val modulate = paint != null && paint.alpha < 255
                    keys += ProgramKey(draw, describeShader(paint?.shader), describeFilter(paint?.colorFilter), modulate)
                }
                call()
            } finally {
                probing = false
            }
        }

        override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) = probe("bitmap", paint) { super.drawBitmap(bitmap, src, dst, paint) }
        override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: Rect, paint: Paint?) = probe("bitmap", paint) { super.drawBitmap(bitmap, src, dst, paint) }
        override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) = probe("bitmap", paint) { super.drawBitmap(bitmap, left, top, paint) }
        override fun drawBitmap(bitmap: Bitmap, matrix: Matrix, paint: Paint?) = probe("bitmap", paint) { super.drawBitmap(bitmap, matrix, paint) }
        override fun drawRect(rect: RectF, paint: Paint) = probe("rect", paint) { super.drawRect(rect, paint) }
        override fun drawRect(r: Rect, paint: Paint) = probe("rect", paint) { super.drawRect(r, paint) }
        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = probe("rect", paint) { super.drawRect(left, top, right, bottom, paint) }
        override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) = probe(roundRectKind(rx, ry, paint), paint) { super.drawRoundRect(rect, rx, ry, paint) }
        override fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float, rx: Float, ry: Float, paint: Paint) = probe(roundRectKind(rx, ry, paint), paint) { super.drawRoundRect(left, top, right, bottom, rx, ry, paint) }
        override fun drawOval(oval: RectF, paint: Paint) = probe("oval", paint) { super.drawOval(oval, paint) }
        override fun drawPath(path: Path, paint: Paint) = probe("path", paint) { super.drawPath(path, paint) }

        private fun roundRectKind(rx: Float, ry: Float, paint: Paint): String = when {
            rx <= 0f && ry <= 0f -> "rect"
            paint.isAntiAlias -> "roundRect(aa)"
            else -> "roundRect"
        }

        private companion object {
            private val modeByNativeInt: Map<Int, String> by lazy {
                val field = PorterDuff.Mode::class.java.getDeclaredField("nativeInt").apply { isAccessible = true }
                PorterDuff.Mode.entries.associate { field.getInt(it) to it.name }
            }

            private fun field(obj: Any, name: String): Any? {
                var c: Class<*>? = obj.javaClass
                while (c != null) {
                    val f = runCatching { c.getDeclaredField(name) }.getOrNull()
                    if (f != null) { f.isAccessible = true; return f.get(obj) }
                    c = c.superclass
                }
                return null
            }

            private fun gradientStops(shader: Shader): String {
                val count = (field(shader, "mColorLongs") as? LongArray)?.size
                    ?: (field(shader, "mColors") as? IntArray)?.size
                    ?: return "multi"
                val tile = field(shader, "mTileMode")
                return if (count == 2 && tile == Shader.TileMode.CLAMP) "simple" else "multi"
            }

            private fun describeShader(shader: Shader?): String = when (shader) {
                null -> "none"
                is BitmapShader -> "bitmap"
                is RadialGradient -> "radial(${gradientStops(shader)})"
                is LinearGradient -> "linear(${gradientStops(shader)})"
                is SweepGradient -> "sweep"
                is ComposeShader -> {
                    val a = field(shader, "mShaderA") as? Shader
                    val b = field(shader, "mShaderB") as? Shader
                    val rawMode = field(shader, "mPorterDuffMode") ?: field(shader, "mXferMode") ?: field(shader, "mMode")
                    val mode = when (rawMode) {
                        is Int -> modeByNativeInt[rawMode] ?: "mode=$rawMode"
                        is PorterDuff.Mode -> rawMode.name
                        else -> rawMode?.toString() ?: "?"
                    }
                    "compose(${describeShader(a)},${describeShader(b)},$mode)"
                }
                else -> shader.javaClass.simpleName
            }

            private fun describeFilter(filter: ColorFilter?): String = when (filter) {
                null -> "none"
                is PorterDuffColorFilter -> {
                    val mode = runCatching { PorterDuffColorFilter::class.java.getMethod("getMode").invoke(filter) }.getOrNull()
                        ?: field(filter, "mMode")
                    "blend($mode)"
                }
                is BlendModeColorFilter -> "blend(${filter.mode})"
                else -> filter.javaClass.simpleName
            }
        }
    }

    private val expectedWarmKeys = setOf(
        ProgramKey("rect", "compose(bitmap,radial(multi),DST_IN)", "blend(SRC_ATOP)", true),
        ProgramKey("rect", "compose(bitmap,radial(multi),DST_IN)", "none", true),
        ProgramKey("rect", "radial(multi)", "none", true),
        ProgramKey("roundRect(aa)", "linear(multi)", "none", true),
    )

    private fun uplightOf(root: View): Uplight {
        if (root is Uplight) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = runCatching { uplightOf(root.getChildAt(i)) }.getOrNull()
                if (found != null) return found
            }
        }
        error("Uplight not found under $root")
    }

    private fun findButton(root: View, text: String): View? {
        if (root is TextView && root.visibility == View.VISIBLE && root.text.toString() == text) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findButton(root.getChildAt(i), text)
                if (found != null) return found
            }
        }
        return null
    }

    private fun signinModel(preview: Boolean) = SetupOverlay.Model(
        step = SetupFlow.SIGNIN,
        done = setOf(SetupFlow.WIFI),
        wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"),
        haUrl = "http://homeassistant.local:8123",
        haSource = "mdns",
        panelIp = "192.0.2.10",
        signedIn = false,
        preview = preview,
        homeChosen = true,
    )

    private fun offlineModel() = SetupOverlay.Model(
        step = SetupFlow.WIFI,
        done = emptySet(),
        wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED),
        haUrl = null,
        haSource = "",
        panelIp = null,
        signedIn = false,
    )

    private fun fieldValue(obj: Any, name: String): Any? {
        var c: Class<*>? = obj.javaClass
        while (c != null) {
            val f = runCatching { c.getDeclaredField(name) }.getOrNull()
            if (f != null) { f.isAccessible = true; return f.get(obj) }
            c = c.superclass
        }
        return null
    }

    private fun diag(overlay: SetupOverlay, light: Uplight, warmFrames: List<Int>): String {
        val animState = runCatching {
            val tl = android.view.animation.AnimationUtils::class.java.getDeclaredField("sAnimationState").apply { isAccessible = true }.get(null) as ThreadLocal<*>
            val state = tl.get()
            if (state == null) "null" else fieldValue(state, "lastReportedTimeMillis")?.toString() ?: state.toString()
        }.getOrElse { it.toString() }
        val welcome = runCatching {
            val lazy = fieldValue(overlay, "welcomeScene") as? Lazy<*>
            if (lazy?.isInitialized() == true) lazy.value else null
        }.getOrNull()
        val stage = fieldValue(overlay, "stage")
        val lamp = fieldValue(overlay, "lamp") as? SetupLamp
        val stageLampOn = stage?.let { fieldValue(it, "lampOn") }?.let { fieldValue(it, "now") }
        val stageRunning = stage?.let { fieldValue(it, "running") ?: (fieldValue(it, "frames") as? android.animation.ValueAnimator)?.isStarted }
        return "warmed=${Uplight.warmedPrograms} warmFrames=$warmFrames " +
            "light(alpha=${light.alpha},w=${light.width},h=${light.height},att=${light.isAttachedToWindow},shown=${light.isShown},awake=${light.awake},warming=${fieldValue(light, "warming")},warmDue=${fieldValue(light, "warmDue")},front=${fieldValue(light, "front") != null}) " +
            "overlay(showing=${overlay.isShowing},screenOn=${fieldValue(overlay, "screenOn")},seen=${fieldValue(overlay, "seen")},welcoming=${overlay.welcoming},leaving=${fieldValue(overlay, "leavingWelcome")},arriving=${fieldValue(overlay, "arriving")},unfolding=${fieldValue(overlay, "unfolding")},welcomeLamp=${fieldValue(overlay, "welcomeLamp")},w=${overlay.width},can=${overlay.can},step=${(fieldValue(overlay, "model") as? SetupOverlay.Model)?.step}) " +
            "lamp(lit=${lamp?.lit},shows=${lamp?.shows}) stage(lampOn=$stageLampOn,running=$stageRunning) " +
            "welcome(stage=${welcome?.let { fieldValue(it, "stage") }},time=${welcome?.let { fieldValue(it, "time") }},len=${welcome?.let { fieldValue(it, "length") }}) " +
            "motion(on=${dev.glassworks.ui.Motion.animatorsOn(overlay.context)},uptime=${android.os.SystemClock.uptimeMillis()},animLastMs=$animState)"
    }

    private fun stepFrames(light: Uplight, ms: Long, drawn: MutableSet<ProgramKey>, warmFrames: MutableList<Int>? = null) {
        val bmp = Bitmap.createBitmap(maxOf(1, light.width), maxOf(1, light.height), Bitmap.Config.ARGB_8888)
        repeat((ms / 16).toInt()) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (light.width > 0 && light.height > 0) {
                val before = Uplight.warmedPrograms
                val probe = DrawProbe(bmp)
                light.draw(probe)
                assertEquals("no alpha=0 draws", 0, probe.zeroAlphaDraws)
                drawn.addAll(probe.keys)
                val delta = Uplight.warmedPrograms - before
                assertTrue("at most 1 warm program per frame (was $delta)", delta in 0..1)
                if (delta > 0) warmFrames?.add(Uplight.warmedPrograms)
            }
        }
    }

    @Test fun previewAtSigninLinksAllFourSpreadProgramsBeforeMeasuredMove() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val overlay = SetupOverlay(activity, GenericAndroid(activity)).apply { can = SetupMove.ALL }
        activity.setContentView(overlay, ViewGroup.LayoutParams(-1, -1))

        // Match MainActivity.onCreate(): applySetupPreview runs before the first performTraversals() (unattached, width == 0).
        overlay.render(signinModel(preview = true))
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

        val light = uplightOf(overlay)
        assertTrue("overlay laid out", overlay.width > 0 && overlay.height > 0)

        // 4 s on setup_step signin before setup_step moves arrives.
        val drawnBeforeMeasure = LinkedHashSet<ProgramKey>()
        val warmFrames = mutableListOf<Int>()
        stepFrames(light, 4_000L, drawnBeforeMeasure, warmFrames)

        assertEquals("all 4 warm programs linked during signin pause: ${diag(overlay, light, warmFrames)}", Uplight.WARM_STEPS, Uplight.warmedPrograms)
        assertEquals("4 separate frames of 1 warm draw each", listOf(1, 2, 3, 4), warmFrames)
        assertTrue(
            "missing warm program keys before measured move: ${expectedWarmKeys - drawnBeforeMeasure}",
            drawnBeforeMeasure.containsAll(expectedWarmKeys),
        )

        // Start the measured move at full level (can is already ALL, so addedLight is false).
        assertTrue(overlay.measure("light", SetupMove.ALL, 1f, 1_700L))
        // Step through READY_MS (4 s) + spread (1.7 s) and verify every draw during the spread was already linked.
        val drawnDuringWait = LinkedHashSet(drawnBeforeMeasure)
        stepFrames(light, 3_950L, drawnDuringWait)
        val unlinked = LinkedHashSet<ProgramKey>()
        val bmp = Bitmap.createBitmap(light.width, light.height, Bitmap.Config.ARGB_8888)
        repeat(120) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            val probe = DrawProbe(bmp)
            light.draw(probe)
            for (k in probe.keys) if (k !in drawnDuringWait) unlinked += k
        }
        assertTrue("unlinked keys appeared during measured move: $unlinked", unlinked.isEmpty())
    }

    @Test fun realFirstSetupLinksAllFourSpreadProgramsAfterWelcomeEnds() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val overlay = SetupOverlay(activity, GenericAndroid(activity)).apply { can = SetupMove.ALL }
        activity.setContentView(overlay, ViewGroup.LayoutParams(-1, -1))
        overlay.welcome()
        overlay.render(offlineModel())
        controller.start().resume().visible()

        val light = uplightOf(overlay)
        val drawnDuringWelcome = LinkedHashSet<ProgramKey>()
        stepFrames(light, 2_000L, drawnDuringWelcome)
        assertEquals("must not early-link during welcome/opening", 0, Uplight.warmedPrograms)

        val start = requireNotNull(findButton(overlay, "Get started")) { "Get started button did not appear" }
        start.performClick()

        // Let welcome leave + 2 s of still time on the first step pass.
        val drawnAfterWelcome = LinkedHashSet(drawnDuringWelcome)
        val warmFrames = mutableListOf<Int>()
        stepFrames(light, 3_500L, drawnAfterWelcome, warmFrames)

        assertEquals("all 4 warm programs linked after welcome settled: ${diag(overlay, light, warmFrames)}", Uplight.WARM_STEPS, Uplight.warmedPrograms)
        assertEquals("4 separate frames of 1 warm draw each", listOf(1, 2, 3, 4), warmFrames)
        assertTrue(
            "missing warm program keys after welcome: ${expectedWarmKeys - drawnAfterWelcome}",
            drawnAfterWelcome.containsAll(expectedWarmKeys),
        )
    }

    @Test fun lateRevealAfterAttachLinksAfterFadeSettles() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val overlay = SetupOverlay(activity, GenericAndroid(activity)).apply { can = SetupMove.ALL }
        activity.setContentView(overlay, ViewGroup.LayoutParams(-1, -1))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

        overlay.render(signinModel(preview = true))
        val light = uplightOf(overlay)
        val drawn = LinkedHashSet<ProgramKey>()
        val warmFrames = mutableListOf<Int>()

        // During the 250 ms fade-in + 1000 ms settle pause, nothing warms yet.
        stepFrames(light, 300L, drawn, warmFrames)
        assertEquals("must not warm during fade-in", 0, Uplight.warmedPrograms)

        stepFrames(light, 1_500L, drawn, warmFrames)
        assertEquals("all 4 warm programs linked after fade-in and still pause: ${diag(overlay, light, warmFrames)}", Uplight.WARM_STEPS, Uplight.warmedPrograms)
        assertEquals("4 separate frames of 1 warm draw each", listOf(1, 2, 3, 4), warmFrames)
        assertTrue("missing warm program keys: ${expectedWarmKeys - drawn}", drawn.containsAll(expectedWarmKeys))
    }

    @Test fun leavingAllowedStateHalfwayStopsAndResumesLater() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val overlay = SetupOverlay(activity, GenericAndroid(activity)).apply { can = SetupMove.ALL }
        activity.setContentView(overlay, ViewGroup.LayoutParams(-1, -1))
        overlay.render(signinModel(preview = true))
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

        val light = uplightOf(overlay)
        val drawn = LinkedHashSet<ProgramKey>()
        val warmFrames = mutableListOf<Int>()
        val bmp = Bitmap.createBitmap(light.width, light.height, Bitmap.Config.ARGB_8888)

        fun stepUntil(target: Int, maxMs: Long) {
            repeat((maxMs / 16).toInt()) {
                if (Uplight.warmedPrograms >= target) return
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                val before = Uplight.warmedPrograms
                val probe = DrawProbe(bmp)
                light.draw(probe)
                drawn.addAll(probe.keys)
                if (Uplight.warmedPrograms > before) warmFrames += Uplight.warmedPrograms
            }
        }

        // Advance until 2 of the 4 warm steps have drawn, then leave the allowed state (drop LIGHT from can).
        stepUntil(2, 2_000L)
        assertEquals("reached step 2 before leaving: ${diag(overlay, light, warmFrames)}", 2, Uplight.warmedPrograms)
        overlay.can = SetupMove.ALL - SetupMove.LIGHT

        // Further frames must not draw the remaining warm steps while LIGHT is disallowed.
        stepFrames(light, 320L, drawn, warmFrames)
        assertEquals("stopped at step 2 while LIGHT disallowed: ${diag(overlay, light, warmFrames)}", 2, Uplight.warmedPrograms)

        // Restoring LIGHT re-schedules and picks up at step 3, finishing all 4 programs.
        overlay.can = SetupMove.ALL
        stepFrames(light, 1_500L, drawn, warmFrames)
        assertEquals("resumed and finished all 4 warm programs: ${diag(overlay, light, warmFrames)}", Uplight.WARM_STEPS, Uplight.warmedPrograms)
        assertEquals("4 separate frames of 1 warm draw each", listOf(1, 2, 3, 4), warmFrames)
        assertTrue("missing warm program keys: ${expectedWarmKeys - drawn}", drawn.containsAll(expectedWarmKeys))
    }
}
