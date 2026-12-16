/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import dev.glassworks.frame.Frame
import dev.glassworks.frame.Input
import dev.glassworks.frame.SleepMode
import dev.glassworks.pane.PaneDefinition
import kotlin.math.roundToInt

/**
 * What this device has for the Screen settings (#471): the one answer the panel's settings and the Manage
 * page read, as [dev.glassworks.pane.CantRun] is for panes. A row shows only when the device can back it.
 */
data class ScreenHardware(
    val presence: Presence,
    val light: Boolean,
    val touch: Boolean,
    val autoRotate: Boolean = false,
    /** How the frame's screen sleeps ([Frame.sleepMode]): only one that turns Android's display off offers a black screen instead. */
    val sleepMode: SleepMode = SleepMode.LOCK,
) {

    /** Who tells the screen that someone is near. */
    sealed interface Presence {
        /**
         * The frame's own sensor. [ranged]: the person can set how far it sees ([PresenceSource.ranged]). [pane]: a
         * pane that watches for people beside a sensor that sees only a hand ([PresenceSource.seesRoom], #1922).
         */
        data class Sensor(val ranged: Boolean, val pane: Pane? = null) : Presence

        /** A pane on a device without a sensor ([PaneDefinition.givesPresence]): its section [id] and [title], and whether it's [on]. */
        data class Pane(val id: String, val title: String, val on: Boolean) : Presence

        data object None : Presence
    }

    /**
     * The Screen page offers *Screen off* ([ScreenSettings.blackSleep]): a touch screen on a frame that turns Android's
     * display off. A black screen needs a tap to end it, and a frame that always sleeps black has nothing to pick.
     */
    val blackSleepChoice: Boolean get() = touch && sleepMode == SleepMode.LOCK

    /** Someone near can wake the screen now. */
    val sensesPresence: Boolean get() = presence is Presence.Sensor || (presence as? Presence.Pane)?.on == true

    /**
     * The Log page's "Screen and sensors" line (#675), in words, with a row only for what this device has: no
     * room light without a light sensor, no one near without presence. [brightness] below 0 means the app leaves
     * the screen's brightness to Android (every frame's app can set it, so that row always shows).
     */
    fun status(near: Boolean, lux: Float, brightness: Float): String = listOfNotNull(
        if (sensesPresence) "Someone near: ${if (near) "yes" else "no"}" else null,
        if (light) "Room light: ${if (lux.isNaN()) "no reading yet" else "${lux.roundToInt()} lux"}" else null,
        "Brightness: ${if (brightness < 0f) "set by Android" else "${(brightness * 100).roundToInt()} %"}",
    ).joinToString(" · ")

    companion object {
        /**
         * [frame] on the device of [context], with its [panes] as the app has them (a pane the frame can't run is
         * already [dev.glassworks.pane.CantRun], and gives nothing). The frame's own sensor comes first, as the
         * camera pane's plan has it; a sensor that sees only a hand keeps the pane beside it (#1922).
         */
        fun of(frame: Frame, panes: List<PaneDefinition>, context: Context): ScreenHardware {
            val own = frame.presence?.takeIf { it.builtIn || it.available(context) }
            val pane = panes.firstOrNull { it.givesPresence }?.let { d -> Presence.Pane(d.id, d.switch?.title ?: d.id, d.switch?.on ?: true) }
            val presence = own?.let { Presence.Sensor(it.ranged, if (it.seesRoom) null else pane) } ?: pane ?: Presence.None
            return ScreenHardware(
                presence,
                light = frame.light?.available(context) == true,
                touch = frame.input == Input.TOUCH,
                autoRotate = canAutoRotate(frame, context),
                sleepMode = frame.sleepMode,
            )
        }

        /**
         * Whether [frame] on [context] can auto-rotate: [Frame.mayAutoRotate] and a non-stub Android accelerometer
         * (`TYPE_ACCELEROMETER` with `maximumRange > 0`, matching `WindowOrientationListener` and [ProximityPresence]).
         */
        fun canAutoRotate(frame: Frame, context: Context): Boolean = frame.mayAutoRotate && hasAccelerometer(context)

        fun hasAccelerometer(context: Context): Boolean = runCatching {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return@runCatching false
            val s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return@runCatching false
            s.maximumRange > 0f
        }.getOrDefault(false)
    }
}
