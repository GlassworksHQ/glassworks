/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.camera

import dev.glassworks.pane.SettingsItem

/** What the camera is and how fast it runs, for the page's Camera tile: [CameraHub] on a device. */
interface CameraFacts {
    enum class Lens {
        FRONT, BACK, EXTERNAL;

        val word get() = when (this) {
            FRONT -> cameraText("camera.lens.front")
            BACK -> cameraText("camera.lens.back")
            EXTERNAL -> cameraText("camera.lens.external")
        }
    }

    /** The camera the panel opens; null until the device says. */
    val lens: Lens?

    /** Frames a second asked of the camera now: 0 while nothing asks, null for the camera's own rate. */
    fun frameRate(): Int?

    /** Android lists the camera, but it only ever failed in this run of the app ([NeverWorked]). */
    val neverWorked: Boolean get() = false
}

/** What the camera's page reads from the running pane: [CameraPane] on a device. */
interface CameraReadout {
    /** The pane's state now, without [CameraReading.address]: cheap, read every couple of seconds. */
    fun reading(): CameraReading

    /** The panel's address and the stream's URLs: read once per page, not on every [reading]. */
    fun address(): StreamAddress? = null
}

/** The running camera pane as its page reads it ([CameraPane.reading]). Times are time of day, in ms. */
data class CameraReading(
    val use: CameraUse,
    val privacy: Boolean,
    /** The stream is on and allowed (Presence + camera). */
    val onvif: Boolean,
    val signedIn: Boolean,
    val running: Boolean,
    val problem: String?,
    /** Presence is watching (the camera is open for it). */
    val detecting: Boolean,
    val near: Boolean?,
    val nearSince: Long?,
    /** Images are leaving now (the privacy indicator). */
    val leaving: Boolean,
    val lastStill: Long?,
    /** The stream's ports are open. */
    val streaming: Boolean,
    /** One address per playing session: the same viewer twice is two. */
    val watchers: List<String>,
    val address: StreamAddress? = null,
    val lens: CameraFacts.Lens? = null,
    /** Frames a second asked of the camera: 0 while nothing asks, null for the camera's own rate. */
    val frameRate: Int? = 0,
    /** The stream's size on this camera, or why it can't stream. */
    val streamFit: StreamFit = StreamFit.Size(CameraHub.WIDTH, CameraHub.HEIGHT),
)

/**
 * The words on the camera's page (#117's approved design), from a [CameraReading]. [time] writes a time
 * of day ("14:31"). No credentials, no tokens: only the panel's own address and ports.
 */
object CameraPage {

    enum class Tone { OK, QUIET, PROBLEM }

    /** The status line under the heading. */
    fun status(r: CameraReading): Pair<String, Tone> = when {
        !r.running -> cameraText("camera.status.stopped") to Tone.QUIET
        r.problem == CameraPane.NOT_ALLOWED -> "$NOT_ALLOWED_LINE." to Tone.PROBLEM
        r.problem == CameraPane.STREAM_FAILED -> cameraText("camera.status.ports") to Tone.PROBLEM
        r.problem != null -> r.problem to Tone.PROBLEM
        r.privacy -> cameraText("camera.status.privacy") to Tone.QUIET
        r.onvif && r.streamFit is StreamFit.Refused -> cameraText("camera.status.streamOff", "reason" to r.streamFit.detail()) to Tone.PROBLEM
        r.onvif && !r.signedIn -> NO_SIGN_IN to Tone.PROBLEM
        r.watchers.isNotEmpty() -> cameraText("camera.status.streaming", "count" to r.watchers.size) to Tone.OK
        r.leaving -> cameraText("camera.status.sending") to Tone.OK
        !r.detecting -> cameraText("camera.status.sensor") to Tone.QUIET
        r.use == CameraUse.PRESENCE -> cameraText("camera.status.presence") to Tone.OK
        else -> cameraText("camera.status.camera") to Tone.OK
    }

