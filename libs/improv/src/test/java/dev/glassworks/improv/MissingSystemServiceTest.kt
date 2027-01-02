package dev.glassworks.improv

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Ethernet-only or stripped Android builds where WIFI_SERVICE or DEVICE_POLICY_SERVICE is absent. */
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

    @Test fun wifiProvisionerHandlesMissingWifiAndDevicePolicyServices() {
        val ctx = contextWithout(Context.WIFI_SERVICE, Context.DEVICE_POLICY_SERVICE, Context.CONNECTIVITY_SERVICE)
        val p = WifiProvisioner(ctx, Handler(Looper.getMainLooper()))
        assertFalse(p.hasWifi)
        assertFalse(p.isWifiOn)
        assertNull(p.onNetwork())
        assertFalse(p.requestScan())
        assertEquals(emptyList<ScannedNetwork>(), p.scan())
        var scanned: List<ScannedNetwork>? = null
        p.scanFresh(100) { scanned = it }
        assertEquals(emptyList<ScannedNetwork>(), scanned)
        var outcome: WifiProvisioner.Outcome? = null
        p.connect("Example-WiFi", "example-pass") { outcome = it }
        assertTrue(outcome is WifiProvisioner.Outcome.Failed)
        var goBack: WifiProvisioner.Outcome? = null
        p.goBack(WifiProvisioner.OnNetwork("Home", 1), WifiProvisioner.Before("Other")) { goBack = it }
        assertTrue(goBack is WifiProvisioner.Outcome.Failed)
        assertTrue(p.status().contains("wifiOn=false"))
    }
}
