/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.clarity

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.platform.Platform
import org.json.JSONObject

/** Implemented only by the WebRTC adapter. */
interface MirrorCameraOutput {
    fun trialSurface(enabled: Boolean, onPicture: ((Boolean) -> Unit)?): Boolean
}

/** A single, non-graded Clarity window. A failed guard latches the texture until the next run. Main thread only. */
class MirrorCameraTrial private constructor(private val arm: String) :
    ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnScrollChangedListener,
    ViewTreeObserver.OnWindowFocusChangeListener, View.OnAttachStateChangeListener {
    companion object {
        private val FIXTURE_KEYS = setOf("type", "entity", "camera_view", "show_name", "show_state")
        var supported = false
        val creating get() = supported && ClarityCameras.current?.trial != null
        internal fun requested(allowed: Boolean, tier: String, arm: String) =
            allowed && tier == "typical" && arm in setOf("texture", "surface")

        internal fun create(cmd: JSONObject): MirrorCameraTrial? {
            val arm = cmd.optString("mirror_camera")
            return if (requested(supported, cmd.optString("view"), arm)) MirrorCameraTrial(arm) else null
        }
    }

    private var card: PictureCardView? = null
    private var entity: String? = null
    private var output: MirrorCameraOutput? = null
    private var observer: ViewTreeObserver? = null
    private var problem: (() -> String?)? = null
    private var reason: String? = null
    private var pictures = 0
    private var window: MirrorWindow? = null

    internal fun square(cards: Collection<Pair<CardConfig, View>>) {
        val (config, candidate) = cards.singleOrNull { it.first.raw.optString("camera_view") == "live" }
            ?: return reject("card_count")
        // The parser can strip a filter the native card does not read. Only accept the fixture as supplied.
        val raw = config.source
        if (candidate !is PictureCardView || config.type != "picture-entity" ||
            raw.optBoolean("show_name", true) || raw.optBoolean("show_state", true) ||
            raw.keys().asSequence().any { it !in FIXTURE_KEYS }) return reject("card_style")
        entity = config.entity
        candidate.makeSeamless(keepBackground = true, keepRadius = false, keepBoxShadow = true, keepMargin = true)
        card = candidate
    }

    internal fun arm(view: VitroView, cameras: ClarityCameras) {
        val target = card ?: return
        val index = view.currentViewIndex
        val rec = cameras.trialPlayer(index) ?: return reject("single_webrtc_player_required")
        if (rec.entityId != entity) return reject("wrong_camera")
        val player = rec.stream.view
        val adapter = (rec.stream as? MeasuredCameraStream)?.inner as? MirrorCameraOutput ?: return reject("adapter")
        val bounds = Rect()
        if (!player.getGlobalVisibleRect(bounds)) return reject("off_screen")
        problem = {
            when {
                view.currentViewIndex != index || cameras.trialPlayer(index) !== rec -> "stream_changed"
                view.moreInfoOpen || view.moreInfoComing -> "dialog"
                else -> hierarchyProblem(player, target, bounds)
            }
        }
        problem?.invoke()?.let { return reject(it) }
        output = adapter
        target.addOnAttachStateChangeListener(this)
        observer = player.viewTreeObserver.apply {
            addOnPreDrawListener(this@MirrorCameraTrial)
            addOnScrollChangedListener(this@MirrorCameraTrial)
            addOnWindowFocusChangeListener(this@MirrorCameraTrial)
        }
        if (arm == "surface") {
            val switched = adapter.trialSurface(true) { if (it) pictures++ else reject("surface_lost") }
            if (!switched) reject("output_unavailable")
        }
    }

    internal fun start(view: View, duration: Double) {
        if (arm == "surface" && pictures == 0) reject("surface_did_not_warm_up")
        if (Platform.hasFrameMetrics) window = MirrorWindow.open(view, duration)
    }

    internal fun finish(): JSONObject {
        problem?.invoke()?.let(::reject)
        val result = window?.result() ?: JSONObject()
        close()
        return result.put("arm", arm).put("warm", pictures > 0).put("fallback", reason ?: JSONObject.NULL)
    }

    internal fun close() {
        output?.trialSurface(false, null)
        output = null
        problem = null
        card?.removeOnAttachStateChangeListener(this)
        card = null
        observer?.takeIf { it.isAlive }?.apply {
            removeOnPreDrawListener(this@MirrorCameraTrial)
            removeOnScrollChangedListener(this@MirrorCameraTrial)
            removeOnWindowFocusChangeListener(this@MirrorCameraTrial)
        }
        observer = null
        window?.close()
        window = null
    }

    private fun reject(why: String) {
        if (reason == null) reason = why
        close()
    }

    override fun onPreDraw(): Boolean {
        problem?.invoke()?.let(::reject)
        return true
    }

    override fun onScrollChanged() = reject("scroll")
    override fun onWindowFocusChanged(hasFocus: Boolean) { if (!hasFocus) reject("focus") }
    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = reject("detached")
}

// The dashboard's empty overlay and toast hosts cover the whole page but paint nothing.
private fun covers(view: View, bounds: Rect, rect: Rect): Boolean {
    if (view.visibility != View.VISIBLE || !view.getGlobalVisibleRect(rect) || !Rect.intersects(bounds, rect)) return false
    if (view !is ViewGroup || !view.willNotDraw() || view.background != null || view.foreground != null) return true
    for (i in 0 until view.childCount) if (covers(view.getChildAt(i), bounds, rect)) return true
    return false
}

internal fun hierarchyProblem(player: View, card: View, bounds: Rect): String? {
    val rect = Rect()
    val root = player.rootView
    var node = player
    var found = false
    if (!player.hasWindowFocus()) return "focus"
    if (!player.isShown || !player.getGlobalVisibleRect(rect) ||
        rect.width() != player.width || rect.height() != player.height || rect != bounds) return "clipped_or_moved"
    while (true) {
        if (node === card) found = true
        if ((node !== root && node.clipToOutline) || node.clipBounds != null ||
            node is PictureCardView && (!node.stripRadius || node.outlineClip)) return "rounded_or_clipped"
        if (node.layerType != View.LAYER_TYPE_NONE || node.alpha != 1f || !node.matrix.isIdentity ||
            node.animation?.hasEnded() == false) return "layer_or_transition"
        val group = node.parent as? ViewGroup ?: break
        if (group.layoutTransition?.isRunning == true) return "layout_transition"
        val position = group.indexOfChild(node)
        for (i in 0 until group.childCount) {
            val other = group.getChildAt(i)
            if (other.z > node.z || other.z == node.z && i > position) {
                if (covers(other, bounds, rect)) return "covered"
            }
        }
        node = group
    }
    return if (found) null else "reparented"
}
