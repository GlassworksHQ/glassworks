/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import org.json.JSONObject

private const val DEFAULT_VOLUME_STEP = 5.0

/**
 * HA's `hui-media-player-volume-buttons-card-feature` (HA 2026.10, 2026.11, and 2026.12; 2026.11 added
 * `.label = formatEntityAttributeName(stateObj, "volume_level")`):
 * `ha-control-number-buttons` (`0..100`, `step = config.step ?? 5`, `unit = "%"`) plus optional mute
 * button (`show_mute_button ?? true`, requires `VOLUME_MUTE`), calling `media_player.volume_set` and
 * `media_player.volume_mute`. Quick presses accumulate via [PendingValueSync] from the value just asked for.
 */
internal fun TileCardView.buildMediaPlayerVolumeButtonsFeature(cfg: JSONObject?, entityId: String): View {
    val ctx = cardContext
    val showMute = cfg?.opt("show_mute_button") != false
    val step = (cfg?.opt("step") as? Number)?.toDouble()?.takeIf { it.isFinite() && it > 0.0 } ?: DEFAULT_VOLUME_STEP

    fun shown(s: EntityState?): Boolean =
        s != null && s.domain == "media_player" && supports(s, MEDIA_VOLUME_SET)

    fun volumePct(s: EntityState): Double? =
        (s.attributes["volume_level"] as? Number)?.toDouble()?.takeIf { it.isFinite() }?.let { Math.round(it * 100.0).toDouble() }

    val sync = PendingValueSync()
    var target: Double? = null
    var show: (EntityState?) -> Unit = {}

    fun resync() {
        val s = ctx.store[entityId]
        target = s?.let(::volumePct)
        show(s)
    }

    fun send(s: EntityState, pct: Double) {
        val clamped = pct.coerceIn(0.0, 100.0)
        val level = clamped / 100.0
        target = clamped
        show(s)
        sync.run({ answered ->
            ctx.callOptimistic(
                s.copy(attributes = s.attributes + ("volume_level" to level)),
                "media_player",
                "volume_set",
                JSONObject().put("entity_id", entityId).put("volume_level", level),
                answered = answered,
            )
        }, ::resync)
    }

    val buttons = ControlNumberButtons(ctx) { sign ->
        val s = ctx.store[entityId]?.takeIf { it.state != "unavailable" && shown(it) } ?: return@ControlNumberButtons
        val next = Math.round(((target ?: 0.0) + sign * step) / step) * step
        send(s, ClimateTargets.roundToStep(next, step).coerceIn(0.0, 100.0))
    }
    val mute = ButtonGroup(ctx, absorbDisabled = true, guardTap = true)
    val bar = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(buttons, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        addView(mute, LinearLayout.LayoutParams(ctx.px(FEATURE_HEIGHT_CSS), MATCH_PARENT).apply { marginStart = ctx.px(12f) })
    }

    show = { s ->
        val visible = shown(s)
        bar.visibility = if (visible) VISIBLE else GONE
        if (s != null && visible) {
            val unavailable = s.state == "unavailable"
            val v = target
            buttons.bind(
                HaDisplay.attributeName(s, "volume_level"),
                v,
                v?.let { HaFormat.formatNumber(EntityRowControls.jsNumberText(it)) },
                "%",
                0.0,
                100.0,
                unavailable,
            )
            val muted = s.attributes["is_volume_muted"] == true
            mute.visibility = if (showMute && supports(s, MEDIA_VOLUME_MUTE)) VISIBLE else GONE
            mute.bind(
                listOf(
                    GroupButton(
                        key = "mute",
                        icon = if (muted) "mdi:volume-off" else "mdi:volume-high",
                        label = HaText.ui(if (muted) "ui.card.media_player.media_volume_unmute" else "ui.card.media_player.media_volume_mute"),
                        disabled = unavailable,
                    ) {
                        ctx.store[entityId]?.takeIf { it.state != "unavailable" }?.let { cur ->
                            ctx.callService(
                                "media_player",
                                "volume_mute",
                                JSONObject().put("entity_id", entityId).put("is_volume_muted", cur.attributes["is_volume_muted"] != true),
                                null,
                            )
                        }
                    },
                ),
            )
        }
    }

    renewingSubscription {
        {
            sync.reset()
            resync()
        }
    }

    featureBinders += { s ->
        if (s == null) sync.reset()
        if (sync.synced) target = s?.let(::volumePct)
        show(s)
    }

    return bar
}
