/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Where the strict compat rule routes each committed corpus case ([ParityRoute]), written to a file for
 * tools/vitro-parity/sweep.py, which stamps the generated cases' `route` from it. Runs only when asked:
 *
 *     ./gradlew :engine-vitro:testDebugUnitTest --tests '*ParityRoutesDumpTest*' -PvitroParityRoutes=<out.json>
 *
 * Writes `{case: {route, why}}` for every case -PvitroParityCases selects (all without it). Skipped (not failed)
 * without the property, so CI's runs pass over it; VitroParityHarnessTest checks every case's route on its own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ParityRoutesDumpTest {
    @Test
    fun writesEachCasesRoute() {
        val out = System.getProperty("vitro.parity.routes")
        assumeTrue("only with -PvitroParityRoutes=<out.json> (tools/vitro-parity/sweep.py --routes)", !out.isNullOrBlank())
        val root = ParityFiles.committed
        val o = JSONObject()
        for (case in ParityCase.loadAll(root).filter { ParityFiles.selects(it.id) }) {
            val (route, why) = ParityRoute.of(case, root) ?: continue
            o.put(case.id, JSONObject().put("route", route).put("why", why ?: JSONObject.NULL))
        }
        File(out!!).apply { parentFile?.mkdirs() }.writeText(o.toString(1) + "\n")
        println("Vitro parity routes: ${o.length()} cases -> $out")
    }
}
