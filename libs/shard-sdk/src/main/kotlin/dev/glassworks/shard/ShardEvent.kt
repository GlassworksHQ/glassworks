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
     * - [Claim.Kind.CAMERA]: another shard holds the camera, so yours would be refused until it's let go. For the
     *   shard that holds it, [held] true means the camera stopped sending frames (another app took it, or it failed)
     *   while it keeps its claim, and false that they came back.
     *
     * Your own claims don't raise it, but for the camera's frames stopping and coming back while you hold it.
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

    /** The screen turned on or off ([PanelEventKind.SCREEN]). A screen whose light went out to sleep counts as off. */
    public class ScreenChanged(
        /** Whether the screen is on now. */
        public val isOn: Boolean,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "ScreenChanged($isOn)"
    }

    /**
     * Someone came near the panel, or nobody is near any more ([PanelEventKind.PRESENCE]), as its presence sensor
     * says. Only on a panel that has one.
     */
    public class PresenceChanged(
        /** Whether someone is near now. */
        public val near: Boolean,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "PresenceChanged($near)"
    }

    /** The panel's voice assistant changed what it's doing ([PanelEventKind.VOICE]). */
    public class VoiceChanged(
        /** What it does now. */
        public val state: VoiceState,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "VoiceChanged($state)"
    }

    /**
     * Someone pressed one of the panel's keys ([PanelEventKind.KEYS]). The panel still does what the key does; this
     * only tells you. Keys are named as their Home Assistant events are: `button_1` to `button_4` and `screen` on the
     * Shelly Wall Display XL, `base_button_1` and on for an Aqara S1 Plus wall base's keys. Other panels have none.
     */
    public class KeyPressed(
        /** Which key. */
        public val key: String,
        /** How it was pressed. */
        public val press: KeyPress,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "KeyPressed($key, $press)"
    }

    /**
     * The dashboard shows another view ([PanelEventKind.VIEW]): someone tapped to it, or something showed it
     * ([PanelControls.showView]). [path] is the dashboard and the view, such as `/lovelace/kitchen`: no address, no
     * query. Only dashboards' views; the panel says nothing while other pages show.
     */
    public class ViewChanged(
        /** The view's path. */
        public val path: String,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "ViewChanged($path)"
    }

    /**
     * What the panel's own player plays changed ([PanelEventKind.NOW_PLAYING]): music the panel plays itself (Music
     * Assistant, AirPlay) or Home Assistant's media player on the panel. The text is null where the player doesn't
     * know it.
     */
    public class NowPlaying(
        /** Playing, paused or nothing. */
        public val state: PlaybackState,
        /** The track's title. */
        public val title: String?,
        /** Its artist. */
        public val artist: String?,
        /** Its album. */
        public val album: String?,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "NowPlaying($state, $title, $artist, $album)"
    }

    /**
     * Someone made a deliberate gesture on the touchscreen ([PanelEventKind.GESTURES]). The dashboard got the touches
     * too; this only tells you. Not sent for the touch that wakes the screen or ends the screensaver, for one on
     * a shard's card, nor while setup, the settings menu, a pane's card or an urgent shard card is in front.
     *
     * The first [PanelControls] control you use right after it, within two seconds, answers the person, so it doesn't
     * count toward that control's limit a minute.
     */
    public class GestureMade(
        /** Which gesture. */
        public val gesture: TouchGesture,
    ) : ShardEvent() {
        /** A short description, for logs. */
        override fun toString(): String = "GestureMade($gesture)"
    }
}
