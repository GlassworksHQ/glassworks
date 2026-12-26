package dev.glassworks.setup

import android.app.Application
import dev.glassworks.GlassworksRuntime
import dev.glassworks.PanelExtensions
import dev.glassworks.glassworks

/**
 * Two shards on offer in the app itself, whose downloads end when a test says so ([installs]). Test builds have a version
 * (0.1.0) that no released shard runs in, so without this setup has no such step.
 */
internal class TestShards(private val app: Application, val offers: List<PanelExtensions.Offer> = BOTH) {
    val installs = ArrayList<Pair<String, (String?) -> Unit>>()
    val shards = ShardsInSetup({ offers }, { id, done -> installs += id to done }, { SetupPrefs(app).extrasOutcome }, { SetupPrefs(app).extrasOutcome = it }, post = { it() })

    /** Before the app first asks for its setup steps. */
    fun put() = apply { GlassworksRuntime::class.java.getDeclaredField("shardsInSetup").apply { isAccessible = true }.set(app.glassworks, shards) }

    companion object {
        /** Somebody else's: setup asks about it in a step of its own. */
        val ELSES = PanelExtensions.Offer("aquarium", "Aquarium", "A quiet tank of fish for the evening.", listOf("network"), by = "Harbour Labs")

        val BOTH = listOf(
            PanelExtensions.Offer("photos", "Photos", "", listOf("network")),
            PanelExtensions.Offer("intercom", "Intercom", "", listOf("network", "microphone", "speaker")),
        )
    }
}
