package dev.glassworks.setup

import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.engine.gecko.SetupBuiltLatePins
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.frame.AqaraS1Plus
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** The setup screen, built when it's first needed, on the S1: 1440 by 720, on its side. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = KioskApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class SetupBuiltLateTest : SetupBuiltLatePins("w960dp-h480dp-land-hdpi") {
    @Before fun onTheS1() = ShadowBuild.setHardware(AqaraS1Plus.HARDWARE)
    @After fun tearDown() = ShadowBuild.reset()
}
