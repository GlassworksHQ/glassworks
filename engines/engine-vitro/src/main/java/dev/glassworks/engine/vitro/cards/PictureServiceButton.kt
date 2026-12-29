/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.view.Gravity
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.FlexMinWidth
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject

/**
 * A picture-elements `service-button` (`hui-service-button-element`, frontend 20261125.5, #3332): an
 * `ha-call-service-button` whose label is the element's `title` (nothing without one). That is a plain
 * `ha-progress-button`, which is a 40 px `ha-button` in the primary color.
 *
 * A tap calls `<domain>.<service>` from `action` (else `service`), with `data` (else `service_data`). The target is
 * `target`, else the `entity_id`, `label_id`, `floor_id`, `device_id` and `area_id` that data holds. HA reads those
 * target keys from `service_data ?? data` instead, the other way round from the data it sends: with both set, its
 * target and data disagree. Vitro keeps to one of them for both (#3404 review).
 *
 * While the call runs, the button is an accent one with a spinner in place of its label, and takes no taps. When the
 * call ends, it turns green with a check (`actionSuccess`), or red with an octagram (`actionError`), in white, for 2 s.
 * Each result's own timer clears the result, as HA's `setTimeout` does.
 */
@SuppressLint("ViewConstructor")
internal class PictureServiceButton(private val ctx: VitroCardContext, raw: JSONObject) : FrameLayout(ctx.context), FlexMinWidth {
    // ha-button's `.button { text-wrap: wrap }` wraps the title over the element's inherited `white-space: nowrap`: on a
    // card too narrow for it, its lines break between words in the room the floorplan gives it ([FloorplanLayout]).
    private val button = HaButton(ctx, accent = false, wraps = true)
    private val resultIcon = MdiIconView(ctx.context).apply { visibility = GONE }
    private val call: List<String> = (raw.text("action") ?: raw.text("service")).orEmpty().split(".").take(2)
    private val data: JSONObject? = raw.optJSONObject("data") ?: raw.optJSONObject("service_data")
    private val target: JSONObject = raw.optJSONObject("target") ?: JSONObject().also { t ->
        for (key in TARGET_KEYS) data?.opt(key)?.takeIf { it != JSONObject.NULL }?.let { t.put(key, it) }
    }
    private var progress = false
    private var result: Boolean? = null
    /** The pending 2 s reset of the shown result: a new result replaces it, so it lasts its full 2 s. */
    private var clearResult: Runnable? = null

    init {
        val title = raw.text("title")
        button.setLabel(title.orEmpty())
        // HA's button without a title has no text and no aria-label, so no name. TalkBack needs one: HA's own words for
        // the action, as its picture-elements tooltips say them ("Perform action light.turn_on"). Nothing drawn changes.
        if (title == null) button.contentDescription = HaText.ui("ui.panel.lovelace.cards.picture-elements.perform_action", "name" to call.joinToString("."))
        // ha-progress-button's `ha-button { width: 100% }`: the pill is as wide as the element ([FloorplanLayout]); without
        // a width from it, as wide as its title.
        addView(button, LayoutParams(LayoutParams.MATCH_PARENT, ctx.px(40f), Gravity.CENTER_VERTICAL))
        // `.progress`: a box over the whole button, its icon centered (ha-svg-icon's 24 px) in `--white-color`.
        ctx.onColors(resultIcon) { resultIcon.tintColor = ctx.liveColor("white-color") }
        addView(resultIcon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        // The button's wrapped lines spill out of its 40 px pill unclipped (`overflow: visible`): nothing between it and
        // the card clips them, as HA's card clips at its own edge only.
        clipChildren = false
        clipToPadding = false
        button.setGuardedClickListener { press() }
    }

    /**
     * As tall as the button's lines when they spill past its 40 px pill, the pill centred on them: HA's label is still
     * in ha-button, so a tap on a spilled line reaches the element's action. The floorplan places this box by its
     * middle, the pill's, so nothing moves.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val lines = button.labelView.measuredHeight
        if (lines > measuredHeight) setMeasuredDimension(measuredWidth, lines)
    }

    private val hit = android.graphics.Rect()
    private val scratch = android.graphics.Rect()

    /**
     * A tap on the label's box or the pill presses the pill ([TouchDelegate]): its ripple stays on the pill, as HA's
     * `.button` box takes `:active`. A tap beside the label in a spilled line's row, past the label's box, hits nothing.
     */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val label = button.labelView
        val l = button.left + label.left
        val t = button.top + label.top
        scratch.set(l, t, l + label.width, t + label.height)
        scratch.union(button.left, button.top, button.right, button.bottom)
        // A new delegate only when the area moves: layout passes allocate nothing otherwise.
        if (scratch != hit) {
            hit.set(scratch)
            touchDelegate = android.view.TouchDelegate(android.graphics.Rect(hit), button)
        }
    }

    /** Its widest word with the button's padding: how narrow the floorplan may make it ([FloorplanLayout]). */
    override fun minContentWidth(): Int = button.minContentWidth()

    private fun press() {
        // `:host([progress]) { pointer-events: none }`.
        if (progress || call.size < 2) return
        progress = true
        render()
        ctx.callServiceThen(call[0], call[1], data, target) { ok ->
            progress = false
            result = ok
            render()
            // HA's `_setResult` leaves the previous timer running, which cuts a second result short; Vitro gives
            // each result its whole 2 s.
            clearResult?.let { removeCallbacks(it) }
            clearResult = guardedRunnable("tick") {
                clearResult = null
                result = null
                render()
            }.also { postDelayed(it, RESULT_MS) }
        }
    }

    private fun render() {
        val shown = result
        val variant = when {
            shown == true -> "success"
            shown == false -> "danger"
            progress -> "primary"
            else -> null
        }
        button.setProgressLook(variant, resultShown = shown != null, loading = progress)
        if (shown == null) {
            resultIcon.visibility = GONE
        } else {
            resultIcon.setIcon(if (shown) "mdi:check-bold" else "mdi:alert-octagram", ctx.liveColor("white-color"))
            resultIcon.visibility = VISIBLE
        }
    }

    internal companion object {
        /** `_setResult`'s 2 s. */
        const val RESULT_MS = 2_000L
        private val TARGET_KEYS = listOf("entity_id", "label_id", "floor_id", "device_id", "area_id")
    }
}
