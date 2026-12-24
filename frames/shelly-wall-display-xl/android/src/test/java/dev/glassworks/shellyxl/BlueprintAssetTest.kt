package dev.glassworks.shellyxl

import android.app.Application
import dev.glassworks.pane.Blueprint
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The XL's app carries the blueprint list ([Blueprint.ASSET]) from the core, so its Screen page offers Panel night
 * mode like the S1's. The list lived in the S1's module until 1.2, and every other app showed no Blueprints card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class BlueprintAssetTest {
    @Test fun theAppHasTheCoresBlueprintList() {
        val app = RuntimeEnvironment.getApplication()
        val list = app.assets.open(Blueprint.ASSET).use { Blueprint.parse(it.readBytes().toString(Charsets.UTF_8)) }
        assertTrue(list.map { it.name }.toString(), list.any { it.pane == "screen" && it.name == "Panel night mode" })
    }
}
