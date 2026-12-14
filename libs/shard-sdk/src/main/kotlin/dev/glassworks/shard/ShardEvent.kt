/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/**
 * Something on the panel a shard may react to, delivered to [Shard.onEvent] on any thread.
 *
 * These are the SDK's own events, kept stable across Glassworks releases; the panel's internal events can change
 * without breaking shards. Later SDKs add new kinds, so ignore the ones you don't know.
 */
public abstract class ShardEvent internal constructor() {
    /**
     * Something else holds one of the panel's shared devices, or let it go: [held].
     *
     * - [Claim.Kind.SPEAKER]: voice, an announcement, a video or another shard holds the speaker. Go quiet while it's
     *   held, as the panel's own audio does.
     * - [Claim.Kind.MICROPHONE]: another shard holds the microphone, so your [ShardContext.microphone] claim would be
     *   refused until it's let go. Voice listening for its wake word doesn't count: it lets go when a shard asks.
     *
     * Your own claims don't raise it.
     */
    public class ClaimHeld(
        /** Which device. */
        public val claim: Claim.Kind,
        /** Whether something else holds it now. */
        public val held: Boolean,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "ClaimHeld($claim, $held)"
    }

    /**
     * The panel's volume changed. Sent after [Shard.start] and on each change.
     *
     * [gain] is for audio you play on Android's media stream: 1 while that stream carries the level, the level itself
     * (0 muted) on a device whose volume is fixed. [level] is the master level itself, for audio on another stream that
     * the panel's volume doesn't reach, such as a call's: scale it by [level] yourself.
     */
    public class VolumeGain(
        /** The gain, 0 to 1, for audio on the media stream. */
        public val gain: Float,
        /** The panel's master level, 0 to 1 ([PanelVolume.level]). 0 while the panel is muted. */
        public val level: Float,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "VolumeGain($gain, level $level)"
    }

    /** The panel's language changed: [ShardContext.words] now speaks [language]. Redraw what shows text. */
    public class LanguageChanged(
        /** The new language's tag, like `de` or `pt-BR`. */
        public val language: String,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "LanguageChanged($language)"
    }

    /**
     * The owner, or Home Assistant through a `CONFIG` entity, changed one of your settings: its new value is in
     * [ShardContext.prefs] under [key].
     */
    public class SettingChanged(
        /** The setting's key ([Setting.Switch.key] and the others). */
        public val key: String,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "SettingChanged($key)"
    }

    /** The owner pressed one of your [Setting.Button]s, on the panel or on the Manage page. */
    public class ButtonPressed(
        /** The button's key ([Setting.Button.key]). */
        public val key: String,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "ButtonPressed($key)"
    }

    /**
     * Home Assistant connected to the panel's ESPHome device. [authenticated]: over the encrypted API with the key Home
     * Assistant provisioned, which proves it's that Home Assistant.
     */
    public class HomeAssistantConnected(
        /** Whether the connection uses the provisioned API key. */
        public val authenticated: Boolean,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "HomeAssistantConnected($authenticated)"
    }
}