    /** Presence, the camera (which one, and its frame rate) and images out. */
    fun tiles(r: CameraReading, time: (Long) -> String): List<SettingsItem.Tile> {
        // Presence isn't watching. On a frame with a presence sensor of its own the camera stays closed for
        // presence (!detecting) but can still take a still for Home Assistant; that frame doesn't exist yet,
        // and the generic frame's page should then say so here.
        val closed = !r.running || r.privacy || r.problem == CameraPane.NOT_ALLOWED || !r.detecting
        val presence = when {
            closed -> SettingsItem.Tile(cameraText("camera.tiles.presence"), "—", detail = cameraText("camera.tiles.idle"))
            r.near == true -> SettingsItem.Tile(cameraText("camera.tiles.presence"), cameraText("camera.tiles.someone"), detail = r.nearSince?.let { cameraText("camera.tiles.nearSince", "time" to time(it)) } ?: cameraText("camera.tiles.near"))
            r.near == false -> SettingsItem.Tile(cameraText("camera.tiles.presence"), cameraText("camera.tiles.nobody"), detail = r.nearSince?.let { cameraText("camera.tiles.since", "time" to time(it)) } ?: "")
            else -> SettingsItem.Tile(cameraText("camera.tiles.presence"), "—", detail = cameraText("camera.tiles.starting"))
        }
        // Which camera and how fast it runs (the approved design); open, closed and why are on the status line.
        val rate = r.frameRate
        val camera = SettingsItem.Tile(
            cameraText("camera.title"), r.lens?.word ?: "—",
            detail = when {
                closed && r.watchers.isEmpty() -> cameraText("camera.tiles.unused")
                rate == null -> cameraText("camera.tiles.rate")
                rate == 0 -> cameraText("camera.tiles.unused")
                else -> cameraText("camera.tiles.fps", "rate" to rate)
            },
        )
        val out = when {
            r.watchers.isNotEmpty() -> SettingsItem.Tile(cameraText("camera.tiles.out"), cameraText("camera.tiles.now"), detail = cameraText("camera.tiles.watching", "count" to r.watchers.size))
            r.leaving -> SettingsItem.Tile(cameraText("camera.tiles.out"), cameraText("camera.tiles.now"), detail = cameraText("camera.tiles.still"))
            r.use == CameraUse.PRESENCE || r.privacy -> SettingsItem.Tile(cameraText("camera.tiles.out"), cameraText("camera.tiles.none"), detail = if (r.privacy) cameraText("camera.tiles.privacy") else cameraText("camera.use.presence"))
            r.lastStill != null -> SettingsItem.Tile(cameraText("camera.tiles.out"), cameraText("camera.tiles.none"), detail = cameraText("camera.tiles.last", "time" to time(r.lastStill)))
            else -> SettingsItem.Tile(cameraText("camera.tiles.out"), cameraText("camera.tiles.none"), detail = cameraText("camera.tiles.noneYet"))
        }
        return listOf(presence, camera, out)
    }

    /** Why the stream can't be on now, or null when it can: privacy first, then the use, then the camera ([fit]). */
    fun streamRefusal(privacy: Boolean, use: CameraUse, fit: StreamFit): String? = when {
        privacy -> PRIVACY_ON
        use == CameraUse.PRESENCE -> NEEDS_CAMERA
        fit is StreamFit.Refused -> "${fit.detail()}."
        else -> null
    }

    /** The stream switch's line: why it can't be on, or what it is for. */
    fun streamDetail(privacy: Boolean, use: CameraUse, fit: StreamFit): String =
        streamRefusal(privacy, use, fit) ?: cameraText("camera.stream.detail")

    /** The user name, never the password: no surface shows that. */
    fun signIn(signIn: Pair<String, String>?): String =
        signIn?.let { cameraText("camera.stream.set", "user" to it.first) } ?: SIGN_IN_NOT_SET

    fun address(a: StreamAddress?): String =
        a?.let { cameraText("camera.stream.ports", "host" to it.host, "rtsp" to it.rtspPort, "onvif" to it.onvifPort) } ?: cameraText("camera.stream.noAddress")

    fun stream(r: CameraReading): String = when (val fit = r.streamFit) {
        is StreamFit.Refused -> cameraText("camera.stream.none")
        is StreamFit.Size -> r.address?.let { "${it.stream} · H.264 · ${fit.width} × ${fit.height}" + if (r.streaming) "" else cameraText("camera.stream.closed") } ?: "—"
    }

    fun device(r: CameraReading): String = r.address?.device?.let { it + if (r.streaming) "" else cameraText("camera.stream.closed") } ?: "—"

    fun watching(r: CameraReading): String = when {
        !r.streaming -> cameraText("camera.stream.off")
        r.watchers.isEmpty() -> cameraText("camera.tiles.nobody")
        else -> r.watchers.distinct().joinToString(" · ")
    }

    val NOT_ALLOWED_LINE: String get() = cameraText("camera.permission")
    val NEEDS_CAMERA: String get() = cameraText("camera.stream.needs")
    val PRIVACY_ON: String get() = cameraText("camera.privacy.on")
    val SIGN_IN_NOT_SET: String get() = cameraText("camera.stream.notSet")
    val NO_SIGN_IN: String get() = cameraText("camera.stream.missing")
    val PRIVACY_DETAIL: String get() = cameraText("camera.privacy.detail")
}
