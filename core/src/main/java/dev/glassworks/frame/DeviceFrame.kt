/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.frame

/**
 * A device or full frame (frames/README.md, kind `device` or `full`) that runs the generic app and is one product, which the app
 * recognises by a [mark] the device carries. On one, [GenericAndroid] goes by the frame instead of its ROM's
 * `Build` values: frame.json's `id` ([id]) and `name` ([name]) for Home Assistant, its `brand` ([brand]) as the maker.
 * A mark must never match another device: a wrong name is worse than the ROM's. `DeviceFrameTest` checks each against
 * its frame.json.
 */
class DeviceFrame(
    val id: String,
    val brand: String,
    val modelName: String,
    private val mark: (prop: (String) -> String) -> Boolean,
    /** The frame's own release line (#139) on a device with these system properties, or null when it has none. */
    val release: (prop: (String) -> String) -> FrameRelease? = { null },
    /** frame.json's `camera.maxPixels` ([Frame.cameraMaxPixels]), or null when it sets none. */
    val cameraMaxPixels: Int? = null,
    /** frame.json's `camera.sensorDegrees` ([Frame.cameraSensorDegrees]), or null when it sets none. */
    val cameraSensorDegrees: Int? = null,
    /** How the frame's screen stands ([Frame.orientation]), or null to turn as Android says ([Orientation.ANY]). */
    val orientation: Orientation? = null,
    /** How the frame's screen sleeps ([Frame.sleepMode]). */
    val sleepMode: SleepMode = SleepMode.LOCK,
    /** Whether the device may run on a battery ([Frame.mayHaveBattery]). */
    val mayHaveBattery: Boolean = true,
    /** Whether the device may auto-rotate with an orientation sensor ([Frame.mayAutoRotate]). */
    val mayAutoRotate: Boolean = true,
    /**
     * What the device calls itself ([Frame.namedBy]). [NamedBy.MODEL] for one that ran the generic app, as an ordinary
     * device, before it had a frame: Home Assistant's actions carry its name (`esphome.<name>_…`), so an update keeps it.
     */
    val namedBy: NamedBy = NamedBy.FRAME,
    /** Whether this device frame ships a root frame agent (`frame-agent/`, docs/frame-agent.md) in its Kiln boot image. */
    val hasAgent: Boolean = false,
    /**
     * Whether Android's own Home and Device Admin dialogs work in setup's This device step. False on devices whose
     * firmware refuses those dialogs in UI (e.g. Meta Portal, where Kiln sets Home over ADB instead).
     */
    val offersSystemGrantDialogs: Boolean = true,
) {
    /**
     * frame.json's `name`: [brand], a space, then [modelName], the product's model as Home Assistant's device info gives
     * it. Not frame.json's `model`, which is the 3D body.
     */
    val name: String get() = "$brand $modelName"

    companion object {
        /**
         * The original lululemon Mirror. Its `boot` partition is signed and locked, so every Mirror keeps lululemon's
         * boot image, whatever `system` it runs; that image's fingerprint starts `mirror/mirror/` (read on the unit,
         * frames/lululemon-mirror/research/mirror-root.md). `ro.product.model` ("MSM8916 for arm64") and
         * `ro.build.fingerprint` (`Android/msm8916_64/…`) come from the community `system` image and name the
         * Qualcomm reference board, which other MSM8916 devices share.
         */
        val LULULEMON_MIRROR = DeviceFrame(
            "lululemon-mirror", "lululemon", "Studio Mirror",
            mark = { prop -> prop("ro.board.platform") == "msm8916" && prop("ro.bootimage.build.fingerprint").startsWith("mirror/mirror/") },
            // Kiln stamps the version into build.prop at flash time. Nothing installs on the Mirror from Home Assistant.
            release = { prop ->
                FrameRelease("lululemon-mirror", FrameRelease.stamp("lululemon-mirror", prop), GLASS_PANES[prop("ro.build.fingerprint")], MIRROR_INSTALL)
            },
            // 720p: about 950 MB of RAM, and the page's process was killed while the camera ran at 1080p (#679).
            cameraMaxPixels = 1280 * 720,
            // Its camera says 0 degrees, but with the screen at rotation 3 that turned every still upside down: the
            // sensor sits at 180 (frames/lululemon-mirror/research/camera-stock.md).
            cameraSensorDegrees = 180,
            // Upright is rotation 3 (frames/lululemon-mirror/research/image-patch.md). Kiln's first boot locks it, but
            // Android 6 turns auto-rotate on and rotation to 0 on every update of the app (#686), so the app asks
            // for portrait itself.
            orientation = Orientation.PORTRAIT_FIXED,
            // Android's display off leaves the TC358775 LVDS bridge out of sync, with lines across the screen until
            // the power is cut; lululemon's own app only ever turns the backlight to 0
            // (frames/lululemon-mirror/research/display-sleep-lines.md).
            sleepMode = SleepMode.BACKLIGHT_OFF,
            // A mirror on the wall, on mains: no battery.
            mayHaveBattery = false,
            // Fixed portrait mirror on the wall: no auto-rotation.
            mayAutoRotate = false,
        )

        /**
         * The Glass Panes images by their `ro.build.fingerprint`, for a Mirror flashed before Kiln stamped the frame
         * version (frames/lululemon-mirror/research/image-patch.md has both).
         */
        val GLASS_PANES = mapOf(
            "Android/msm8916_64/msm8916_64:6.0.1/MMB29M/11041605:userdebug/test-keys" to "Glass Panes image 1",
            "Android/msm8916_64/msm8916_64:6.0.1/MMB29M/11120023:userdebug/test-keys" to "Glass Panes image 2",
            "Android/msm8916_64/msm8916_64:6.0.1/MMB29M/11212248:userdebug/test-keys" to "Glass Panes image 3",
            "Android/msm8916_64/msm8916_64:6.0.1/MMB29M/12010416:userdebug/test-keys" to "Lemon Glass Panes 2AO v1.0.1226",
        )

        const val MIRROR_INSTALL = "To install it: flash the device again with Kiln, at ${FrameRelease.KILN}"

        /**
         * The NXP i.MX8M Mini lululemon Studio Mirror 1.1 (`mirror_v1_1`, Android 10 / Mirror OS 5.1.0).
         * Keeps its stock Android 10 OS (`system`/`vendor`/`product` verified over `dm-verity`) with a
         * Magisk (`arm64-v8a`) boot patch and `ro.board.platform=imx` (verified live on silicon, 2026-12-12,
         * frames/lululemon-mirror-1.1/research/hardware.md).
         */
        val LULULEMON_MIRROR_1_1 = DeviceFrame(
            "lululemon-mirror-1.1", "lululemon", "Studio Mirror 1.1",
            mark = { prop ->
                prop("ro.board.platform") == "imx" &&
                    prop("ro.product.device") == "mirror_v1_1" &&
                    prop("ro.bootimage.build.fingerprint").startsWith("Mirror/mirror_v1_1/")
            },
            // Signed frame bundles install over OTA from Home Assistant once stamped by Kiln.
            release = { prop ->
                val stamp = FrameRelease.stamp("lululemon-mirror-1.1", prop)
                FrameRelease("lululemon-mirror-1.1", stamp, install = if (stamp != null) null else MIRROR_INSTALL)
            },
            // Native 1080x1920 portrait wall mirror; fixed portrait with no orientation sensor.
            orientation = Orientation.PORTRAIT_FIXED,
            // Mains-powered wall mirror (healthd reports a static fake battery stub).
            mayHaveBattery = false,
            mayAutoRotate = false,
            // Ships the shared root frame agent (frames/lululemon-mirror-1.1/tools/root).
            hasAgent = true,
        )

        /**
         * The Apolosign Digital Calendar family (15.6", 21.5", and 27" FHD/4K; OEM Shenzhen Electron Technology,
         * Rockchip RK3576, Google EDLA-certified Android 15–16). Every calendar size shares `ro.product.model`
         * ("Apolosign Calendar", or the model code on select batches) and carries a unique `ro.product.device`
         * codename verified in Google Play's `supported_devices.csv` (frames/apolosign-calendar/research/hardware.md).
         * Commercial signage with a camera (`WF3289T`) and battery-powered portable TVs (`PackGo`/`StandMe`) are
         * intentionally excluded.
         */
        val APOLOSIGN_CALENDAR = DeviceFrame(
            id = "apolosign-calendar",
            brand = "Apolosign",
            modelName = "Digital Calendar",
            mark = { prop ->
                val device = prop("ro.product.device")
                val model = prop("ro.product.model")
                when (device) {
                    "FA1569T", "WF2189T" -> model == "Apolosign Calendar" || model == device
                    "FA2169T", "FA2769T", "FA2769T4K" -> model == "Apolosign Calendar"
                    "FA158AT", "WF1589T" -> model == device
                    else -> false
                }
            },
            // Corded VESA wall displays with no internal battery (confirmed on live 21.5" hardware logs).
            mayHaveBattery = false,
            // G-sensor supports landscape and portrait wall mounting.
            mayAutoRotate = true,
            // An ordinary app on it, since before the frame: batches without the product's name go by their model code.
            namedBy = NamedBy.MODEL,
        )

        /**
         * Corded picture-frame Meta / Facebook Portal models: Portal Mini 8" (`atlas`), Portal 10" 2nd gen (`omni`,
         * WD50JM) and 1st gen (`aloha`). Battery-powered Portal Go (`terry`) has [META_PORTAL_GO], Portal+ models have
         * [META_PORTAL_PLUS], and screenless Portal TV (`ripley`) is excluded.
         */
        val META_PORTAL = DeviceFrame(
            id = "meta-portal",
            brand = "Meta",
            modelName = "Portal",
            mark = { prop ->
                prop("ro.product.device") in PORTAL_DEVICES && PORTAL_MODEL.matches(prop("ro.product.model"))
            },
            // Keep Android's display awake under a black overlay at brightness 0 so Meta's Smart Camera presence
            // service stays active (full screen-off puts it into standby, and community reports also note wake
            // loops under lockNow). Also removes the need for Device Admin on Portal.
            sleepMode = SleepMode.BACKLIGHT_OFF,
            // Corded tabletop AC displays with no internal battery (Portal Go `terry` uses META_PORTAL_GO).
            mayHaveBattery = false,
            mayAutoRotate = true,
            // Keeps Home Assistant entity names stable if installed before this frame existed.
            namedBy = NamedBy.MODEL,
            // Portal UI reportedly refuses Android's Home dialog; Kiln sets Home over ADB.
            offersSystemGrantDialogs = false,
        )

        /**
         * Corded Meta / Facebook Portal+ models: Portal+ 14" 2nd gen (`cipher`, fixed landscape tilting arm) and
         * Portal+ 15.6" 1st gen (`ohana`). Shares the unrooted backlight-off + `READ_LOGS` presence setup of [META_PORTAL].
         */
        val META_PORTAL_PLUS = DeviceFrame(
            id = "meta-portal-plus",
            brand = "Meta",
            modelName = "Portal+",
            mark = { prop ->
                prop("ro.product.device") in PORTAL_PLUS_DEVICES && PORTAL_PLUS_MODEL.matches(prop("ro.product.model"))
            },
            sleepMode = SleepMode.BACKLIGHT_OFF,
            mayHaveBattery = false,
            mayAutoRotate = true,
            namedBy = NamedBy.MODEL,
            offersSystemGrantDialogs = false,
        )

        /**
         * Battery-powered Meta / Facebook Portal Go 10" (`terry`, hardware model `TN49KC`, FCC ID `2AGOZ-H38W`,
         * Android 10 / API 29) with charging dock. Separately recognized from corded [META_PORTAL] and
         * [META_PORTAL_PLUS] so [mayHaveBattery] stays true and standard [GenericAndroid.dock] behavior
         * (`Dock.IF_SEEN`) is preserved, while sharing backlight-only sleep and clean-room `READ_LOGS` presence
         * wake. Screenless Portal TV (`ripley`) remains excluded.
         */
        val META_PORTAL_GO = DeviceFrame(
            id = "meta-portal-go",
            brand = "Meta",
            modelName = "Portal Go",
            mark = { prop ->
                prop("ro.product.device") in PORTAL_GO_DEVICES && PORTAL_GO_MODEL.matches(prop("ro.product.model"))
            },
            sleepMode = SleepMode.BACKLIGHT_OFF,
            // Battery-powered portable Portal with charging dock: preserve normal battery diagnostics and power state.
            mayHaveBattery = true,
            mayAutoRotate = true,
            namedBy = NamedBy.MODEL,
            offersSystemGrantDialogs = false,
        )

        private val PORTAL_DEVICES = setOf("omni", "atlas", "aloha")
        private val PORTAL_MODEL = Regex("""^Portal(?:\s+Mini)?$""", RegexOption.IGNORE_CASE)
        private val PORTAL_PLUS_DEVICES = setOf("cipher", "ohana")
        private val PORTAL_PLUS_MODEL = Regex("""^Portal(?:\s+Plus|\+)$""", RegexOption.IGNORE_CASE)
        private val PORTAL_GO_DEVICES = setOf("terry")
        private val PORTAL_GO_MODEL = Regex("""^Portal(?:\s+Go)?$""", RegexOption.IGNORE_CASE)

        val ALL: List<DeviceFrame> = listOf(
            LULULEMON_MIRROR,
            LULULEMON_MIRROR_1_1,
            APOLOSIGN_CALENDAR,
            META_PORTAL,
            META_PORTAL_PLUS,
            META_PORTAL_GO,
        )

        /** The device frame whose mark this device carries, by its system properties ([prop]); null for any other device. */
        fun of(prop: (String) -> String): DeviceFrame? = ALL.firstOrNull { it.mark(prop) }

        /** An Android system property, "" when it isn't set or can't be read. */
        fun systemProperty(name: String): String = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String
        }.getOrNull().orEmpty()
    }
}
