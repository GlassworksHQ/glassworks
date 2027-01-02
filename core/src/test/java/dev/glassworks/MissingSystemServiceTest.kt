/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.ReflectedAp
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.settings.WifiSettings
import dev.glassworks.update.SilentUpdates
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Devices without WIFI_SERVICE or DEVICE_POLICY_SERVICE must neither crash nor show empty/broken pages. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MissingSystemServiceTest {
    private fun contextWithout(vararg missing: String): Context {
        val base = RuntimeEnvironment.getApplication()
        val drop = missing.toSet()
        return object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? =
                if (name in drop) null else super.getSystemService(name)
        }
    }

    @Test fun screenPolicyStartsAndRemovesAdminWithoutDevicePolicyService() {
        val ctx = contextWithout(Context.DEVICE_POLICY_SERVICE)
        val policy = ScreenPolicy(
            presence = null,
            light = null,
            admin = AdminReceiver::class.java,
            settings = { KioskPrefs(it) },
            logTag = "TestScreen",
            wakeLockTag = "test:screen",
        )
        policy.start(ctx)
        try {
            assertFalse(policy.isAdmin)
            policy.removeAdmin(ctx)
        } finally {
            policy.stop()
        }
    }

    @Test fun deviceItemsOmitDeviceAdminRowsWithoutDevicePolicyService() {
        val ctx = contextWithout(Context.DEVICE_POLICY_SERVICE)
        val frame = GenericAndroid(ctx)
        val items = GenericAndroid.deviceItems(ctx, frame) { SilentUpdates.Root.NONE }
        val titles = items.filterIsInstance<SettingsItem.Info>().map { it.title() }
        assertFalse(GenericAndroid.SCREEN_OFF_TITLE in titles)
        assertFalse(GenericAndroid.OWNER_TITLE in titles)
    }

    @Test fun reflectedApAndWifiSettingsHandleMissingWifiService() {
        val ctx = contextWithout(Context.WIFI_SERVICE)
        val ap = ReflectedAp(ctx, Handler(Looper.getMainLooper()))
        assertFalse(ap.wifiEnabled())
        ap.setWifiEnabled(true)
        assertFalse(ap.apEnabled())
        assertNull(ap.savedConfig())
        assertFalse(ap.restoreConfig(null))
        assertFalse(ap.setAp(null, false))
        assertTrue(WifiSettings.withSignal(WifiSettings.items(null, { true }, null), { true }, { true }, { null }).isEmpty())
    }
}
