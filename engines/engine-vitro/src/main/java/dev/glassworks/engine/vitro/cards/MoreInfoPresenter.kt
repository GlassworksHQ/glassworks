/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** Why an admin's hold on a favorite (a cover's position, a light's color) opens HA's own dialog, for the log. */
internal const val EDITS_FAVORITES = "favorites (edit mode)"

/**
 * The sheet's body padding around a dialog's content ([MoreInfoSheet]). The History tab has its own (8 px over, 24
 * under, no sides), whatever the domain.
 */
internal enum class MoreInfoPadding {
    /** A camera's picture and controls occupy the full width. */
    CAMERA,

    /** A control view of the sheet's own: 24 px sides, 8 px over and 24 under (4 and 12 on a compact panel). */
    CONTROL,

    /** HA's `.content` around a dialog drawn from HA's own parts (the vacuum's, the alarm's modes): 24 px all round. */
    CONTENT,

    /** An update's dialog: 24 px over, its own sides, and its sticky footer in the bottom's place. */
    UPDATE,

    /** HA's default dialog (the state row, the history, the Activity section): 24 px over and under, no sides. */
    SENSOR,
}

/**
 * What the More Info sheet draws for a set of domains, and when it leaves the dialog to HA's frontend instead. Every
 * presenter is one line in [MoreInfoPresenters]; a domain without one gets HA's default dialog.
 */
internal interface MoreInfoPresenter {
    /** The entity domains this presenter draws. A domain has one presenter at most. */
    val domains: Set<String>

    val padding: MoreInfoPadding get() = MoreInfoPadding.CONTROL

    /** The header's History button (HA's `_shouldShowHistory`, when HA has a history or a logbook to show). */
    val hasHistoryTab: Boolean get() = true

    /** Recheck the route when a reading or list can change it without changing the feature bits. */
    val recheckOnUpdate: Boolean get() = false

    /**
     * Why HA's frontend shows this entity's dialog instead of the sheet ([MoreInfoRoute.handOff]), or null when the
     * sheet draws it as HA does. [state] is null before the entity has one. The default is what every dialog the sheet
     * draws passes ([MoreInfoRoute.entityGap]: a custom more-info element); an override checks
     * [MoreInfoRoute.customUi] too, first.
     */
    fun handOff(entityId: String, state: EntityState?): String? =
        MoreInfoRoute.entityGap(state)

    /**
     * [handOff], for a presenter that also decides by what the connection of [store] has learned about the entity
     * (a camera's `camera/capabilities`). [store] is null where there's none to ask.
     */
    fun handOff(entityId: String, state: EntityState?, store: EntityStore?): String? = handOff(entityId, state)

    /** Adds the dialog's views to [host]'s body, for [entityId] as [initial] has it, and returns what follows it. */
    fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding
}

/** A mounted dialog: the sheet hands it each new state, the reconnect, and its close. Main thread. */
internal fun interface MoreInfoBinding {
    /** The entity's state now (null: none yet), on every change and on the sheet's 30 s clock tick. */
    fun bind(state: EntityState?)

    /** The connection to HA came back. */
    fun onReconnected() {}

    /** A state [state] delivered at [seenVersion] before [liveVersion]: cancel earlier edits without drawing it. */
    fun onSuperseded(state: EntityState?, seenVersion: Long, liveVersion: Long) {}

    /** The sheet closes, or draws its body again (the History button): stop what runs. */
    fun release() {}
}

/**
 * A binding whose first non-null state supplies everything a fresh mount would. Other dialogs need that state
 * at mount time, e.g. for the default dialog's Activity section or the legacy cover's choice of buttons.
 */
internal fun interface LateStateBinding : MoreInfoBinding

/** What a [MoreInfoPresenter] gets from the sheet: its context, sizes and body, and what it can do to the sheet. */
internal interface MoreInfoHost {
    /**
     * The light dialog's main control changed (`light-main-control-changed`): more-info-content's member tiles take the
     * matching feature ([MoreInfoMembers]).
     */
    fun lightMainControl(mode: LightMode) {}

    val ctx: VitroCardContext

