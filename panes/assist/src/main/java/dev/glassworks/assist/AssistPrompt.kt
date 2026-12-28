/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.KioskPrefs
import dev.glassworks.assist.VoiceTexts.assistText
import dev.glassworks.engine.DialogInput
import dev.glassworks.engine.showForPanel
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.Wrap

/** HA's web default opens Assist with the microphone idle. A tap starts the pane's normal voice UI. */
internal class AssistPrompt {
    private var dialog: Dialog? = null

    fun close() {
        dialog?.dismiss()
        dialog = null
    }

    fun open(
        activity: Activity,
        startListening: Boolean,
        ready: () -> Boolean,
        typeInstead: () -> Unit,
        listen: () -> Boolean,
    ): Boolean {
        if (dialog?.isShowing == true) return true
        if (!ready()) return false
        if (startListening) {
            // A busy controller may still own the microphone. Falling through would start HA's mic too.
            if (!listen()) typeInstead()
            return true
        }
        // A real modal window keeps keyboard and accessibility navigation inside the question.
        val panelInput = activity as? DialogInput
        val source = object : Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar) {
            override fun dispatchTouchEvent(ev: MotionEvent) =
                panelInput?.takesDialogTouch(ev) == true || super.dispatchTouchEvent(ev)

            override fun dispatchKeyEvent(event: KeyEvent) =
                panelInput?.takesDialogKey(event) == true || super.dispatchKeyEvent(event)
        }
        source.setTitle(assistText("assist.dialog.title"))
        source.setContentView(Question(activity) { choice ->
            if (source === dialog && source.isShowing) {
                close()
                when (choice) {
                    Choice.LISTEN -> if (!ready() || !listen()) typeInstead()
                    Choice.TYPE -> typeInstead()
                    Choice.CANCEL -> Unit
                }
            }
        })
        source.window!!.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setWindowAnimations(0)
            setLayout(-1, -1)
        }
        source.setOnDismissListener { if (dialog === it) dialog = null }
        source.showForPanel(activity)
        dialog = source
        return true
    }
}

private enum class Choice(val id: Int) {
    LISTEN(android.R.id.button1), CANCEL(android.R.id.button2), TYPE(android.R.id.button3)
}

private class Question(activity: Activity, private val answer: (Choice) -> Unit) : FrameLayout(activity) {
    private val dp = activity.resources.displayMetrics.density
    private fun px(n: Int) = (n * dp).toInt()
    private val look = OverlayLook(KioskPrefs(activity).overlayPick.palette)
    private val card = object : ScrollView(context) {
        override fun onMeasure(w: Int, h: Int) {
            val width = minOf(px(420), MeasureSpec.getSize(w))
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), h)
        }
    }
    private var closing = false

    init {
        val ground = look.palette.ground
        setBackgroundColor(if (look.light) OverlayLook.withAlpha(Themes.mix(ground, Themes.INK_DARK, .04f), .40f)
            else OverlayLook.withAlpha(ground, .32f))
        setPadding(px(12), px(12), px(12), px(12))
        setOnClickListener { choose(Choice.CANCEL) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        val compact = context.resources.configuration.screenWidthDp <= 520
        val pad = px(if (compact) 18 else 24)
        card.background = GlassPill.quiet(look, px(if (compact) 20 else 26).toFloat())
        card.isClickable = true
        card.isFocusable = false
        card.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        card.setPadding(pad, px(if (compact) 18 else 22), pad, px(if (compact) 16 else 20))
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(Glass(context, look.colors).text(if (compact) 21f else 24f, look.glassInk, Inter.MEDIUM).apply {
            text = assistText("assist.dialog.title")
            letterSpacing = -.02f
        })
        val listen = button(Choice.LISTEN, assistText("assist.dialog.listen"))
        val actions = Wrap(context, px(10), px(10)).apply {
            addView(button(Choice.CANCEL, context.getString(android.R.string.cancel)))
            addView(button(Choice.TYPE, assistText("assist.dialog.type")))
            addView(listen)
            end = listen
        }
        column.addView(actions, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.END
            topMargin = px(if (compact) 14 else 18)
        })
        card.addView(column)
        addView(card, LayoutParams(-1, -2, Gravity.CENTER))
        listen.post { listen.requestFocus() }
        if (Motion.animatorsOn(context)) {
            background.alpha = 0
            card.alpha = 0f
            card.translationY = px(8).toFloat()
            // Fade just the solid veil with the card. The full-screen host never needs an alpha layer.
            card.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(PathInterpolator(.2f, .8f, .2f, 1f))
                .setUpdateListener { background.alpha = (card.alpha * 255).toInt() }.start()
        }
    }

    private fun button(action: Choice, words: String) = Button(context, null, 0).apply {
        id = action.id
        text = words
        isAllCaps = false
        textSize = 14f
        typeface = Inter.typeface(context, Inter.MEDIUM, 14f)
        gravity = Gravity.CENTER
        isFocusable = true
        minimumHeight = px(44)
        minimumWidth = px(78)
        setPadding(px(18), px(6), px(18), px(6))
        val primary = action == Choice.LISTEN
        setTextColor(if (primary) look.glass else look.glassInk)
        background = choiceBackground(look, dp, primary)
        setOnClickListener { choose(action) }
    }

    private fun choose(action: Choice) {
        if (closing || !isAttachedToWindow) return
        closing = true
        card.animate().cancel()
        if (Motion.animatorsOn(context)) {
            card.animate().alpha(0f).translationY(px(8).toFloat()).setDuration(180).start()
        } else {
            card.visibility = View.INVISIBLE
            setBackgroundColor(Color.TRANSPARENT)
        }
        // Keep the window taking touches through a second quick tap. A page change invalidates the answer.
        card.postDelayed({ answer(action) }, 200L)
    }

    override fun dispatchTouchEvent(ev: MotionEvent) = closing || super.dispatchTouchEvent(ev)
}

internal fun choiceBackground(look: OverlayLook, dp: Float, primary: Boolean): StateListDrawable {
    val inset = (2 * dp).toInt().coerceAtLeast(1)
    fun face() = GlassPill.quiet(look, 22 * dp).apply { if (primary) setColor(look.glassInk) }
    fun highlighted(): LayerDrawable {
        val ring = GlassPill.quiet(look, 20 * dp).apply {
            setColor(Color.TRANSPARENT)
            setStroke(inset, if (primary) look.glass else look.glassInk)
        }
        return LayerDrawable(arrayOf(face(), ring)).apply { setLayerInset(1, inset, inset, inset, inset) }
    }
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), highlighted())
        addState(intArrayOf(android.R.attr.state_focused), highlighted())
        addState(intArrayOf(), face())
    }
}
