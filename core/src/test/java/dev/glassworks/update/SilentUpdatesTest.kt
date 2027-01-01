/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import android.Manifest
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import dev.glassworks.platform.PlatformApi
import dev.glassworks.update.SilentUpdates.Facts
import dev.glassworks.update.SilentUpdates.Root
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Whether updates install with nobody at the screen (#422), route by route, in the order the app takes them, and
 * read from Robolectric's Android 6 (the Mirror's legacy build) and 14.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = Application::class)
class SilentUpdatesTest {
    private val android14 = Facts(Root.NONE, systemApp = false, deviceOwner = false, android = "14", minTarget = 31, target = 35, unknownApps = true)
    private val android10 = android14.copy(android = "10", minTarget = null, unknownApps = false)

    @Test fun eachRouteAndWhatStopsIt() {
        val cases = listOf(
            "the S1's boot image service" to (android10.copy(root = Root.PRESENT) to SilentUpdates.RootService),
            "a privileged system app" to (android10.copy(systemApp = true) to SilentUpdates.SystemApp),
            "a device owner" to (android10.copy(deviceOwner = true) to SilentUpdates.DeviceOwner),
            "Android 12+ updating itself" to (android14 to SilentUpdates.SelfUpdate),
            "an S1 boot image from before the service" to (android10.copy(root = Root.MISSING) to SilentUpdates.NoRootService),
            "Android 6 to 11" to (android10 to SilentUpdates.OldAndroid("10")),
            "Install unknown apps off" to (android14.copy(unknownApps = false) to SilentUpdates.UnknownAppsOff),
            "a target too old for this Android" to (android14.copy(android = "17", minTarget = 35, target = 34) to SilentUpdates.TargetTooLow("17", 35, 34)),
        )
        cases.forEach { (what, case) -> assertEquals(what, case.second, SilentUpdates.of(case.first)) }
    }

    @Test fun theRouteTheAppTakesComesFirst() {
        assertEquals("the root service installs before PackageInstaller is asked", SilentUpdates.RootService,
            SilentUpdates.of(android14.copy(root = Root.PRESENT, unknownApps = false)))
        assertEquals("the root service before a system app: it's the path UpdateManager takes", SilentUpdates.RootService,
            SilentUpdates.of(android10.copy(root = Root.PRESENT, systemApp = true, deviceOwner = true)))
        assertEquals("a system app needs no unknown-apps permission", SilentUpdates.SystemApp,
            SilentUpdates.of(android14.copy(systemApp = true, unknownApps = false, target = 20)))
        assertEquals("an old boot image on an owned device still installs silently", SilentUpdates.DeviceOwner,
            SilentUpdates.of(android10.copy(root = Root.MISSING, deviceOwner = true)))
        assertEquals("allowing unknown apps alone wouldn't help an old target", SilentUpdates.TargetTooLow("17", 35, 30, unknownApps = false),
            SilentUpdates.of(android14.copy(android = "17", minTarget = 35, target = 30, unknownApps = false)))
    }

    @Test fun theWordsForHomeAssistantAndTheSettingsRow() {
        assertEquals("Yes: the app is the device owner", SilentUpdates.DeviceOwner.state)
        assertEquals("the row says what happens, in setup's words", "Yes: new versions install by themselves", SilentUpdates.DeviceOwner.detail)
        val old = SilentUpdates.OldAndroid("9")
        assertEquals("No: Android 9 asks for a tap on each update", old.state)
        assertEquals("No: Android 9 asks you to tap Install each time. Only an app set up as the device's owner can skip that, and it takes a factory-reset device without accounts", old.detail)
        for (a in listOf(SilentUpdates.RootService, SilentUpdates.SystemApp, SilentUpdates.DeviceOwner, SilentUpdates.SelfUpdate, SilentUpdates.NoRootService, old,
            SilentUpdates.TargetTooLow("17", 35, 34), SilentUpdates.TargetTooLow("17", 35, 34, unknownApps = false), SilentUpdates.UnknownAppsOff)) {
            for (word in listOf("boot image", "root", "device owner", "API", "targets")) assertFalse("${a.detail}: $word", word in a.detail)
        }
        assertEquals("Yes: the app is a system app that may install apps", SilentUpdates.SystemApp.state)
        val target = SilentUpdates.TargetTooLow("17", 35, 34)
        assertEquals("No: Android 17 needs an app that targets API 35, and this one targets 34", target.state)
        assertEquals(
            "To change it: wait for a release that targets 35, or make the app device owner on a reset device with no accounts",
            target.fix,
        )
        assertEquals(
            "both No reasons: a newer release alone wouldn't do",
            "To change it: wait for a release that targets 35 and allow “Install unknown apps” for the app, " +
                "or make the app device owner on a reset device with no accounts",
            SilentUpdates.TargetTooLow("17", 35, 34, unknownApps = false).fix,
        )
        assertTrue("Home Assistant keeps a state up to 255 characters",
            listOf(SilentUpdates.NoRootService, SilentUpdates.UnknownAppsOff, target).all { it.state.length <= 255 })
    }

