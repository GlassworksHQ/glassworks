/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/**
 * The panel's own UI, for a shard: what it does ([listen] for the [ShardEvent]s it raises) and a few things a shard
 * may ask of it ([ShardContext.panel]). The panel implements it.
 *
 * Controls move only the panel's own screen, never Home Assistant's state. Each returns false, and does nothing, when
 * the panel says no: the shard asked too often (each control has its own limit a minute), the panel can't do it now,
 * or something the person or Home Assistant put in front matters more (setup, the settings menu, an urgent card
 * that isn't yours, a screen Home Assistant turned off). The panel's log names the shard behind each one. Any thread.
 *
 * A control that answers a person's gesture ([ShardEvent.GestureMade]) doesn't count toward its limit.
 */
public interface PanelControls {
    /**
     * The panel's latest room light, or null without a light sensor. Reading it starts no listener.
     * Use `context.panel.roomLight?.lux` for a screensaver's first frame. Since `apiVersion` 2.
     */
    public val roomLight: PanelLight? get() = null

    /**
     * Asks for the panel's events of these [kinds]: from now on [Shard.onEvent] hears them, and the current value of
     * each that has one right away (all but [PanelEventKind.KEYS] and [PanelEventKind.GESTURES]). Replaces the kinds asked for before; an empty set
     * stops them. The panel does no work for a kind no shard listens to, so ask only for what you use.
     */
    public fun listen(kinds: Set<PanelEventKind>)

    /**
     * Wakes the screen as a touch would, and keeps it on until [letScreenSleep], until the shard stops, or for ten
     * minutes, whichever comes first. False when a touch wouldn't wake it now either (Home Assistant turned the screen
     * off), or when the panel says no. At most six a minute.
     */
    public fun wakeScreen(): Boolean

    /** Lets go of [wakeScreen]: the screen sleeps when the panel's own idle timeout says so. It never turns it off. */
    public fun letScreenSleep()

    /**
     * Shows a view of one of the dashboards in the panel's own Home Assistant, in place, like tapping a link to it:
     * [path] is the dashboard and the view, such as `/lovelace/kitchen` or `/dashboard-hall/0`. Only dashboards:
     * anything else (Home Assistant's settings, its developer tools, another site), a query, a fragment, `..` or an
     * escaped character is refused. The panel's dashboard setting doesn't change: a reload shows it again. At most six
     * a minute.
     */
    public fun showView(path: String): Boolean

    /**
     * Starts a voice turn, as tapping the microphone does: Assist listens and the person sees it. False when voice is
     * off or busy, the microphone is muted or held (by a shard too, this one included), or the panel says no. At most
     * two a minute.
     */
    public fun startVoiceTurn(): Boolean
}

/**
 * One snapshot from the current run of the panel's light sensor. Both values are null before its first reading.
 * @property lux Ambient light in lux. Zero means darkness.
 * @property ageMillis Milliseconds since the panel received the reading, including time asleep. A sensor that
 * reports only changes can keep the same reading for hours in steady light.
 */
public class PanelLight(public val lux: Float?, public val ageMillis: Long?)

/** A kind of the panel's own events a shard can [PanelControls.listen] for. Later SDKs may add kinds. */
public enum class PanelEventKind {
    /** [ShardEvent.ScreenChanged]. */
    SCREEN,

    /** [ShardEvent.PresenceChanged], on a panel with a presence sensor. */
    PRESENCE,

    /** [ShardEvent.VoiceChanged]. */
    VOICE,

    /** [ShardEvent.KeyPressed], on a panel with keys. */
    KEYS,

    /** [ShardEvent.ViewChanged]. */
    VIEW,

    /** [ShardEvent.NowPlaying]. */
    NOW_PLAYING,

    /** [ShardEvent.GestureMade], on a panel with a touchscreen. Since `apiVersion` 2. */
    GESTURES,
}

/** What the panel's voice assistant is doing ([ShardEvent.VoiceChanged]). Later SDKs may add states. */
public enum class VoiceState {
    /** Nothing: waiting for its wake word or a tap, off, or after an error. */
    IDLE,

    /** Hearing the person. */
    LISTENING,

    /** Home Assistant works out the answer. */
    THINKING,

    /** Saying the answer. */
    SPEAKING,
}

/** How a key was pressed ([ShardEvent.KeyPressed]). Later SDKs may add kinds. */
public enum class KeyPress {
    /** Once. */
    SINGLE,

    /** Twice in a row. */
    DOUBLE,

    /** Three times in a row. */
    TRIPLE,

    /** Held. */
    LONG,

    /** Let go after [LONG], on keys that say so. */
    RELEASE,
}

/** What the panel's own player does ([ShardEvent.NowPlaying]). */
public enum class PlaybackState {
    /** Nothing plays. */
    IDLE,

    /** Playing. */
    PLAYING,

    /** Paused. */
    PAUSED,
}
