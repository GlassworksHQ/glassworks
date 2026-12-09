package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.ui.SvgImages
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** SPIKE (#1804): which of the icon's CSS rules makes AndroidSVG drop its <style> sheet. Prints, asserts nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SvgCssProbeTest {
    private fun svg(sheet: String, extra: String = "") = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 120 40" width="240" height="80">
      <style>$sheet</style>
      <g class="bars">
        <rect x="4" y="4" width="20" height="32" fill="#000"/><rect x="28" y="12" width="20" height="24"/><rect x="52" y="20" width="20" height="16"/>
        <rect class="tall" x="76" y="2" width="20" $extra/><rect x="100" y="28" width="16" height="8"/>
      </g></svg>"""

    private fun probe(name: String, text: String) {
        val bmp = SvgImages.render(text.toByteArray(), 240)!!
        fun at(x: Float, y: Float) = "#%06X".format(bmp.getPixel((x * 2).toInt(), (y * 2).toInt()) and 0xFFFFFF)
        println("SVGCSS $name: bar1 ${at(14f, 30f)} bar2 ${at(38f, 30f)} tall ${at(86f, 30f)}")
    }

    @Test fun probe() {
        val all = "g.bars rect { fill: #9aa0a6; } g.bars rect:first-child { fill: #d93025; } .tall { height: 36px; }"
        probe("the icon's sheet", svg(all))
        probe("without the .tall height rule", svg("g.bars rect { fill: #9aa0a6; } g.bars rect:first-child { fill: #d93025; }", "height=\"36\""))
        probe("without :first-child", svg("g.bars rect { fill: #9aa0a6; } .tall { height: 36px; }"))
        probe("one descendant rule", svg("g.bars rect { fill: #9aa0a6; }"))
        probe(".bars rect", svg(".bars rect { fill: #9aa0a6; }"))
        probe("rect", svg("rect { fill: #9aa0a6; }"))
        probe("rect with type=text/css", svg("rect { fill: #9aa0a6; }").replace("<style>", "<style type=\"text/css\">"))
    }
}
