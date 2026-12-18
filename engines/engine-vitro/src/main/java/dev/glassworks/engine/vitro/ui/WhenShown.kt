/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Handler
import android.view.View
import android.view.ViewTreeObserver

/** When a card's picture loads ([VitroCardContext.loadImage]): once its view is on screen. */
internal object WhenShown {
    /**
     * Runs [action] once [view] is on screen, as HA's page never loads a hidden card's images: now when it's shown,
     * at the first frame that shows it when it's attached but hidden (its visibility conditions, a cached view that
     * isn't the current one). A view not attached yet decides on the next turn of the main loop ([main]: the build
     * attaches a card in the turn that creates it); one never attached (built on its own) runs it then.
     */
    fun run(view: View, main: Handler, dropped: (() -> Unit)?, action: () -> Unit) {
        fun decide() = if (view.isAttachedToWindow && !view.isShown) awaitShown(view, dropped, action) else action()
        if (view.isAttachedToWindow) decide() else main.post(::decide)
    }

    private fun awaitShown(view: View, dropped: (() -> Unit)?, action: () -> Unit) {
        val observer = view.viewTreeObserver
        lateinit var detach: View.OnAttachStateChangeListener
        val preDraw = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (view.isShown) {
                    stop()
                    action()
                }
                return true
            }

            fun stop() {
                if (observer.isAlive) observer.removeOnPreDrawListener(this)
                view.removeOnAttachStateChangeListener(detach)
            }
        }
        // A card taken off screen (its view rebuilt) never shows: its wait ends with it.
        detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) { preDraw.stop(); dropped?.invoke() }
        }
        observer.addOnPreDrawListener(preDraw)
        view.addOnAttachStateChangeListener(detach)
    }
}
