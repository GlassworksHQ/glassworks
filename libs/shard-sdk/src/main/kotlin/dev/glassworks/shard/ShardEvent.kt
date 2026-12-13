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
     * Something else holds the panel's speaker (voice, an announcement, a video), or let it go: [held]. Go quiet while
     * it's held, as the panel's own audio does. Your own [ShardContext.speaker] claim doesn't raise this.
     */
    public class SpeakerHeld(
        /** Whether something else holds the speaker now. */
        public val held: Boolean,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "SpeakerHeld($held)"
    }

    /**
     * The gain, 0 to 1, to apply to your own audio under the panel's volume: 1 while Android's media volume carries the
     * level, the level itself (0 muted) on a device whose volume is fixed. Sent after [Shard.start] and on each change.
     */
    public class VolumeGain(
        /** The gain, 0 to 1. */
        public val gain: Float,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "VolumeGain($gain)"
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
