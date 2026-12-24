/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.util.Log
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.vitro.clarity.ClarityHttp
import dev.glassworks.engine.vitro.clarity.VitroClarity
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.VitroView

/** The Clarity test hold attached to one Vitro page. */
internal class PageClarity(
    private val vitroView: VitroView,
    private val store: EntityStore,
    private val logTag: String,
    private val testDashboard: () -> String?,
    private val clarityHttp: () -> ClarityHttp,
    private val watchRuntimeEntity: (String) -> Unit,
) {
    /** Clarity's native harness, while the test hold shows its reference dashboard here; null otherwise. */
    private var clarity: VitroClarity? = null

    /**
     * Starts Clarity's harness when the page shows the reference dashboard (`/clarity-ref/…`) on the origin of the
     * test hold's dashboard, Clarity's fake (loopback or LAN); stops it on anything else. Outside a Clarity run this
     * is one lookup per load.
     */
    fun follow(origin: String, dashPath: String?, viewPath: String?) {
        val test = runCatching { testDashboard() }.getOrNull()
        if (test == null || OAuth.origin(test) != origin || dashPath != VitroClarity.DASHBOARD) {
            stop()
            return
        }
        // One harness per fake: a test hold moved to another loopback port gets a new one, polling that fake.
        if (clarity?.fake == origin) return
        stop()
        Log.i(logTag, "Clarity: measuring Vitro on the test dashboard")
        clarity = VitroClarity(
            origin, vitroView, store, viewPath ?: "start", follow = watchRuntimeEntity,
            // A harness that ended by itself goes, unless another has replaced it meanwhile: the next load starts one.
            onExit = { done -> if (clarity === done) stop() },
            // The hold ending (or moving) ends it too, whether or not a page load follows.
            active = {
                runCatching { testDashboard() }.getOrNull()
                    ?.let { OAuth.origin(it) == origin } == true
            },
            transport = clarityHttp(),
        ).also {
            vitroView.attachClarity(it)
            it.start()
        }
    }

    fun stop() {
        val c = clarity ?: return
        clarity = null
        vitroView.attachClarity(null)
        c.stop()
    }
}
