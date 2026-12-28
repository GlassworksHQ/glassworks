/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.engine.gecko.SetupBuiltLatePins
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The setup screen, built when it's first needed, on a square 4-inch panel and on a tablet that stands and turns. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = GenericApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class SetupBuiltLateTest : SetupBuiltLatePins("w480dp-h480dp-mdpi", "w800dp-h1280dp-port-hdpi", turns = true)
