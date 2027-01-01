package dev.glassworks.s1.frame

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.FrameRelease
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.RadioSetting
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.pane.Pane
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed
import dev.glassworks.update.SilentUpdates
import dev.glassworks.update.UpdateChannelRow
import dev.glassworks.s1.PanePrefs
import dev.glassworks.s1.base.CloudStatus
import dev.glassworks.s1.frame.BootWriter.Loader
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ShellProps
import dev.glassworks.radio.SysProps
import dev.glassworks.radio.ui.RadioStep
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors

private val T = Catalog("s1")

/**
 * The S1's Device page ([dev.glassworks.frame.Frame.deviceSection]): what belongs to the device and to no
 * pane. Block Aqara cloud (the wall base pane's setting and Home Assistant entity, `block_aqara_cloud`; the
 * pane still applies it), the cloud daemon's state, which of Aqara's apps are turned off
 * (frames/aqara-s1-plus/tools/debloat/debloat.sh), the radio's mode, which opens the Radio pane, and whether
 * app updates install silently (the boot image's root update service, #422), whether boot has the frame loader (the
 * boot writer's record, #139 route 2), and the frame version (#139).
 */
class S1Device(
    private val cloud: AqaraCloud,
    private val props: SysProps = ShellProps,
    /** Where `getprop` runs: never on the main thread, which builds this page every couple of seconds. */
    private val reader: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "s1-device").apply { isDaemon = true } },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    /** The boot writer's record (/data/glassworks-pub/boot-writer); a test passes its own. */
    private val record: () -> BootWriter.Record? = { BootWriter.read() },
) {
    private val values = ConcurrentHashMap<String, String>()
    private val readAt = ConcurrentHashMap<String, Long>()

    @Volatile private var loaderState: Loader? = null

    /** Read off the main thread, at most once per [STALE_MS] for each key. */
    private fun refresh(key: String, read: () -> Unit) {
        val now = clock()
        val last = readAt[key]
        if (last == null || now - last > STALE_MS) {
            readAt[key] = now
            reader.execute { read() }
        }
    }

    private fun cached(key: String, read: () -> String): String? {
        refresh(key) { values[key] = read() }
        return values[key]
    }

    /** [installs]: frame updates install from here ([dev.glassworks.update.FrameUpdateModel.installs]): the Device page has an Install row. */
    fun section(context: Context, release: FrameRelease? = null, installs: Boolean = false, running: (String) -> Pane?): SettingsSection {
        val wallBase = PanePrefs(context).wallBase
        return SettingsSection(GenericAndroid.DEVICE, TITLE, listOfNotNull(
            // Keyed by its English title: other panels copy it by that name (Manage).
            SettingsItem.Switch(BLOCK_TITLE, T("s1.device.block.detail"), { wallBase.blockAqaraCloud }) { v, done ->
                wallBase.blockAqaraCloud = v
                done(null)
            }.keyed("Block Aqara cloud"),
            SettingsItem.Info({ DAEMON_TITLE }, { daemon(running) }),
            SettingsItem.Info({ NETWORK_TITLE }, { network() }),
            appsReadable(context).takeIf { it }?.let { SettingsItem.Info({ APPS_TITLE }, { apps(context) }) },
            SettingsItem.Link(RADIO_TITLE, radioMode(running), section = "radio").keyed("Radio mode"),
            GenericAndroid.silentUpdatesItem(context) { rootService()?.let { SilentUpdates.read(context, it) } },
            SettingsItem.Info({ T("s1.device.loader.title") }, ::loader),
            UpdateChannelRow.item(context),
            *release?.let { GenericAndroid.frameVersionItems(context, it, installs) }.orEmpty().toTypedArray(),
        ))
    }

    /** Whether this boot image has the root update service; null until the first getprop lands. */
    private fun rootService(): SilentUpdates.Root? =
        cached("root") { S1Agent(props).offers(AgentCapability.APP_UPDATES).toString() }?.let { if (it.toBoolean()) SilentUpdates.Root.PRESENT else SilentUpdates.Root.MISSING }

    /** Cache the state, so even a cached value follows the language of the open menu and the next Manage request. */
    private fun loader(): String {
        refresh("loader") {
            loaderState = BootWriter.loader(
                record(), props.get(BootWriter.LOADER_PROP).isNotBlank(), BootWriter.helperCanWrite(props.get(BootWriter.HELPER_PROP)),
            )
        }
        return loaderState?.let { loaderText(it) } ?: T("s1.device.checking")
    }

    /** What the wall base pane says of the daemon (`aqara_cloud`), else init's word for it. */
    private fun daemon(running: (String) -> Pane?): String =
        running("wall-base")?.entities()?.firstOrNull { it.objectId == "aqara_cloud" }?.shownState()?.takeIf { it.isNotBlank() && it != CloudStatus.UNKNOWN }
            ?.let(CloudStatus::inWords)
            ?: cached("daemon", cloud::daemonState)?.ifBlank { null }?.let(CloudStatus::inWords) ?: T("s1.device.unknown")

    /** The frame agent's block of Aqara's internet access, in a few words ([AqaraCloud.BLOCK_STATUS]). */
    private fun network(): String = cached("network", cloud::networkBlock)?.let(::networkText) ?: T("s1.device.checking")

    /** The radio pane's `Radio mode`, else the mode the root helper was asked for. */
    private fun radioMode(running: (String) -> Pane?): String =
        running("radio")?.entities()?.firstOrNull { it.objectId == "radio_mode" }?.shownState()?.takeIf { it.isNotBlank() }
            // The entity keeps its English for Home Assistant; this row is in the panel's language.
            ?.let { shown -> RadioMode.fromLabel(shown)?.let(RadioStep::modeLabel) ?: shown }
            ?: cached("radio") { S1Agent(props).radio.setting(RadioSetting.MODE) }?.let { RadioStep.modeLabel(RadioMode.fromId(it) ?: RadioMode.OFF) } ?: T("s1.device.unknown")

    /** The app can see Aqara's apps (Android 10 lets it); on another firmware none is there and the row is left out. */
    private fun appsReadable(context: Context): Boolean = AQARA_APPS.keys.any { state(context, it) != null }

    /** "Turned off: Cloud manager, Firmware updater (2 of 10)", or "None turned off". */
    private fun apps(context: Context): String {
        val states = AQARA_APPS.keys.associateWith { state(context, it) }.filterValues { it != null }
        val off = states.filterValues { it == false }.keys.map(::appName)
        return if (off.isEmpty()) T("s1.device.apps.none_off")
            else T("s1.device.apps.off", "apps" to off.joinToString(T("s1.device.apps.separator")), "off" to off.size, "of" to states.size)
    }

    /** True while the app is on, false while turned off, null when it isn't installed or can't be read. */
    private fun state(context: Context, pkg: String): Boolean? = runCatching {
        when (context.packageManager.getApplicationEnabledSetting(pkg)) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> false
            else -> true
        }
    }.getOrNull()

    companion object {
        const val TITLE = "S1 Plus"
        val BLOCK_TITLE: String get() = T("s1.device.block")
        val DAEMON_TITLE: String get() = T("s1.device.daemon")
        val NETWORK_TITLE: String get() = T("s1.device.network")
        val APPS_TITLE: String get() = T("s1.device.apps")
        val RADIO_TITLE: String get() = T("s1.device.radio")
        const val STALE_MS = 5_000L

        internal fun writerDetail(record: BootWriter.Record): String {
            val code = record.code ?: return record.detail
            return T.text("s1.writer.${code.name.lowercase()}", record.arguments)
        }

        internal fun loaderText(state: Loader): String = when (state) {
            is Loader.InstalledOverAir -> {
                val date = DateFormat.getDateInstance(DateFormat.MEDIUM, Language.locale).format(Date(state.epoch * 1000))
                T("s1.device.loader.dated", "date" to date)
            }
            Loader.Installed -> T("s1.device.loader.yes")
            is Loader.CheckFailed -> T("s1.device.loader.check_failed", "detail" to writerDetail(state.record))
            is Loader.Error -> T("s1.device.loader.error", "detail" to writerDetail(state.record))
            Loader.Restarting -> T("s1.device.loader.restarting")
            Loader.Downloading -> T("s1.device.loader.downloading")
            is Loader.Installing -> T("s1.device.loader.installing", "detail" to writerDetail(state.record))
            is Loader.NotInstalled -> T("s1.device.loader.not_installed", "detail" to writerDetail(state.record))
            Loader.Pending -> T("s1.device.loader.pending")
            Loader.NoHelper -> T("s1.device.loader.no_helper", "kiln" to FrameRelease.KILN)
        }

        /** The agent's status as the row says it: blocked (and whether names are checked), allowed, or why not. */
        fun networkText(status: String): String = when {
            status.isBlank() -> T("s1.device.network.cant_block")
            status == "off" -> T("s1.device.network.allowed")
            status.startsWith("on:") && status.contains("names not checked") -> T("s1.device.network.blocked_names")
            status.startsWith("on:") -> T("s1.device.network.blocked")
            else -> T("s1.device.network.not_blocked", "why" to status.removePrefix("error: "))
        }

        /** frames/aqara-s1-plus/tools/debloat/debloat.sh's list and its launcher, in its order, with a name for each. */
        val AQARA_APPS: Map<String, String> get() = mapOf(
            "com.aqara.inhome.manager" to T("s1.device.app.manager"),
            "com.lumi.ota" to T("s1.device.app.ota"),
            "com.aqara.inhome.vassistant" to T("s1.device.app.assistant"),
            "com.aqara.inhome.embedded_chat" to T("s1.device.app.chat"),
            "com.aqara.music" to T("s1.device.app.music"),
            "com.lumi.siri" to T("s1.device.app.homekit"),
            "com.lumi.dream" to T("s1.device.app.screensaver"),
            "com.lumi.aging" to T("s1.device.app.burn_in"),
            "com.lumi.factory" to T("s1.device.app.factory"),
            "com.aqara.inhome.launcher" to T("s1.device.app.launcher"),
        )

        /** [pkg]'s name in the panel's language, from [AQARA_APPS]. */
        fun appName(pkg: String): String = AQARA_APPS.getValue(pkg)
    }
}