    /** What the dialog follows until it closes, whichever of its views shows. */
    val follows: MoreInfoFollows

    /** The 45vh controls, limited to 200–320 CSS pixels, in device pixels. */
    val controlHeightPx: Int

    /** Space for controls between the body's left and right padding, in device pixels. */
    val contentWidthPx: Int

    /** Adjust mounted controls before the resized sheet measures them. Cleared with the body. */
    fun onResize(resize: () -> Unit)

    /** A compact landscape wall panel (the S1 Plus is 480 dp tall): smaller controls, tighter gaps. */
    val compact: Boolean

    /** The big vertical pill's size (dp). */
    val pillW: Float
    val pillH: Float

    /** A light's color wheel and a thermostat's dial (dp). */
    val wheelDp: Float
    val dialDp: Float

    /** The gap over a control, over its dock, and over a dial (dp). */
    val controlGap: Float
    val dockGap: Float
    val dialGap: Float

    /** The scrolling body the dialog's views go in, a vertical [LinearLayout]. */
    val body: LinearLayout

    /** Set the camera dialog's width and return the maximum picture height in device pixels. */
    fun cameraBounds(aspect: Float, microphone: Boolean): Int

    /** The camera dialog's width before the browser snaps its edges ([centeredWidthPx]), in device pixels; 0 when the sheet sets none. */
    val dialogWidthPx: Float get() = 0f

    /** How far the exact right (or on a right-to-left page left) side of a dialog in the middle is from the px it's drawn at. */
    val dialogEndFraction: Float get() = 0f

    /** `ha-adaptive-dialog`'s bottom sheet (a window at most 870 px wide or 500 px tall), not its dialog. */
    val bottomSheet: Boolean get() = false

    /** Expand the camera without detaching its surface. Back leaves fullscreen before closing the sheet. */
    fun cameraFullscreen(exit: (() -> Unit)?)

    /**
     * The body fills the sheet's height while its content is shorter, so weighted views share what is left
     * ([MoreInfoFlex], HA's `.controls { flex: 1 }`). Until the body is drawn again.
     */
    fun fillHeight()

    /** The closed sheet, or one closing (its exit may still run). */
    val isDismissed: Boolean

    /** What Clarity's harness follows of the sheet, or null outside a Clarity run. */
    val trace: MoreInfoSheet.Trace?

    /** Adds [v] to the body, centered, [topDp] under what's over it, at a size (dp) or its own. */
    fun addCentered(v: View, topDp: Float = 0f, widthDp: Float? = null, heightDp: Float? = null)

    /** A sticky footer under the scrolling body (an update's actions). */
    fun setFooter(footer: View)

    /** Closes the sheet. */
    fun dismiss()

    /** False for a standalone sheet or a Clarity measurement of the native player. */
    val canOpenFrontend: Boolean get() = false

    /** HA's own More Info dialog for [entityId] on its view [view] (`info`, `history`), in HA's frontend ([reason]). */
    fun inFrontend(entityId: String, view: String, reason: String)

    /** HA's tab and mode cross-fade: [v] fades in over 150 ms. */
    fun fadeIn(v: View)

    /** Binds the dialog again with the store's state now (a light's mode button). */
    fun rebind()

    /** Turns [id] on or off at once in the store, then calls `[domain].turn_on` or `turn_off`. */
    fun optimisticToggle(id: String, domain: String, turnOn: Boolean)

    /** "5 minutes ago" for [s]'s last change, at the card context's clock; empty without one. */
    fun relativeTime(s: EntityState?): String

    /** HA runs its `history` integration. */
    fun historyLoaded(): Boolean

    /**
     * Sets the body's padding to [padding]'s, in place of the presenter's own ([MoreInfoPresenter.padding]): a
     * presenter that mounts one of two dialogs (a cover's, by release) pads the one it mounts.
     */
    fun pad(padding: MoreInfoPadding)

    /** HA's `show-child-view`: [child] in the dialog's place until it closes ([closeChild], Back, the header's arrow). */
    fun showChild(child: MoreInfoChild) {}

    /** HA's `close-child-view`: back to the dialog from the child view showing, if any. */
    fun closeChild() {}

