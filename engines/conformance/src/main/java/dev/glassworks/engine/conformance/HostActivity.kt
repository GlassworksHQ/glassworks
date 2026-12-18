/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout

/**
 * The activity a page opens in: the page's view fills it, as MainActivity's does. In the main source set so its unit
 * test (HostActivityTest) can build it; the conformance test declares it in its manifest.
 */
class HostActivity : Activity() {
    lateinit var root: FrameLayout
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        setContentView(root)
    }

    fun show(view: View) = root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
}
