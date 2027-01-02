package dev.glassworks.settings

import android.app.Application
import dev.glassworks.assist.AssistDefinition
import dev.glassworks.assist.AssistPane
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.paneRow
import dev.glassworks.s1.PanePrefs
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * The wake words on the Assist page (#5422), on the panel (its settings are always dark) and as the Manage page's HTML: one word, two, two
 * of which Home Assistant can't check one, the second alone, and a panel that listens for one. Illustrative values only.
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*WakeWordMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WakeWordMockups {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()
    private val panes = PaneFixtures(app)

    @Before fun interFromSources() = Mockup.interFromSources()
    @After fun shutdown() = panes.shutdown()

    private val states: Map<String, () -> AssistPane> = mapOf(
        "one" to { panes.voice() },
        "two" to { panes.voice(second = "hey_jarvis") },
        "two-unchecked" to { panes.voice(second = "alexa") },
        "second-alone" to { panes.voice(first = "", second = "hey_jarvis") },
        "limited-to-one" to { panes.voice(maxWakeWords = 1) },
    )

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun wide() = panel("wide", 1280, 800)
    @Test @Config(qualifiers = "w360dp-h740dp-port-xhdpi") fun phone() = panel("phone", 720, 1480)

    private fun panel(size: String, w: Int, h: Int) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        for ((state, pane) in states) {
            val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
            val model = panes.model(listOf(pane()), emptySet())
            o.reload = model
            o.show(model())
            o.previewSection("assist")
            Mockup.idle()
            Mockup.save("panel-$state-$size", o, w, h)
            o.hide()
            Mockup.idle()
        }
    }

    @Test fun manage() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        for ((state, pane) in states) {
            val section = AssistDefinition(PanePrefs(app).paneFile("assist")).settings(pane()).single()
            val f = ManageFixture()
            f.statusFn = { f.status.copy(panes = listOf(paneRow("assist", section)), sections = listOf(section)) }
            File(File(Mockup.dir!!).apply { mkdirs() }, "manage-$state.html").writeBytes(f.Browser().also { it.signInWithHa() }.get("/assist").body)
        }
    }
}
