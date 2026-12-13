/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.view.View
import org.junit.Assert.assertEquals
import org.robolectric.Robolectric

/**
 * An activity for one case of a corpus run, which ends with it (#1943). One activity for a whole corpus held native
 * drawing memory for every case it drew, which no Java object of it kept (Robolectric's native renderer frees it with
 * the activity): VitroA11yCorpusTest took about 13 GB, VitroParityHarnessTest 6.5 GB.
 */
internal object ParityActivity {
    /** [block] in a fresh activity at [frame]'s density (the caller set its qualifiers); the activity ends, whatever it did. */
    fun <T> use(frame: ParityFrame, block: (Activity) -> T): T {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        try {
            assertEquals("${frame.id}: density from ${frame.qualifiers}", frame.density, activity.resources.displayMetrics.density, 0.01f)
            return block(activity)
        } finally {
            // The case's view leaves the window: a view still on screen would answer the next case's font notices
            // (WebFonts) with its own dashboard and server.
            activity.setContentView(View(activity))
            controller.pause().stop().destroy()
        }
    }
}
