/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.content.Context
import android.content.SharedPreferences
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EventEntity
import java.io.File

/**
 * What the panel gives a running shard. The panel implements it, and [Shard.start] receives it.
 *
 * It holds less than a shard could reach, on purpose: no Home Assistant token, no root, no other pane's settings. That
 * keeps shards simple and stable across Glassworks releases. It isn't a security boundary: a shard runs with the same
 * access as Glassworks itself.
 *
 * Only the panel and shard-sdk-testing implement it, and later SDKs may add members here, abstract ones included. A shard
 * only calls them, so that never breaks one built against this SDK; don't implement this interface yourself.
 */
public interface ShardContext {
    /** The SDK `apiVersion` this panel implements: at least the one in the shard's manifest. */
    public val apiVersion: Int

    /** The shard's id, from its manifest. */
    public val id: String

    /** The application context. Views a shard shows get an activity context of their own ([OverlayHost], [Screensaver]). */
    public val appContext: Context

    /** The shard's own preferences file. Its settings' values live here too ([SettingsHost]). Removed with the shard. */
    public val prefs: SharedPreferences

    /** The shard's own folder in the app's private storage, for its files and caches. Removed with the shard. */
    public val files: File

    /** The shard's secrets, sealed with the panel's key and kept out of [prefs]. Removed with the shard. */
    public val secrets: SecretStore

    /** The files the shard ships to read at run time, its package's `assets/` ([ShardAssets]). */
    public val assets: ShardAssets

    /** The shard's words, in the panel's language now ([ShardEvent.LanguageChanged] says when that changes). */
    public val words: Words

    /** The panel's ESPHome device: its name, model and MAC address, as Home Assistant knows it. */
    public val device: DeviceIdentity

    /** The speaker: claim it to play over the panel's other audio, as voice and video do. */
    public val speaker: Claim

    /** The microphone: claim it before you open it. Voice's wake word lets go while a shard holds it. */
    public val microphone: Claim

    /** The camera: claim it, then analyze its frames ([ShardCamera]). Declare `camera` in your manifest's `uses`. */
    public val camera: ShardCamera

    /**
     * Panel type, colours, dimensions and ready-made views. Use on the main thread.
     * The dark fallback is for test hosts. The panel always supplies the real theme.
     */
    public val theme: ShardTheme get() = TestHostTheme(this)

    /** Overlays over the dashboard. They stay below voice, timers and the setup screens. */
    public val overlays: OverlayHost

    /** The whole screen, above the dashboard and the screensaver ([FullScreenHost]). Since `apiVersion` 2. */
    public val fullScreen: FullScreenHost

    /** Home Assistant's media players: what they play, and play, pause and skip ([MediaPlayers]). Since `apiVersion` 2. */
    public val mediaPlayers: MediaPlayers

    /** The panel's master volume. Changing it changes the panel's volume for everyone. */
    public val volume: PanelVolume

    /** The panel's own UI: its screen, voice, keys, dashboard and player ([PanelControls.listen]), and a few controls. */
    public val panel: PanelControls

    /**
     * This same shard's published `peer` value on the other Glassworks panels in this Home Assistant ([PeerDirectory]).
     * The empty fallback is for test hosts, so a shard built against an older SDK still has a context to fake; the
     * panel always supplies the real directory.
     */
    public val peers: PeerDirectory get() = object : PeerDirectory {
        override val prefix: String = "$id-peer/"
        override fun list(): List<Peer> = emptyList()
    }

    /** Offer an idle screen. The owner chooses whether to use it. */
    public val screensaver: ScreensaverHost

    /** The shard's section in the panel's settings and on the Manage page. */
    public val settings: SettingsHost

    /** The shard's one status line on the Shards page, on the panel and on Manage. Cleared when the shard stops. */
    public val status: ShardStatus

    /** Structured, redacted diagnostics this shard contributes to the Manage API ([ShardDiagnostics]). Since `apiVersion` 2. */
    public val diagnostics: ShardDiagnostics

    /**
     * An entity object id in this shard's namespace: `shard_<id>_<name>`. [name] is lowercase letters, digits and
     * underscores.
     */
    public fun objectId(name: String): String {
        require(OBJECT_NAME.matches(name)) { "an object id name is lowercase letters, digits and underscores: $name" }
        return "shard_${id}_$name"
    }

    /** The shard's [Shard.entities] changed: the panel reads them again and tells Home Assistant. Any thread. */
    public fun entitiesChanged()

    /** Some entity's state changed: the panel sends the states that did to Home Assistant. Any thread. */
    public fun publishStates()

    /** Fires one of the shard's event entities with [type], one of its event types. Any thread. */
    public fun sendEvent(entity: EventEntity, type: String)
}

private val OBJECT_NAME = Regex("^[a-z0-9_]{1,64}$")
