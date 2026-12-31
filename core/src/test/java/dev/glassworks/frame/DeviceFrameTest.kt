/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.frame

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.provider.Settings
import dev.glassworks.pane.SettingsItem
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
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
import org.robolectric.shadows.ShadowBuild

/**
 * #454: the generic app on a lululemon Mirror names itself after the Mirror's frame, not after the board name its
 * community image reports. Every other device, another MSM8916 one included, keeps its own maker and model (#262).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeviceFrameTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val mac = "02:00:00:A1:B2:C3"

    /** A device: its `Build` values and the system properties the app can read. */
    private fun device(manufacturer: String, model: String, props: Map<String, String> = emptyMap()): GenericAndroid {
        ShadowBuild.setManufacturer(manufacturer)
        ShadowBuild.setModel(model)
        return GenericAndroid(app, prop = { props[it].orEmpty() })
    }

    /** The props of the Mirror with the Glass Panes image, as mirror-root.md and home-app.md read them on the unit. */
    private val glassPanesSystem = mapOf(
        "ro.board.platform" to "msm8916",
        "ro.product.device" to "msm8916_64",
        "ro.build.fingerprint" to "Android/msm8916_64/msm8916_64:6.0.1/MMB29M/11120023:userdebug/test-keys",
    )
    private val mirror = glassPanesSystem + ("ro.bootimage.build.fingerprint" to "mirror/mirror/msm8916_64:6.0.1/IFC-6309-2.0-MIR.S22Q401/2:user/test-keys")

    @Test fun theMirrorGoesByItsFrame() {
        val frame = device("Android", "MSM8916 for arm64", mirror)
        assertEquals("lululemon-mirror-a1b2c3", frame.nodeName(mac))
        assertEquals("lululemon Studio Mirror", frame.friendlyName())
        assertEquals("lululemon", frame.hardware.manufacturer)
        assertEquals("Studio Mirror", frame.hardware.model)
        assertEquals("the mDNS board record names its frame", "lululemon-mirror", frame.board)
        assertEquals("its camera is capped at 720p (#679)", 1280 * 720, frame.cameraMaxPixels)
        assertEquals("its camera says 0 degrees but sits at 180", 180, frame.cameraSensorDegrees)
        assertEquals("it asks for portrait itself, whatever auto-rotate says (#686)", Orientation.PORTRAIT_FIXED, frame.orientation)
        assertEquals("its display comes back from Android's display off with lines across it", SleepMode.BACKLIGHT_OFF, frame.sleepMode)
    }

    /** #1930: One UI cancels a screen wake from an app whose notifications are off, on Samsung's devices only. */
    @Test fun onlyASamsungsWakesNeedNotifications() {
        assertEquals(true, device("samsung", "SM-G998N").wakeNeedsNotifications)
        assertEquals("however Android spells it", true, device("Samsung", "SM-T580").wakeNeedsNotifications)
        assertEquals(false, device("Google", "Pixel Tablet").wakeNeedsNotifications)
        assertEquals("the Mirror goes by its frame", false, device("Android", "MSM8916 for arm64", mirror).wakeNeedsNotifications)
    }

    @Test fun anotherMsm8916DeviceWithTheSameSystemImageIsNotAMirror() {
        val frame = device("Android", "MSM8916 for arm64", glassPanesSystem + ("ro.bootimage.build.fingerprint" to "qcom/msm8916_64/msm8916_64:6.0.1/MMB29M/1:user/release-keys"))
        assertEquals("msm8916-for-arm64-a1b2c3", frame.nodeName(mac))
        assertEquals("MSM8916 for arm64", frame.friendlyName())
        assertEquals("Android", frame.hardware.manufacturer)
        assertEquals("generic-android", frame.board)
        assertEquals(Orientation.ANY, frame.orientation)
        assertEquals(SleepMode.LOCK, frame.sleepMode)
    }

    /** The props of the NXP i.MX8M Mini Mirror 1.1, as hardware.md read them live on the unit (2026-12-12). */
    private val mirror11 = mapOf(
        "ro.board.platform" to "imx",
        "ro.product.device" to "mirror_v1_1",
        "ro.build.fingerprint" to "Mirror/mirror_v1_1/mirror_v1_1:10/QQ3A.200805.001/eng.larrys.20210602.221044:user/release-keys",
        "ro.bootimage.build.fingerprint" to "Mirror/mirror_v1_1/mirror_v1_1:10/QQ3A.200805.001/larrys06022209:user/release-keys",
    )

    @Test fun theMirror11GoesByItsFrame() {
        val frame = device("freescale", "mirror_v1_1", mirror11)
        assertEquals("lululemon-mirror-1-1-a1b2c3", frame.nodeName(mac))
        assertEquals("lululemon Studio Mirror 1.1", frame.friendlyName())
        assertEquals("lululemon", frame.hardware.manufacturer)
        assertEquals("Studio Mirror 1.1", frame.hardware.model)
        assertEquals("lululemon-mirror-1.1", frame.board)
        assertEquals(Orientation.PORTRAIT_FIXED, frame.orientation)
        assertEquals(false, frame.mayHaveBattery)
        assertEquals(false, frame.mayAutoRotate)
        assertEquals(false, frame.wakeNeedsNotifications)
        val unstamped = frame.frameRelease!!
        assertEquals("lululemon-mirror-1.1", unstamped.id)
        assertNull(unstamped.stamp)
        assertEquals(DeviceFrame.MIRROR_INSTALL, unstamped.install)

        val stamped = device("freescale", "mirror_v1_1", mirror11 + mapOf(
            FrameRelease.ID_PROP to "lululemon-mirror-1.1",
            FrameRelease.VERSION_PROP to "0.1.0",
        )).frameRelease!!
        assertEquals("lululemon-mirror-1.1", stamped.id)
        assertEquals("0.1.0", stamped.stamp)
        assertNull("stamped Mirror 1.1 installs signed frame bundles from Home Assistant", stamped.install)
    }

    @Test fun anotherImxDeviceIsNotAMirror11() {
        val otherEvk = mirror11 + ("ro.product.device" to "evk_8mm")
        assertNull(DeviceFrame.of { otherEvk[it].orEmpty() })
        val otherFp = mirror11 + ("ro.bootimage.build.fingerprint" to "Freescale/evk_8mm/evk_8mm:10/QQ3A/1:user/release-keys")
        assertNull(DeviceFrame.of { otherFp[it].orEmpty() })
        val otherPlatform = mirror11 + ("ro.board.platform" to "msm8916")
        assertNull(DeviceFrame.of { otherPlatform[it].orEmpty() })
    }

    /** By their frame in all but the name: that stays the model's, as it was before they had one (1.2.0). */
    @Test fun apolosignDigitalCalendarsGoByTheirFrameAndKeepTheirName() {
        val pairs = listOf(
            "FA1569T" to "Apolosign Calendar",
            "FA1569T" to "FA1569T",
            "FA158AT" to "FA158AT",
            "WF1589T" to "WF1589T",
            "FA2169T" to "Apolosign Calendar",
            "WF2189T" to "Apolosign Calendar",
            "WF2189T" to "WF2189T",
            "FA2769T" to "Apolosign Calendar",
            "FA2769T4K" to "Apolosign Calendar",
        )
        for ((dev, model) in pairs) {
            val frame = device("Electron", model, mapOf("ro.product.device" to dev, "ro.product.model" to model))
            val generic = device("Electron", model)
            assertEquals("$dev/$model", if (model == dev) "${dev.lowercase()}-a1b2c3" else "apolosign-calendar-a1b2c3", frame.nodeName(mac))
            assertEquals("$dev/$model", generic.nodeName(mac), frame.nodeName(mac))
            assertEquals("$dev/$model", model, frame.friendlyName())
            assertEquals("$dev/$model", "Apolosign", frame.hardware.manufacturer)
            assertEquals("$dev/$model", "Digital Calendar", frame.hardware.model)
            assertEquals("$dev/$model", "apolosign-calendar", frame.board)
            assertEquals("$dev/$model", false, frame.mayHaveBattery)
            assertEquals("$dev/$model", true, frame.mayAutoRotate)
            assertEquals("$dev/$model", Orientation.ANY, frame.orientation)
            assertEquals("$dev/$model", SleepMode.LOCK, frame.sleepMode)
            assertNull("$dev/$model", frame.frameRelease)
        }
    }

    @Test fun otherApolosignAndRk3576DevicesAreNotDigitalCalendars() {
        val excluded = listOf(
            "WF3289T" to "WF3289T",
            "WA2489T" to "rk3576_u",
            "AP2718T" to "AP2718T",
            "SW3299T" to "SW3299T",
            "rk3576_u" to "Apolosign Calendar",
        )
        for ((dev, model) in excluded) {
            val props = mapOf("ro.product.device" to dev, "ro.product.model" to model)
            assertNull("$dev/$model must not match APOLOSIGN_CALENDAR", DeviceFrame.of { props[it].orEmpty() })
        }
    }

    @Test fun metaPortalTabletopModelsGoByTheirFrameAndSkipSystemGrantDialogs() {
        val pairs = listOf(
            Triple("omni", "Portal", "meta-portal" to "Portal"),
            Triple("atlas", "Portal Mini", "meta-portal" to "Portal"),
            Triple("aloha", "Portal", "meta-portal" to "Portal"),
            Triple("cipher", "Portal+", "meta-portal-plus" to "Portal+"),
            Triple("ohana", "Portal Plus", "meta-portal-plus" to "Portal+"),
        )
        for ((dev, model, expected) in pairs) {
            val (board, frameModel) = expected
            val frame = device("Facebook", model, mapOf("ro.product.device" to dev, "ro.product.model" to model))
            val generic = device("Facebook", model)
            assertEquals("$dev/$model", generic.nodeName(mac), frame.nodeName(mac))
            assertEquals("$dev/$model", model, frame.friendlyName())
            assertEquals("$dev/$model", "Meta", frame.hardware.manufacturer)
            assertEquals("$dev/$model", frameModel, frame.hardware.model)
            assertEquals("$dev/$model", board, frame.board)
            assertEquals("$dev/$model", false, frame.mayHaveBattery)
            assertEquals("$dev/$model", true, frame.mayAutoRotate)
            assertEquals("$dev/$model", Orientation.ANY, frame.orientation)
            assertEquals("$dev/$model", SleepMode.BACKLIGHT_OFF, frame.sleepMode)
            assertEquals("$dev/$model", NamedBy.MODEL, frame.namedBy)
            assertFalse("$dev/$model", frame.offersSystemGrantDialogs)
            assertNull("$dev/$model", frame.frameRelease)
        }
    }

    @Test fun metaPortalGoGoesByItsFrameAndPreservesBatteryAndDockBehavior() {
        for (model in listOf("Portal Go", "Portal")) {
            val frame = device("Facebook", model, mapOf("ro.product.device" to "terry", "ro.product.model" to model))
            val generic = device("Facebook", model)
            assertEquals("terry/$model", generic.nodeName(mac), frame.nodeName(mac))
            assertEquals("terry/$model", model, frame.friendlyName())
            assertEquals("terry/$model", "Meta", frame.hardware.manufacturer)
            assertEquals("terry/$model", "Portal Go", frame.hardware.model)
            assertEquals("terry/$model", "meta-portal-go", frame.board)
            assertEquals("terry/$model must keep battery diagnostics enabled", true, frame.mayHaveBattery)
            assertEquals("terry/$model must keep standard Android dock detection", Dock.IF_SEEN, frame.dock)
            assertEquals("terry/$model", true, frame.mayAutoRotate)
            assertEquals("terry/$model", Orientation.ANY, frame.orientation)
            assertEquals("terry/$model", SleepMode.BACKLIGHT_OFF, frame.sleepMode)
            assertEquals("terry/$model", NamedBy.MODEL, frame.namedBy)
            assertFalse("terry/$model", frame.offersSystemGrantDialogs)
            assertNull("terry/$model", frame.frameRelease)
        }
    }

    @Test fun portalTvAndMismatchedPortalDevicesAreExcluded() {
        val excluded = listOf(
            "ripley" to "Portal TV",
            "ripley" to "Portal",
            "terry" to "Portal+",
            "terry" to "Pixel Tablet",
            "omni" to "Portal Go",
            "omni" to "Pixel Tablet",
            "cipher" to "Portal Go",
            "tangorpro" to "Portal",
            "tangorpro" to "Portal Go",
        )
        for ((dev, model) in excluded) {
            val props = mapOf("ro.product.device" to dev, "ro.product.model" to model)
            assertNull("$dev/$model must not match any Meta Portal frame", DeviceFrame.of { props[it].orEmpty() })
        }
    }

    @Test fun devicePageOffersConfirmedRemoveActionOnlyWhenActiveAdminAndNotOwner() {
        val frame = device("Facebook", "Portal", mapOf("ro.product.device" to "omni", "ro.product.model" to "Portal"))
        assertFalse(frame.deviceSection(app).items.any { it is SettingsItem.Action && it.title == GenericAndroid.REMOVE_TITLE })

        val dpm = app.getSystemService(DevicePolicyManager::class.java)!!
        val admin = ComponentName(app.packageName, "dev.glassworks.Admin")
        shadowOf(dpm).setActiveAdmin(admin)

        val action = frame.deviceSection(app).items
            .filterIsInstance<SettingsItem.Action>()
            .single { it.title == GenericAndroid.REMOVE_TITLE }
        assertTrue(action.confirm != null)
        assertTrue(action.needsCode)

        var err: String? = "unset"
        action.run { err = it }
        assertNull(err)
        assertFalse("device admin must be dropped", GenericAndroid.adminActive(app))
        val started = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals("package:${app.packageName}", started.dataString)

        shadowOf(dpm).setDeviceOwner(admin)
        assertFalse(
            "device owner must undo in Kiln instead of local remove",
            frame.deviceSection(app).items.any { it is SettingsItem.Action && it.title == GenericAndroid.REMOVE_TITLE },
        )
        // A confirmation opened while we were an ordinary admin can still fire after promotion.
        action.run { err = it }
        assertTrue(err?.contains("Kiln") == true)
        assertTrue(dpm.isDeviceOwnerApp(app.packageName))
        assertTrue(dpm.isAdminActive(admin))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun aMirrorBootImageOnAnotherBoardIsNotAMirror() {
        val props = mirror + ("ro.board.platform" to "msm8953")
        assertNull(DeviceFrame.of { props[it].orEmpty() })
    }

    @Test fun aDeviceWithoutAFrameKeepsTheCamerasOwnLimit() {
        assertEquals(null, device("Google", "Pixel Tablet").cameraMaxPixels)
        assertEquals("and goes by Android's sensor orientation", null, device("Google", "Pixel Tablet").cameraSensorDegrees)
    }

    @Test fun thePixelTabletKeepsItsOwnName() {
        val frame = device("Google", "Pixel Tablet", mapOf("ro.board.platform" to "gs201", "ro.bootimage.build.fingerprint" to "google/tangorpro/tangorpro:14/UQ1A/1:user/release-keys"))
        assertEquals("pixel-tablet-a1b2c3", frame.nodeName(mac))
        assertEquals("Pixel Tablet", frame.friendlyName())
        assertEquals("Google", frame.hardware.manufacturer)
        assertEquals("generic-android", frame.board)
        assertEquals("as its KNOWN row", Orientation.LANDSCAPE, frame.orientation)
        assertEquals(SleepMode.LOCK, frame.sleepMode)
    }

    @Test fun anUnknownDeviceWithNoPropertiesKeepsItsOwnName() {
        val frame = device("Samsung", "Galaxy Tab A")
        assertEquals("galaxy-tab-a-a1b2c3", frame.nodeName(mac))
        assertEquals("Galaxy Tab A", frame.friendlyName())
        assertEquals("Samsung", frame.hardware.manufacturer)
        assertEquals("generic-android", frame.board)
        assertEquals(Orientation.ANY, frame.orientation)
    }

    @Test fun onRobolectricItReadsTheRealPropertiesAndFindsNoFrame() {
        assertEquals("generic-android", GenericAndroid(app).board)
    }

    /** #139: Kiln's stamp in build.prop, else the Glass Panes image its fingerprint names (image-patch.md has both). */
    @Test fun theMirrorsFrameVersionComesFromKilnsStampElseItsImage() {
        val stamped = device("Android", "MSM8916 for arm64", mirror + mapOf(FrameRelease.ID_PROP to "lululemon-mirror", FrameRelease.VERSION_PROP to "1.0.0")).frameRelease!!
        assertEquals("lululemon-mirror", stamped.id)
        assertEquals("1.0.0", stamped.stamp)
        assertEquals(DeviceFrame.MIRROR_INSTALL, stamped.install)
        val image2 = device("Android", "MSM8916 for arm64", mirror).frameRelease!!
        assertNull(image2.stamp)
        assertEquals("Glass Panes image 2", image2.image)
        val image1 = mirror + ("ro.build.fingerprint" to "Android/msm8916_64/msm8916_64:6.0.1/MMB29M/11041605:userdebug/test-keys")
        assertEquals("Glass Panes image 1", device("Android", "MSM8916 for arm64", image1).frameRelease!!.image)
        val image3 = mirror + ("ro.build.fingerprint" to "Android/msm8916_64/msm8916_64:6.0.1/MMB29M/11212248:userdebug/test-keys")
        assertEquals("Glass Panes image 3", device("Android", "MSM8916 for arm64", image3).frameRelease!!.image)
        val image2ao = mirror + ("ro.build.fingerprint" to "Android/msm8916_64/msm8916_64:6.0.1/MMB29M/12010416:userdebug/test-keys")
        assertEquals("Lemon Glass Panes 2AO v1.0.1226", device("Android", "MSM8916 for arm64", image2ao).frameRelease!!.image)
        val other = mirror + ("ro.build.fingerprint" to "Android/msm8916_64/msm8916_64:6.0.1/MMB29M/1:userdebug/test-keys")
        assertNull("an image Kiln doesn't know isn't named", device("Android", "MSM8916 for arm64", other).frameRelease!!.image)
    }

    @Test fun theImageKilnFlashesIsNamed() {
        val ts = RepoFiles.file("frames/lululemon-mirror/installer/src/image.ts").readText()
        val fingerprint = Regex("""fingerprint: '([^']+)'""").find(ts)!!.groupValues[1]
        assertEquals("Lemon Glass Panes 2AO v1.0.1226", DeviceFrame.GLASS_PANES[fingerprint])
    }

    @Test fun aDeviceWithoutAFrameHasNoFrameReleases() {
        assertNull(device("Google", "Pixel Tablet").frameRelease)
        val props = mapOf(FrameRelease.ID_PROP to "lululemon-mirror", FrameRelease.VERSION_PROP to "1.0.0")
        assertNull("a stamp alone doesn't make a Mirror", device("Google", "Pixel Tablet", props).frameRelease)
    }

    @Test fun eachIsNamedAsItsFrameJson() {
        for (frame in DeviceFrame.ALL) {
            val json = JSONObject(RepoFiles.file("frames/${frame.id}/design/frame.json").readText())
            assertTrue("${frame.id}: kind should be device or full", json.getString("kind") in setOf("device", "full"))
            assertEquals(frame.id, json.getString("name"), frame.name)
            assertEquals(frame.id, json.getString("brand"), frame.brand)
            val camera = json.optJSONObject("camera")
            assertEquals("${frame.id}: camera.maxPixels", camera?.takeIf { it.has("maxPixels") }?.getInt("maxPixels"), frame.cameraMaxPixels)
            assertEquals("${frame.id}: camera.sensorDegrees", camera?.takeIf { it.has("sensorDegrees") }?.getInt("sensorDegrees"), frame.cameraSensorDegrees)
            val display = json.getJSONObject("display")
            if (frame.orientation == Orientation.PORTRAIT_FIXED) {
                assertTrue("${frame.id}: a fixed portrait needs a portrait display", display.getInt("height") > display.getInt("width"))
            }
            val hasFrameRelease = json.optJSONObject("release")?.optJSONObject("frame") != null
            val release = frame.release { "" }
            assertEquals("${frame.id}: DeviceFrame.release matches release.frame in frame.json", hasFrameRelease, release != null)
            if (release != null) {
                assertEquals("${frame.id}: DeviceFrame.release id", frame.id, release.id)
            }
        }
    }

    @Test fun everyDeviceFrameWithAReleaseIsRegistered() {
        val registered = DeviceFrame.ALL.map { it.id }.toSet()
        val framesDir = RepoFiles.file("frames")
        for (dir in framesDir.listFiles { f -> java.io.File(f, "design/frame.json").isFile }.orEmpty()) {
            val json = JSONObject(java.io.File(dir, "design/frame.json").readText())
            val kind = json.optString("kind")
            val apps = json.optJSONObject("release")?.optJSONArray("app")
                ?.let { a -> (0 until a.length()).map(a::getString).toSet() }
                .orEmpty()
            val usesGenericApp = kind == "device" || (kind == "full" && "generic-android" in apps && !java.io.File(dir, "android").isDirectory)
            if (!usesGenericApp) continue
            if (json.optJSONObject("release")?.optJSONObject("frame") == null) continue
            val id = dir.name
            assertTrue("$id declares release.frame in frame.json, so it must be registered in DeviceFrame.ALL", id in registered)
        }
    }
}
