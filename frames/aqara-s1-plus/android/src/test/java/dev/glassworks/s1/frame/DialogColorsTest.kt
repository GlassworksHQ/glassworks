package dev.glassworks.s1.frame

import android.app.Application
import android.graphics.Color
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class DialogColorsTest {
    private val app = RuntimeEnvironment.getApplication()
    private fun setting() = Settings.Secure.getString(app.contentResolver, DialogColors.SETTING)

    @Test fun onlyAWhiteAccentIsReplaced() {
        DialogColors(app).start() // Android's own teal
        assertEquals(null, setting())
        DialogColors(app, Color.WHITE).start()
        assertEquals(DialogColors.SPACE, setting())
    }

    @Test fun aPickedThemeStays() {
        Settings.Secure.putString(app.contentResolver, DialogColors.SETTING, "picked")
        DialogColors(app, Color.WHITE).start()
        assertEquals("picked", setting())
    }
}