    @Test fun freshReadsAtMostOncePerSecond() {
        var t = 0L
        var reads = 0
        var answer: SilentUpdates = SilentUpdates.UnknownAppsOff
        val fresh = SilentUpdates.Fresh(now = { t }) { reads++; answer }
        assertEquals(SilentUpdates.UnknownAppsOff, fresh())
        answer = SilentUpdates.SelfUpdate
        t = 999
        assertEquals("the row's words and its colour share one read", SilentUpdates.UnknownAppsOff, fresh())
        assertEquals(1, reads)
        t = 1_000
        assertEquals(SilentUpdates.SelfUpdate, fresh())
        assertEquals(2, reads)
    }

    @Test fun aPrivilegedAppInstallsWithoutATapOnAndroid6() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.INSTALL_PACKAGES)
        assertEquals(SilentUpdates.SystemApp, SilentUpdates.read(app, Root.NONE))
    }

    @Test fun anInstalledAppAsksForATapOnAndroid6() {
        val s = SilentUpdates.read(RuntimeEnvironment.getApplication(), Root.NONE)
        assertEquals(SilentUpdates.OldAndroid("6.0.1"), s)
        assertFalse(s.silent)
    }

    @Test @Config(sdk = [34])
    fun android14ReadsInstallUnknownAppsAndTheAppsTarget() {
        val app = RuntimeEnvironment.getApplication()
        app.applicationInfo.targetSdkVersion = 35
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        assertEquals(SilentUpdates.UnknownAppsOff, SilentUpdates.read(app, Root.NONE))
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        assertEquals(SilentUpdates.SelfUpdate, SilentUpdates.read(app, Root.NONE))
        app.applicationInfo.targetSdkVersion = 30
        assertEquals(SilentUpdates.TargetTooLow("14", 31, 30), SilentUpdates.read(app, Root.NONE))
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        assertEquals(SilentUpdates.TargetTooLow("14", 31, 30, unknownApps = false), SilentUpdates.read(app, Root.NONE))
    }

    @Test fun android6HasNoPerAppUnknownAppsCheck() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(SilentUpdates.canInstallPackages(app, PlatformApi(23)))
        assertNull(UpdateManager.packageInstallerBlocker(app, hasRootBackend = false, platform = PlatformApi(23)))
    }

    @Test @Config(sdk = [29])
    fun android10BlocksPackageInstallerUntilUnknownAppsOrPrivilegeIsGranted() {
        val app = RuntimeEnvironment.getApplication()
        val api29 = PlatformApi(29)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        assertFalse(SilentUpdates.canInstallPackages(app, api29))
        assertEquals(
            UpdateManager.unknownAppsWithRootBackend(app.packageName),
            UpdateManager.packageInstallerBlocker(app, hasRootBackend = true, platform = api29),
        )
        assertEquals(UpdateManager.UNKNOWN_APPS_GENERIC, UpdateManager.packageInstallerBlocker(app, hasRootBackend = false, platform = api29))

        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        assertTrue(SilentUpdates.canInstallPackages(app, api29))
        assertNull(UpdateManager.packageInstallerBlocker(app, hasRootBackend = true, platform = api29))

        // Device owner and privileged system apps bypass the unknown-sources check.
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        val dpm = shadowOf(app.getSystemService(DevicePolicyManager::class.java))
        dpm.setDeviceOwner(ComponentName(app.packageName, "Admin"))
        assertTrue(SilentUpdates.canInstallPackages(app, api29))
        assertNull(UpdateManager.packageInstallerBlocker(app, hasRootBackend = false, platform = api29))
        dpm.setDeviceOwner(null)
        assertFalse(SilentUpdates.canInstallPackages(app, api29))

        shadowOf(app).grantPermissions(Manifest.permission.INSTALL_PACKAGES)
        assertTrue(SilentUpdates.canInstallPackages(app, api29))
        assertNull(UpdateManager.packageInstallerBlocker(app, hasRootBackend = false, platform = api29))
    }
}
