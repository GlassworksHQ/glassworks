/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraStreamChoice
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.ui.Inter

/**
 * A camera's dialog: the live picture (HA's `ha-camera-stream`: WebRTC, HLS, then MJPEG, snapshots every 1.5 s if none
 * plays) with its LIVE pill, and the state and how long ago it changed under it. It has no history (HA's
 * `_shouldShowHistory`).
 *
 * HA 2026.12's dialog adds a microphone button for a camera whose capabilities say `two_way_audio`
 * (`more-info-camera.ts`, frontend 20261125.1), which the sheet doesn't draw yet (#1895). Known when More Info opens,
 * the dialog is HA's from the start ([handOff]); learned while the sheet shows, it goes to HA's then ([mount]), as HA's
 * own dialog only shows the button once the answer is in.
 */
internal object MoreInfoCameraPresenter : MoreInfoPresenter {
    override val domains: Set<String> = setOf("camera")
    override val hasHistoryTab: Boolean = false

    /** The hand-off's reason for a two-way camera. */
    const val TWO_WAY = "camera's two-way audio"

    override fun handOff(entityId: String, state: EntityState?, store: EntityStore?): String? =
        handOff(entityId, state) ?: twoWayGap(entityId, state, store)

    /** Why HA shows the camera's dialog: its microphone button, by what [store]'s connection knows of [entityId] now. */
    fun twoWayGap(entityId: String, state: EntityState?, store: EntityStore?): String? {
        // HA's player asks only a camera with the STREAM feature; without it, `two_way_audio: false` (ha-camera-stream).
        if (store == null || !state.supports(CameraStreamChoice.FEATURE_STREAM)) return null
        return if (CameraKnowledge.of(store).twoWayAudio(entityId) == true) TWO_WAY else null
    }

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val ctx = host.ctx
        val theme = ctx.theme
        val image = AspectImageView(ctx.context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = 16f * ctx.dp
                setColor(CardSurface.withAlpha(theme.primaryTextColor, 0.06f))
            }
            clipToOutline = true
        }
        // The live players' views, over the still, in its rounded shape. The feed starts once the sheet is in a window
        // that shows, pauses while the window is hidden (the screen off, the app in the background) and goes on when it
        // shows again, as on the picture cards.
        var feedRef: LiveCameraFeed? = null
        // Posted, so the first state bind lands first; until then the feed waits.
        var bound = false
        var open = true
        var started = false
        var windowVisible = false
        fun follow() {
            val f = feedRef ?: return
            if (!open || !bound) return
            runCatching {
                if (windowVisible) {
                    if (!started) {
                        started = true
                        f.start()
                    } else {
                        f.setActive(true)
                    }
                } else if (started) {
                    f.setActive(false)
                }
            }
        }
        val streamHost = object : FrameLayout(ctx.context) {
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                // Android calls back on attach only when the window isn't GONE: read it here.
                windowVisible = windowVisibility == VISIBLE
                follow()
            }

            override fun onWindowVisibilityChanged(visibility: Int) {
                super.onWindowVisibilityChanged(visibility)
                windowVisible = visibility == VISIBLE
                follow()
            }
        }.apply {
            background = GradientDrawable().apply {
                cornerRadius = 16f * ctx.dp
                setColor(Color.TRANSPARENT)
            }
            clipToOutline = true
        }
        val frame = FrameLayout(ctx.context).apply {
            addView(image, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(streamHost, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(liveBadge(ctx), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = ctx.px(10f); marginEnd = ctx.px(10f)
            })
        }
        host.body.addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(8f) })
        val status = text(ctx, 14f, theme.secondaryTextColor, Inter.MEDIUM)
        host.body.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(12f) })

        var picture: String? = ctx.store[entityId]?.entityPicture
        // It comes first for a video slot: with every slot held by the cards behind, it takes one of theirs.
        val feed = LiveCameraFeed(ctx, entityId, { picture }, host = streamHost, cardType = "more-info", foreground = true, still = image) { bmp ->
            image.setImageBitmap(bmp)
        }
        feedRef = feed
        // The capabilities the players ask for: a two-way camera's dialog is HA's once they say so ([twoWayGap]).
        // Posted: an answer already in when the body builds hands off after the build, not inside it.
        val stopListening = CameraKnowledge.of(ctx.store).whenAnswered(entityId) {
            ctx.main.post {
                if (open && !host.isDismissed && host.trace == null) {
                    twoWayGap(entityId, ctx.store[entityId], ctx.store)?.let { reason -> host.inFrontend(entityId, "info", "More Info: $reason") }
                }
            }
        }
        ctx.main.post {
            bound = true
            follow()
        }
        return object : MoreInfoBinding {
            override fun bind(state: EntityState?) {
                picture = state?.entityPicture
                val label = when (state?.state) {
                    null -> HaText.ui("state.default.unknown")
                    "idle" -> "Idle"
                    "streaming" -> "Streaming"
                    "recording" -> "Recording"
                    else -> state.formattedState()
                }
                status.text = listOf(label, host.relativeTime(state)).filter { it.isNotEmpty() }.joinToString(" · ")
            }

            override fun release() {
                open = false
                stopListening()
                feed.stop()
            }
        }
    }

    /** The green `LIVE` pill over the camera picture. */
    private fun liveBadge(ctx: VitroCardContext): LinearLayout = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(8f), ctx.px(4f), ctx.px(10f), ctx.px(4f))
        background = GradientDrawable().apply {
            cornerRadius = 999f
            setColor(0xE62E7D32.toInt())
        }
        addView(View(ctx.context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
        }, LinearLayout.LayoutParams(ctx.px(6f), ctx.px(6f)).apply { marginEnd = ctx.px(6f) })
        addView(text(ctx, 11f, Color.WHITE, Inter.MEDIUM).apply {
            this.text = "LIVE"
            setCssLetterSpacing(0.08f)
        })
    }

    /** The sheet's text: [sp] in Inter at [weight], without font padding. */
    private fun text(ctx: VitroCardContext, sp: Float, color: Int, weight: Int): TextView = TextView(ctx.context).apply {
        textSize = sp
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, sp)
        includeFontPadding = false
    }
}
