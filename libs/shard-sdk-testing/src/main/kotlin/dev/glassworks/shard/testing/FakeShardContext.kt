/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import android.content.Context
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardSdk
import dev.glassworks.shard.ShardTheme
import java.io.File
import java.nio.file.Files

/**
 * A [ShardContext] for a shard's unit tests: every host the panel gives a shard, in memory, each recording what the shard
 * did so a test can check it. It grows with the SDK, so an SDK update adds members here instead of breaking your test's
 * own fake.
 *
 * ```kotlin
 * val context = FakeShardContext(appContext)
 * val shard = HelloShard()
 * context.runShard(shard) {
 *     assertEquals(listOf("shard_test_wave"), shard.entities().map { it.objectId })
 * }
 * ```
 *
 * [appContext] is any Android context: Robolectric's application, say. Nothing here needs a panel.
 *
 * @param appContext What [ShardContext.appContext] returns.
 * @param id The shard's id, as its manifest would say. Object ids are `shard_<id>_<name>`.
 * @param files The shard's folder; a new temporary one by default.
 * @param assets The files it ships: by default the module's `src/main/shard/assets` ([FakeShardAssets]).
 */
public class FakeShardContext(
    override val appContext: Context,
    override val id: String = "test",
    override val files: File = Files.createTempDirectory("shard-$id").toFile(),
    override val assets: FakeShardAssets = FakeShardAssets(),
) : ShardContext {
    /** The SDK `apiVersion` the fake panel implements: this SDK's, unless a test sets an older or newer one. */
    override var apiVersion: Int = ShardSdk.API_VERSION

    /** The shard's preferences, in memory. */
    override val prefs: FakePreferences = FakePreferences()

    /** The shard's secrets, in memory. */
    override val secrets: FakeSecretStore = FakeSecretStore()

    /** The shard's words: each key comes back as itself unless [FakeWords.messages] has it. */
    override val words: FakeWords = FakeWords()

    /** The panel's ESPHome device, as a test panel: no real MAC address. */
    override var device: DeviceIdentity =
        DeviceIdentity("test-panel", "Test panel", "02:00:00:00:00:01", "2026.10.2", "Glassworks", "Test", "Test", 0)

    /** The speaker claim. */
    override val speaker: FakeClaim = FakeClaim()

    /** The microphone claim. */
    override val microphone: FakeClaim = FakeClaim()

    /** The camera claim, and the frames a test gives the shard ([FakeShardCamera.push], [cameraFrame]). */
    override val camera: FakeShardCamera = FakeShardCamera()

    /** The panel theme; [FakeShardTheme]'s dark palette with system fonts until a test sets another. */
    override var theme: ShardTheme = FakeShardTheme(appContext)

    /** Overlays the shard showed. */
    override val overlays: FakeOverlayHost = FakeOverlayHost()

    /** What the shard showed full screen. */
    override val fullScreen: FakeFullScreenHost = FakeFullScreenHost(appContext)

    /** Home Assistant's media players, as a test sets them. */
    override val mediaPlayers: FakeMediaPlayers = FakeMediaPlayers()

    /** The panel's master volume. */
    override val volume: FakePanelVolume = FakePanelVolume()

    /** The panel's own UI: what the shard listens for and the controls it used. */
    override val panel: FakePanelControls = FakePanelControls()

    /** The screensaver the shard registered, which a test can show and hide. */
    override val screensaver: FakeScreensaverHost = FakeScreensaverHost()

    /** The settings sections the shard showed. */
    override val settings: FakeSettingsHost = FakeSettingsHost()

    /** The status lines the shard showed on the Shards page. */
    override val status: FakeShardStatus = FakeShardStatus()

    /** Structured diagnostics the shard published ([dev.glassworks.shard.ShardDiagnostics]). */
    override val diagnostics: FakeShardDiagnostics = FakeShardDiagnostics()

    /** The peer values other panels publish, by default none ([FakePeerDirectory.values]). */
    override val peers: FakePeerDirectory = FakePeerDirectory("$id-peer/")

    /** How many times the shard said its entities changed. */
    public var entitiesChangedCount: Int = 0
        private set

    /** How many times the shard asked for its states to be published. */
    public var publishStatesCount: Int = 0
        private set

    /** The events the shard fired, as (object id, type), in order. Safe to read while the shard fires another. */
    public val sentEvents: MutableList<Pair<String, String>> = java.util.concurrent.CopyOnWriteArrayList()

    /** Counts the call ([entitiesChangedCount]). */
    override fun entitiesChanged() {
        synchronized(this) { entitiesChangedCount++ }
    }

    /** Counts the call ([publishStatesCount]). */
    override fun publishStates() {
        synchronized(this) { publishStatesCount++ }
    }

    /** Records the event ([sentEvents]). */
    override fun sendEvent(entity: EventEntity, type: String) {
        sentEvents += entity.objectId to type
    }

    /** `shard_<id>_<name>`, checked as the panel checks it. */
    override fun objectId(name: String): String = super.objectId(name)
}
