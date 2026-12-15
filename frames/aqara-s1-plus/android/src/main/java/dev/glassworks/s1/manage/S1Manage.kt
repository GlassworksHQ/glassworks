package dev.glassworks.s1.manage

import dev.glassworks.i18n.Catalog
import dev.glassworks.s1.frame.S1Names
import android.content.Context
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.SignInServer
import dev.glassworks.auth.ThreadJoin
import dev.glassworks.manage.AppManage
import dev.glassworks.manage.LogSource
import java.io.File

private val T = Catalog("s1")

/**
 * The S1's Manage page (#33): the core's [AppManage], plus what only the S1 has. The radio's row links the
 * Thread network share, the QR pages serve the Thread join, the diagnostics end with the root side's
 * properties, the log names the radio, time zone and wall base, and the Security page lets computers in over USB
 * adb through the frame agent ([S1AdbComputers]).
 */
class S1Manage(
    context: Context, runtime: GlassworksRuntime, signIn: SignInServer, tokens: HaTokenClient, prefs: KioskPrefs,
    /** The version the page shows ([dev.glassworks.platform.AppBuild.shown]); a test passes a test build's. */
    version: String = runtime.build.shown,
) : AppManage(context, runtime, signIn, tokens, prefs, version, S1) {

    companion object {
        const val TAG = AppManage.TAG

        /** How long a restart or reboot waits, so the page that started it reaches the browser first. */
        const val ACTION_DELAY_MS = AppManage.ACTION_DELAY_MS

        /** The S1's log tags, in words, for the Manage log: its own, then the core's. The rest (Gecko, Android) stays out. */
        fun logSource(tag: String): String? = s1LogSource(tag) ?: AppManage.logSource(tag)

        private fun s1LogSource(tag: String): String? = when {
            tag.startsWith("Glassworks.Radio") -> LogSource.RADIO
            tag.startsWith("Glassworks.TimeZone") -> LogSource.TIME_ZONE
            tag == "Glassworks.Base" -> LogSource.WALL_BASE
            else -> null
        }


        internal val S1 = Own(
            paneLinks = { id -> if (id == "radio") listOf(T("s1.manage.thread_link") to ThreadJoin.PATH) else emptyList() },
            qrPaths = setOf(ThreadJoin.PATH, SignInServer.THREAD_CONTINUE, ThreadJoin.CALLBACK),
            diagnostics = {
                appendLine()
                appendLine("Root side:")
                // The boot image's names: the loader's on a frame loader image, else 0.4.3's (S1Names).
                for (k in S1Names.of(AppManage::prop).diagnostics) appendLine("  $k = ${AppManage.prop(k)}")
            },
            logSource = ::s1LogSource,
            licence = { T("s1.manage.licence") },
            usb = { context, dir, event -> usbComputers(AppManage::prop, context.filesDir, dir, event) },
        )

        /**
         * The computers over USB adb, which the frame agent keeps in adb_keys: on a frame loader image only. Manage
         * builds this once, maybe before the agent has started, so whether the agent keeps them is read on every page
         * ([S1AdbComputers.notice]): an older agent, or one not started yet, gets the cards with a notice.
         */
        internal fun usbComputers(prop: (String) -> String, files: File, dir: File, event: (String) -> Unit): S1AdbComputers? =
            if (S1Names.of(prop) !== S1Names.LOADER) null
            else S1AdbComputers(File(S1AdbComputers.PUB), File(files, S1AdbComputers.REQUEST), File(dir, "adb-notes.json"), event,
                agentStatus = { prop(S1AdbComputers.STATUS) }, authStatus = { prop(S1AdbComputers.AUTH) },
                netStatus = { prop(S1AdbComputers.NETWORK) })
    }
}
