package dev.glassworks.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.testing.RepoFiles
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/**
 * What the `*Mockups` classes share: the real views drawn by Robolectric's native graphics at the
 * panel's 1440x720 px, written as PNGs to `-Ps1MockupDir=<dir>`.
 */
object Mockup {
    const val W = 1440
    const val H = 720

    val dir: String? get() = System.getProperty("s1.mockupDir")

    /** `-Ps1MockupLang=<tag>`: the panel's language for the mock-ups (#2130), else the test's own. */
    val lang: String? get() = System.getProperty("s1.mockupLang")?.takeIf { it.isNotBlank() }

    /** `-Ps1MockupFontScale=<scale>`: Android's font size for the mock-ups (#2130), e.g. 1.3. */
    val fontScale: Float? get() = System.getProperty("s1.mockupFontScale")?.toFloatOrNull()

    /**
     * Robolectric runs without the app's resources: read Inter from the source tree, as the app does from res/font. Every
     * mock-up class calls this first, so it also sets [lang] and [fontScale] when the run asks for them.
     */
    fun interFromSources() {
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
        lang?.let { dev.glassworks.i18n.Language.setProfile(it) }
        fontScale?.let { org.robolectric.RuntimeEnvironment.setFontScale(it) }
    }

    fun activity(): Activity { buffersReady(); return Robolectric.buildActivity(Activity::class.java).setup().get() }

    /**
     * Robolectric's native code looks up Java's buffers once, for the first bitmap filled from one. When that is Uplight's
     * own thread, it now and then doesn't find them and ends the whole test run ("Class not found: java/nio/IntBuffer").
     */
    fun buffersReady() = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888).copyPixelsFromBuffer(java.nio.ByteBuffer.allocate(4))

    fun <V : View> show(v: V): V {
        activity().setContentView(v, ViewGroup.LayoutParams(-1, -1))
        return v
    }

    fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

    /** Lays [v] out at [w] by [h] px: the S1's 1440x720 unless told (the Pixel Tablet's 1280x800 at mdpi). */
    fun layout(v: View, w: Int = W, h: Int = H) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    fun save(name: String, v: View, w: Int = W, h: Int = H) {
        layout(v, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val out = File(dir!!).apply { mkdirs() }
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The smallest text view under [root] that says exactly [text]: a section's label rather than its nav row. */
    fun label(root: View, text: String): TextView =
        views(root).filterIsInstance<TextView>().filter { it.text.toString() == text }.minBy { it.textSize }

    /** Text in a non-clickable label can still be clipped by maxLines, ellipsis or a fixed height. */
    fun assertFullText(label: TextView) {
        val lines = checkNotNull(label.layout)
        check(label.isShown && lines.lineCount > 0 && lines.getLineEnd(lines.lineCount - 1) == label.text.length &&
            lines.height <= label.height - label.compoundPaddingTop - label.compoundPaddingBottom &&
            (0 until lines.lineCount).all { lines.getEllipsisCount(it) == 0 }) { "Clipped text: ${label.text}" }
    }

    const val PORTRAIT = "w500dp-h889dp-port-hdpi"
    const val LANDSCAPE = "w960dp-h480dp-land-hdpi"

    /** Exercise the same layouts in CI and in optional before/after renders, including rows below the fold. */
    fun assertFits(name: String, root: View) {
        val portrait = root.resources.configuration.screenWidthDp == 500
        val (w, h) = if (portrait) 750 to 1334 else W to H
        val shot = "${if (portrait) "portrait" else "landscape"}-$name"
        layout(root, w, h)
        if (dir != null) save(shot, root, w, h)
        check(root.isShown) { "$shot isn't visible" }
        val problems = mutableListOf<String>()
        for (v in views(root).filter { it.isShown }) {
            val parent = v.parent as? ViewGroup ?: continue
            // The timer orb deliberately masks its oversized blur inside a circular outline (OrbArt.CORE_DP).
            if (v is ImageView && parent.clipToOutline && !v.isClickable && v.contentDescription == null) continue
            // A scrollable step strip may be wider than its viewport. Its individual steps still have to fit.
            if (v !== root && parent !is HorizontalScrollView && (v.left < 0 || v.right > parent.width)) {
                problems += "${v.javaClass.simpleName} at ${v.left}..${v.right} in ${parent.javaClass.simpleName} of width ${parent.width}"
            }
            if (v !== root && parent !is ScrollView && (v.top < 0 || v.bottom > parent.height)) {
                problems += "${v.javaClass.simpleName} at ${v.top}..${v.bottom} in ${parent.javaClass.simpleName} of height ${parent.height}"
            }
            if (v !is TextView || v.text.isBlank()) continue
            val text = (v.transformationMethod?.getTransformation(v.text, v) ?: v.text).toString()
            val room = v.width - v.compoundPaddingLeft - v.compoundPaddingRight
            val width = text.split(Regex("\\s+")).maxOf { v.paint.measureText(it) }
            if (width > room + 1) problems += "“$text” needs $width px for the widest word, has $room"
            if (v.isClickable && v !is EditText) {
                val lines = v.layout
                if (lines == null || lines.lineCount !in 1..2 || (0 until lines.lineCount).any { lines.getEllipsisCount(it) > 0 })
                    problems += "button “$text” has ${v.lineCount} lines or was truncated"
            }
        }
        check(problems.isEmpty()) { "$shot:\n" + problems.joinToString("\n") }
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }
}
