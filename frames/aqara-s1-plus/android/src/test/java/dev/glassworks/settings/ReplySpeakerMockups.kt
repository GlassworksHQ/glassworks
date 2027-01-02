package dev.glassworks.settings

import android.app.Application
import dev.glassworks.assist.AfterQuestion
import dev.glassworks.assist.AssistDefinition
import dev.glassworks.assist.AssistPane
import dev.glassworks.device.HomeAssistantLink
import dev.glassworks.esphome.HomeAssistantAction
import dev.glassworks.esphome.HomeAssistantActionResult
import dev.glassworks.esphome.HomeAssistantState
import dev.glassworks.esphome.HomeAssistantStateId
import dev.glassworks.esphome.WakeWordInfo
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.paneRow
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.copyKey
import dev.glassworks.s1.PanePrefs
import dev.glassworks.ui.Mockup
import dev.glassworks.voice.VoiceAssistantController
import dev.glassworks.voice.VoiceInput
import dev.glassworks.voice.WakeWords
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
 * **Replies** on the Assist page (#5423), on the panel and as the Manage page's HTML, in a home with many players: no speaker, a Sonos,
 * another panel, one that takes no media, and Home Assistant not letting this panel use any. Also the list to pick from, and each choice
 * for **After a question** (#5544). Illustrative values only.
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*ReplySpeakerMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReplySpeakerMockups {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()
    private val panes = PaneFixtures(app)
    private val started = ArrayList<AssistPane>()

    @Before fun interFromSources() = Mockup.interFromSources()
    @After fun shutdown() {
        started.forEach { it.stop() }
        panes.shutdown()
    }

    private val states: Map<String, () -> AssistPane> = mapOf(
        "panel" to { panes.voice().also { it.playRepliesOn("") } },
        "speaker" to { speaking(HOMEPOD, "Bedroom HomePod") },
        "speaker-done" to { speaking(HOMEPOD, "Bedroom HomePod", after = AfterQuestion.DONE) },
        "speaker-length" to { speaking(HOMEPOD, "Bedroom HomePod", after = AfterQuestion.LENGTH) },
        "sonos" to { speaking(SONOS, "Living room") },
        "sonos-length" to { speaking(SONOS, "Living room", after = AfterQuestion.LENGTH) },
        "another-panel" to { speaking(KITCHEN, "may wait") },
        "cannot-play" to { speaking(TV, "Pick another") },
        "not-allowed" to { speaking(KITCHEN, "Allow the device", allowed = false) },
    )

    /** The pane with [speaker] picked, once its line has [says]. */
    private fun speaking(speaker: String, says: String, allowed: Boolean = true, after: AfterQuestion = AfterQuestion.TAP): AssistPane {
        val pane = panes.voice(homeAssistant = Ha(allowed), input = { NoInput() })
        pane.playRepliesOn("")
        pane.playRepliesOn(speaker)
        PanePrefs(app).voice.replyAfter = after
        started += pane
        pane.start()
        val until = System.currentTimeMillis() + 10_000
        while (says !in line(pane)) {
            check(System.currentTimeMillis() < until) { "still: ${line(pane)}" }
            Thread.sleep(20)
        }
        return pane
    }

    private fun section(pane: AssistPane) = AssistDefinition(PanePrefs(app).paneFile("assist")).settings(pane).single()

    private fun line(pane: AssistPane): String {
        fun all(items: List<SettingsItem>): List<SettingsItem> = items.flatMap { if (it is SettingsItem.Group) all(it.items) else listOf(it) }
        return all(section(pane).items).filterIsInstance<SettingsItem.Info>().single { it.copyKey == "replies-status" }.detail()
    }

    /** Home Assistant with a big home's players, all idle. When it doesn't allow actions it never answers, as the real one. */
    private class Ha(private val allowed: Boolean) : HomeAssistantLink {
        override var listener: HomeAssistantLink.Listener? = null
            set(value) { field = value; value?.available(true) }
        override fun follow(ids: Set<HomeAssistantStateId>) = tell(ids)
        override fun request(ids: List<HomeAssistantStateId>): Boolean { tell(ids); return true }
        private fun tell(ids: Collection<HomeAssistantStateId>) =
            ids.forEach { listener?.state(HomeAssistantState(it, when (it.attribute) {
                null -> "idle"
                "supported_features" -> if (it.entityId == TV) "1" else "$PLAYS"
                else -> return@forEach
            })) }
        override fun call(action: HomeAssistantAction, onResult: (HomeAssistantActionResult) -> Unit): Boolean {
            if (allowed) onResult(HomeAssistantActionResult(true, "", """{"response": [${players().joinToString()}]}"""))
            return true
        }
    }

    private companion object {
        const val KITCHEN = "media_player.kitchen"
        const val SONOS = "media_player.living_room"
        const val HOMEPOD = "media_player.room_6"
        const val TV = "media_player.old_tv"
        const val PLAYS = 512 or (1 shl 20)

        fun player(id: String, name: String, area: String, panel: Boolean = false, plays: Int = PLAYS, from: String = "") =
            """["$id", "$name", "$area", $panel, "${if (panel) "Wall panel (Glassworks)" else "One"}", [], $plays, [], "$from"]"""

        /** Two panels, two TVs that share a name, and what else a big home has. */
        fun players() = listOf(
            player(KITCHEN, "Kitchen", "Kitchen", panel = true), player("media_player.hallway", "Hallway", "Hallway", panel = true),
            player(SONOS, "Living room", "Living room", from = "sonos"), player(TV, "Old TV", "Attic", plays = 1),
            player("media_player.tv", "TV", "Living room"), player("media_player.tv_2", "TV", "Bedroom"),
        ) + listOf(
            "Attic", "Balcony", "Basement", "Bathroom", "Bathroom mirror", "Bedroom", "Bedroom HomePod", "Bookshelf speakers", "Conservatory", "Dining room", "Downstairs",
            "Everywhere", "Garage", "Garden", "Guest room", "Gym", "Hi-fi", "Kids' room", "Laundry", "Library", "Loft", "Office", "Office HomePod mini",
            "Patio", "Playroom", "Projector", "Soundbar", "Studio", "Sunroom", "Workshop",
        ).mapIndexed { i, name -> player("media_player.room_$i", name, name) }
    }

    private class NoInput : VoiceInput {
        override var controller: VoiceAssistantController? = null
        override var threshold = 0.5f
        override var onError: ((String) -> Unit)? = null
        override fun start(muted: Boolean) {}
        override fun stop() {}
        override fun setMuted(m: Boolean) {}
        override fun setGain(g: Float) {}
        override fun available() = WakeWords.MICRO.map { WakeWordInfo(it.id, it.phrase) }
        override fun activeIds() = listOf("okay_nabu")
        override fun setActive(ids: List<String>) {}
    }

    @Test @Config(qualifiers = "w1280dp-h1400dp-port-mdpi") fun wide() = panel("wide", 1280, 1400)
    @Test @Config(qualifiers = "w360dp-h1950dp-port-xhdpi") fun phone() = panel("phone", 720, 3900)

    private fun panel(size: String, w: Int, h: Int) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        for ((state, pane) in states) {
            val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
            val model = panes.model(listOf(pane()), emptySet())
            o.reload = model
            o.show(model())
            o.previewSection("assist")
            Mockup.idle()
            Mockup.save("replies-$state-$size", o, w, h)
            if (state == "speaker") {
                o.previewEdit("Play replies on")
                Mockup.idle()
                Mockup.save("replies-list-$size", o, w, minOf(h, w * 16 / 9))
            }
            o.hide()
            Mockup.idle()
        }
    }

    @Test fun manage() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        for ((state, pane) in states) {
            val section = section(pane())
            val f = ManageFixture()
            f.statusFn = { f.status.copy(panes = listOf(paneRow("assist", section)), sections = listOf(section)) }
            File(File(Mockup.dir!!).apply { mkdirs() }, "manage-replies-$state.html").writeBytes(f.Browser().also { it.signInWithHa() }.get("/assist").body)
            if (state != "speaker") continue
            val b = f.Browser().also { it.signInWithHa() }
            val row = Regex("/assist\\?edit=[^\"]*reply-speaker[^\"]*").find(String(b.get("/assist").body))!!.value
            File(Mockup.dir!!, "manage-replies-list.html").writeBytes(b.get(row).body)
        }
    }
}
