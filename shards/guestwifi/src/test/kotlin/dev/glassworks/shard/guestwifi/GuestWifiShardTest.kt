/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.guestwifi

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.client.result.ResultParser
import com.google.zxing.client.result.WifiParsedResult
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.shard.testing.FakeShardContext
import dev.glassworks.shard.testing.press
import dev.glassworks.shard.testing.runShard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GuestWifiShardTest {
    private val panel = FakeShardContext(RuntimeEnvironment.getApplication(), id = "guestwifi")

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    /** [view] as it is on a panel [width] wide, and what a phone reads off it. */
    private fun scan(view: View, width: Int): WifiParsedResult {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff0a0b0f.toInt()) }
        view.draw(Canvas(bitmap))
        val pixels = IntArray(view.width * view.height).also { bitmap.getPixels(it, 0, view.width, 0, 0, view.width, view.height) }
        val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(view.width, view.height, pixels))))
        return ResultParser.parseResult(read) as WifiParsedResult
    }

    private fun show(shard: GuestWifiShard): View? {
        panel.press(shard.entities().single() as ButtonEntity)
        shadowOf(Looper.getMainLooper()).idle()
        return panel.overlays.current!!.view
    }

    @Test fun `a phone reads the network off the card, on a wide panel and a narrow one`() = panel.runShard(GuestWifiShard()) { shard ->
        panel.prefs.values += mapOf("network" to "Café \"Guests\"; 2,4", "hidden" to true)
        panel.secrets.values["password"] = "a\\b:c;d,e\"f"
        for (width in listOf(280, 520)) {
            val wifi = scan(show(shard)!!, width)
            assertEquals("Café \"Guests\"; 2,4", wifi.ssid)
            assertEquals("a\\b:c;d,e\"f", wifi.password)
            assertEquals("WPA", wifi.networkEncryption)
            assertTrue(wifi.isHidden)
        }
    }

    @Test fun `the password is only in the code, unless the owner wants it readable`() = panel.runShard(GuestWifiShard()) { shard ->
        panel.prefs.values["network"] = "Guests"
        panel.secrets.values["password"] = "correct horse"
        assertFalse(texts(show(shard)!!).any { "horse" in it })
        panel.prefs.values["readable"] = true
        assertTrue("correct horse" in texts(show(shard)!!))
        // Nothing else has it: no entity, no setting, no preference.
        assertFalse((panel.prefs.values.values + shard.entities().map { it.shownState() }).any { "horse" in "$it" })
    }

    @Test fun `an open network has no password, and no network has no code`() = panel.runShard(GuestWifiShard()) { shard ->
        assertEquals("wifi.none", run { show(shard); panel.overlays.current!!.message })
        panel.prefs.values["network"] = "Guests"
        assertEquals("nopass", scan(show(shard)!!, 520).networkEncryption)
    }
}
