package dev.glassworks.s1.frame

import android.app.Application
import android.content.pm.PackageInfo
import android.graphics.Color
import android.provider.Settings
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Android's dialogs on Aqara's firmware, whose accent color is white on white. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class DialogColorsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var setting: String?
        get() = Settings.Secure.getString(app.contentResolver, DialogColors.SETTING)
        set(v) { Settings.Secure.putString(app.contentResolver, DialogColors.SETTING, v) }

    @Before fun theFirmwareHasAndroidsColors() {
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = DialogColors.OVERLAY })
    }

    @Test fun aWhiteAccentGetsAReadableOne() {
        DialogColors(app, { Color.WHITE }).start()
        assertEquals("com.android.theme.color.space", JSONObject(setting!!).getString("android.theme.customization.accent_color"))
    }

    @Test fun anAccentThatCanBeReadStays() {
        DialogColors(app, { Color.parseColor("#47618a") }).start()
        DialogColors(app, { null }).start()
        assertEquals(null, setting)
    }

    @Test fun aColorSomeonePickedStays() {
        val picked = """{"android.theme.customization.accent_color":"com.android.theme.color.green"}"""
        setting = picked
        DialogColors(app, { Color.WHITE }).start()
        assertEquals(picked, setting)
    }

    @Test fun aFirmwareWithoutTheColorIsLeftAlone() {
        shadowOf(app.packageManager).removePackage(DialogColors.OVERLAY)
        DialogColors(app, { Color.WHITE }).start()
        assertEquals(null, setting)
    }

    @Test fun withoutThePermissionNothingBreaks() {
        DialogColors(app, { Color.WHITE }, { throw SecurityException("WRITE_SECURE_SETTINGS") }).start()
        DialogColors(app, { Color.WHITE }, { false }).start()
        assertEquals(null, setting)
    }
}