    /** A control inside the dialog started or finished a continuous drag; isolates static sheet chrome on a hardware layer. */
    fun setControlDragging(dragging: Boolean) {}
}

/**
 * The build-time fields that choose a domain's More Info controls: availability, `supported_features` (only for
 * domains whose mounted controls or hand-off depend on it, not media_player/climate/camera), and domain-specific
 * capability attributes (a light's [LightCaps] and Kelvin range, a fan's `SET_SPEED`, a pre-2026.12 cover's
 * `current_position` presence). When an update changes this shape, [MoreInfoSheet] rebuilds its body so newly
 * available controls appear without reopening the sheet (#1711).
 */
internal data class MoreInfoControlShape(
    val unavailable: Boolean,
    val features: Int?,
    val lightCaps: LightCaps?,
    val minKelvin: Int?,
    val maxKelvin: Int?,
    val fanHasSpeed: Boolean,
    val coverHasPositionAttr: Boolean,
) {
    companion object {
        /** HA's `FanEntityFeature.SET_SPEED` (`src/data/fan.ts`). */
        private const val FAN_SET_SPEED = 1

        /** Domains whose built controls or hand-off check read `supported_features`. */
        private val FEATURE_DOMAINS = setOf("cover", "alarm_control_panel", "fan", "vacuum", "update", "lock", "siren")

        /** Whether a fan gets the speed slider: HA's `SET_SPEED` when `supported_features` is present, else `percentage`. */
        fun fanSupportsSpeed(s: EntityState?): Boolean {
            val attrs = s?.attributes ?: return false
            val features = (attrs["supported_features"] as? Number)?.toInt()
            return if (features != null) (features and FAN_SET_SPEED) != 0 else attrs["percentage"] != null
        }

        fun of(domain: String, s: EntityState?): MoreInfoControlShape {
            val attrs = s?.attributes
            val rawFeatures = (attrs?.get("supported_features") as? Number)?.toInt()
            val features = if (domain in FEATURE_DOMAINS) rawFeatures else null
            val light = domain == "light"
            return MoreInfoControlShape(
                unavailable = s == null || s.isUnavailable,
                features = features,
                lightCaps = if (light) LightCaps.of(s) else null,
                minKelvin = if (light) (attrs?.get("min_color_temp_kelvin") as? Number)?.toInt() else null,
                maxKelvin = if (light) (attrs?.get("max_color_temp_kelvin") as? Number)?.toInt() else null,
                fanHasSpeed = domain == "fan" && fanSupportsSpeed(s),
                coverHasPositionAttr = domain == "cover" && rawFeatures == null && attrs?.get("current_position") != null,
            )
        }
    }
}

/** ha-more-info-dialog keeps the chosen width across views. A camera can change its
 * preferred width while enlarged, so keep that width for the next tap on the title. */
internal class MoreInfoWidth(private val ctx: VitroCardContext) {
    var preferred = MEDIUM
    var enlarged = false

    fun exact(viewportDp: Float): Float {
        val full = viewportDp * ctx.dp * 0.95f
        return if (enlarged) full else minOf(full, preferred * ctx.dp)
    }

    fun pixels(viewportDp: Float): Int = centeredWidthPx(ctx.px(viewportDp), exact(viewportDp))

    companion object {
        const val MEDIUM = 580f
    }
}

/**
 * A [width] px box centered in [viewport] px, as the browser draws it: each edge snapped to its nearest pixel, not the
 * width cut down. The camera's 500 px tall Talk dialog is 888.89 CSS px wide, 1333.33 at 1.5x: HA's spans
 * 143.33..1476.67, so 1334 pixels, where a truncated width drew 1333 (#2880).
 */
internal fun centeredWidthPx(viewport: Int, width: Float): Int {
    val start = (viewport - width) / 2f
    return Math.round(start + width) - Math.round(start)
}

/** How long a dialog's quiet parts keep their layers once a finger lifts ([MoreInfoHost.setControlDragging]): the next drag often follows. */
internal const val CONTROL_DRAG_COOLDOWN_MS = 2_500L
