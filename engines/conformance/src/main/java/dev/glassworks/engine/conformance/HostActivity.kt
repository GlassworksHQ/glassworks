/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout

/**
 * The activity a page opens in: the page's view fills it, as MainActivity's does. In the main source set so its unit
 * test (HostActivityTest) can build it; the conformance test declares it in its manifest.
 *
 * Android may relaunch it in the middle of a test, whatever its `configChanges`: on the API 34 emulator it did so while
 * the image's own apps updated and the test package's info changed (#3030). The page's view then moves to the new
 * activity. Left in the destroyed one, it has no window: GeckoView never paints, and a capture shows nothing.
 */
class HostActivity : Activity() {
    lateinit var root: FrameLayout
        private set

    /** The page's view this activity shows, handed to the activity a relaunch makes. */
    private var page: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        setContentView(root)
        (lastNonConfigurationInstance as? View)?.let { show(it) }
    }

    fun show(view: View) {
        page = view
        (view.parent as? ViewGroup)?.removeView(view)
        root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    override fun onRetainNonConfigurationInstance(): Any? = page
}
