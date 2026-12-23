/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.media.MediaCodecList
import android.os.Build
import android.view.TextureView
import android.view.View
import dev.glassworks.engine.vitro.camera.CameraFitFrame
import dev.glassworks.engine.vitro.cards.CameraStreamBadge
import java.util.Locale

/**
 * What a Vitro camera's player views show, said when a device step gives up waiting for its stream (#2880,
 * [CameraTalkStep]). The views alone tell apart why a stream shows no picture:
 * - No frame at all: the feed never opened a player.
 * - A frame with a `TextureView` that has no surface: the player can't draw.
 * - A `TextureView` at alpha 0: no first frame yet ([dev.glassworks.engine.vitro.camera.HlsCameraStream] keeps its
 *   output clear until one).
 * - A `TextureView` at alpha 1 under a badge that still says connecting: frames came, and the feed doesn't count them
 *   as drawn (off screen or inactive).
 *
 * A frame's own alpha is the feed's plan: 1 for the stream it shows, 0 for one loading beside it. With a surface and
 * no first frame, [decoders] names the H.264 decoders the device offers. Read only, on the main thread; nothing here
 * judges a screen.
 */
internal object CameraSheetState {
    fun describe(views: List<View>): String {
        val badge = views.filterIsInstance<CameraStreamBadge>().firstOrNull()
        val badgeSays = badge?.let { "badge \"${it.contentDescription}\"" + if (it.isShown) "" else " (not shown)" } ?: "no badge"
        val frames = views.filterIsInstance<CameraFitFrame>()
        if (frames.isEmpty()) return "$badgeSays; no player view"
        return badgeSays + frames.joinToString("") { "; ${frame(it)}" }
    }

    private fun frame(f: CameraFitFrame): String {
        val window = when (f.windowVisibility) {
            View.VISIBLE -> "visible"
            View.INVISIBLE -> "invisible"
            else -> "gone"
        }
        val where = "${f.width}x${f.height}, ${if (f.isShown) "shown" else "not shown"}, window $window" +
            if (f.isAttachedToWindow) "" else ", detached"
        val players = (0 until f.childCount).map { f.getChildAt(it) }.joinToString(", ") { v ->
            when (v) {
                is TextureView -> "TextureView surface ${if (v.isAvailable) "yes" else "no"}, alpha ${a(v.alpha)}, ${v.width}x${v.height}"
                else -> "${v.javaClass.simpleName} alpha ${a(v.alpha)}"
            }
        }.ifEmpty { "no player" }
        return "frame alpha ${a(f.alpha)} ($where): $players"
    }

    private fun a(alpha: Float) = String.format(Locale.ROOT, "%.2f", alpha)

    /** One decoder as [decoders] names it: its name, and what Android says it is (API 29+). */
    data class Decoder(val name: String, val hardware: Boolean?, val softwareOnly: Boolean?, val alias: Boolean?)

    /**
     * The H.264 decoders this device advertises ([MediaCodecList.REGULAR_CODECS]), in Android's order, which is the
     * order a player tries them in: when a stream fetches and buffers but never draws a first frame, which decoder it got.
     */
    fun avcDecoders(): List<Decoder> = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals("video/avc", ignoreCase = true) } }
            .map { c ->
                if (Build.VERSION.SDK_INT >= 29) Decoder(c.name, c.isHardwareAccelerated, c.isSoftwareOnly, c.isAlias)
                else Decoder(c.name, null, null, null)
            }
    }.getOrDefault(emptyList())

    /** [list] as a timeout message says it. */
    fun decoders(list: List<Decoder>): String {
        if (list.isEmpty()) return "H.264 decoders: none"
        return "H.264 decoders: " + list.joinToString(", ") { d ->
            val kind = listOfNotNull(
                d.hardware?.let { if (it) "hardware" else "not hardware" },
                d.softwareOnly?.takeIf { it }?.let { "software only" },
                d.alias?.takeIf { it }?.let { "alias" },
            )
            if (kind.isEmpty()) d.name else "${d.name} (${kind.joinToString(", ")})"
        }
    }
}
