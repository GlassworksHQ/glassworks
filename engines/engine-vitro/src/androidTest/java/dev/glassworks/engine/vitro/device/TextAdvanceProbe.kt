/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.gecko.GeckoEngine
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.setCssText
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/**
 * The text advance probe (docs/research/vitro-gecko-text-advances.md): opens the page that
 * tools/vitro-parity/text-advances/serve.py serves at `-e page <url>` in GeckoView, which measures text there and
 * posts it back, then measures the same strings with Android's Paint, as Vitro sets it ([setCssText]) and as Android's
 * default (hinted), and posts that to `<url>/android`. Emulator only; it touches nothing but its own window. Skipped
 * without the `page` argument, so the device parity run (which names its own test class) never runs it.
 */
class TextAdvanceProbe {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun http(method: String, url: String, body: ByteArray? = null): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body) } }
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private class Host : PageHost {
        override fun onPageStart(url: String) {}
        override fun onPageStop(success: Boolean) {}
        override fun onFirstPaint() {}
        override fun onLocationChange(url: String?) {}
        override fun redirect(url: String): String? = null
        override fun onContentGone(killed: Boolean) {}
        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
        override fun trusts(url: String): Boolean = false
        override fun onConnect(port: PagePort) {}
        override fun onPortMessage(port: PagePort, message: JSONObject) {}
    }

    @Test
    fun measure() {
        val page = InstrumentationRegistry.getArguments().getString("page")
        assumeTrue("no page argument", page != null)
        page!!
        val spec = JSONObject(http("GET", "$page/spec"))
        val settings = EngineSettings(secureHosts = listOf("127.0.0.1"), zoom = 0f, remoteDebugging = false, dashboard = page)
        val gecko = GeckoEngine(
            settings = { settings },
            extension = GeckoEngine.Extension("resource://android/assets/parity-extension/", "device-parity@glassworks.dev", nativeApp = "glassworks-parity"),
            logTag = "TextAdvanceProbe",
            generatedBy = "TextAdvanceProbe",
        )
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ParityActivity
        val density = activity.resources.displayMetrics.density
        val p = arrayOfNulls<dev.glassworks.engine.Page>(1)
        instrumentation.runOnMainSync {
            p[0] = gecko.open(activity, Host(), Color.WHITE).also {
                activity.root.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                it.load("$page/")
            }
        }
        val t0 = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - t0 < 120_000 && http("GET", "$page/status") != "1") SystemClock.sleep(500)

        val strings = spec.getJSONArray("strings")
        val sizes = spec.getJSONArray("sizes")
        val weights = spec.getJSONArray("weights")
        val rows = JSONArray()
        for (wi in 0 until weights.length()) for (si in 0 until sizes.length()) for (ti in 0 until strings.length()) {
            val w = weights.getInt(wi)
            val sz = sizes.getDouble(si).toFloat()
            val s = strings.getString(ti)
            fun paint(css: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = VitroFonts.system(w)
                textSize = sz * density
                if (css) setCssText()
            }
            val css = paint(true)
            val hinted = paint(false)
            val widths = FloatArray(s.length).also { css.getTextWidths(s, it) }
            rows.put(JSONObject().put("w", w).put("sz", sz.toDouble()).put("s", s)
                .put("css", css.measureText(s).toDouble())
                .put("hinted", hinted.measureText(s).toDouble())
                .put("cssWidths", JSONArray(widths.map { it.toDouble() })))
        }
        http("POST", "$page/android", JSONObject().put("density", density.toDouble()).put("rows", rows).toString().toByteArray())
        instrumentation.runOnMainSync { activity.root.removeAllViews(); p[0]?.close() }
        activity.finish()
    }
}
