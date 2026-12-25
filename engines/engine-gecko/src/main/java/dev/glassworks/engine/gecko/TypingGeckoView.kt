/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import dev.glassworks.engine.countTyping
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tells [typed], on the main thread, that somebody types in the page, in a frame of it too (#4190). Gecko's connection to the
 * on-screen keyboard is called on a thread of its own, and it makes a new one for each field and each time it restarts the input.
 */
@SuppressLint("ViewConstructor")
internal class TypingGeckoView(activity: Activity, private val typed: () -> Unit) : GeckoView(activity) {
    private val main = Handler(Looper.getMainLooper())
    private val waiting = AtomicBoolean()

    override fun onCreateInputConnection(attrs: EditorInfo): InputConnection? = super.onCreateInputConnection(attrs)?.countTyping {
        if (waiting.compareAndSet(false, true)) main.post { waiting.set(false); typed() }
    }
}
