package dev.glassworks.settings

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.s1.PanePrefs
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsItem
import dev.glassworks.s1.base.WallBaseDefinition
import dev.glassworks.s1.base.WallBasePane
import dev.glassworks.ui.Glass
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The wall base's relays with the names people give them (#4470): whole beside their switches, in at most two lines. Set -Ps1MockupDir to keep the pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RelayNamesFitTest {
    @get:Rule val lightInPlace = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()
    private val panes = PaneFixtures(app)

    @Before fun setUp() = Mockup.interFromSources()

    @After fun shutdown() { panes.shutdown(); Language.reset() }

    private val long = listOf("Living room ceiling light", "Luz del techo del salón grande", "Światło w przedpokoju na piętrze") // the last has RelayNames.MAX letters

    @Test @Config(qualifiers = Mockup.PORTRAIT) fun upright() = check("upright", 750, across = true)
    @Test @Config(qualifiers = "w320dp-h480dp-port-mdpi") fun phone() = check("phone", 320, across = false) // not even "Przekaźnik 1" has room beside its switch
    @Test @Config(qualifiers = Mockup.LANDSCAPE) fun wide() = check("wide", 1440 - 330, across = true)

    private fun check(name: String, width: Int, across: Boolean) {
        Language.setProfile(Mockup.lang ?: "pl")
        val pane = panes.wallBase()
        val view = relays(pane)
        Mockup.show(FrameLayout(view.view.context).apply { setBackgroundColor(Glass.BG); addView(view.view) })
        // The names it comes with: three across, as ever, where they fit.
        view.refresh()
        draw("relay-names-$name-short", view.view, width)
        assertEquals("three across", across, tops(view.view).distinct().size == 1)
        whole(view.view)

        long.forEachIndexed { i, n -> pane.names[i + 1] = n }
        view.refresh()
        draw("relay-names-$name-long", view.view, width)
        val titles = texts(view.view).filter { it.text.toString() in long }
        assertEquals(long, titles.map { it.text.toString() })
        whole(view.view)
        titles.forEach {
            assertTrue("${it.text} has ${it.lineCount} lines", it.lineCount <= 2)
            val words = it.text.split(' ')
            assertTrue("${it.text} is broken in a word", (0 until it.lineCount).all { l -> it.text.substring(it.layout.getLineStart(l), it.layout.getLineEnd(l)).trim().split(' ').all(words::contains) })
        }
        toggles(view.view).forEach { assertTrue("its switch is inside the card", it.width > 0 && it.right <= (it.parent as View).width) }

        // Back to their numbers: three across again.
        for (ch in 1..3) pane.names[ch] = ""
        view.refresh()
        draw(null, view.view, width)
        assertEquals("three across again", across, tops(view.view).distinct().size == 1)
    }

    /** Every text in full: the names, and the buttons' last presses under them. */
    private fun whole(root: View) = texts(root).filter { it.text.isNotEmpty() }.forEach(Mockup::assertFullText)

    private fun relays(pane: WallBasePane): SettingsItem.NativeView {
        val item = WallBaseDefinition(PanePrefs(app).paneFile("wall-base")).settings(pane).single().items.filterIsInstance<SettingsItem.Native>().single()
        val activity = Mockup.activity()
        return item.create(object : SettingsItem.NativeHost {
            override val context = activity
            override fun addLayer(layer: View) = Unit
            override fun reveal(field: View) = Unit
            override fun hideKeyboard() = Unit
        })
    }

    private fun draw(name: String?, v: View, width: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        if (name != null && Mockup.dir != null) Mockup.save(name, v, width, v.measuredHeight) else v.layout(0, 0, width, v.measuredHeight)
    }

    /** Where each switch's card starts. */
    private fun tops(root: View) = toggles(root).map { ((it.parent as View).parent as View).top }
    private fun toggles(root: View) = all(root).filterIsInstance<Glass.Toggle>()
    private fun texts(root: View) = all(root).filterIsInstance<TextView>()
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
}
