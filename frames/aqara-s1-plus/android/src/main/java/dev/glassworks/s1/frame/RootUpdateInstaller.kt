package dev.glassworks.s1.frame

import android.os.SystemClock
import android.util.Log
import dev.glassworks.frame.RootUpdates
import dev.glassworks.radio.ShellProps
import dev.glassworks.radio.SysProps
import dev.glassworks.update.UpdateHelper
import dev.glassworks.update.UpdateManager

/**
 * Installs app updates through the root service in the S1's patched boot image ([UpdateHelper]),
 * silently. Boot images from before it have none ([S1Agent] doesn't offer `app-updates`), and the app falls back to
 * Android's PackageInstaller.
 */
class RootUpdateInstaller(
    private val props: SysProps = ShellProps,
    /** The boot image's names for the service and its status ([S1Names.updateService]). */
    private val names: S1Names = S1Names.of(props::peek),
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : RootUpdates {
    /**
     * At start: why the install the service did while this process was replaced failed, or null.
     * Success shows as the new installed version, so it is only logged.
     */
    override fun lastFailure(): String? {
        val st = UpdateHelper.parseStatus(props.get(names.updateStatus)) ?: return null
        when (st.state) {
            "ok" -> Log.i(TAG, "last root install: ok ${st.detail}")
            "error" -> { Log.w(TAG, "last root install failed: ${st.detail}"); return st.detail }
        }
        return null
    }

    /**
     * Starts the service for `files/update/pending.apk` and follows its status until it ends or [over]
     * says the attempt is over. [installing] gets each line for the update card. On success `pm`
     * replaces the app, which kills this process: the new version reads the result ([lastFailure]).
     * Returns why it failed, or null.
     *
     * While the status still reads `requested`, it sends the `ctl.start` again every [RESTART_EVERY_MS]. The
     * service keeps running after an update to compile it, and init ignores a start while it runs. The
     * service re-runs itself for a request it sees, but one that lands after its last check, just before it
     * exits, has nobody to take it: the next start does. A start while the service runs is ignored again.
     */
    override fun install(version: String, installing: (String) -> Unit, over: () -> Boolean): String? {
        props.set(names.updateStatus, "requested")
        props.set("ctl.start", names.updateService)
        installing("Installing $version (root update service)")
        val started = now()
        var lastStart = started
        var lastDetail = ""
        while (!over()) {
            val st = UpdateHelper.parseStatus(props.get(names.updateStatus))
            val waited = now() - started
            when (st?.state) {
                "ok" -> {
                    // Normally never seen: pm kills us first. Seen if pm didn't (e.g. same process kept).
                    Log.i(TAG, "root update service: ok ${st.detail}")
                    installing("Installed $version; restarting")
                    return null
                }
                "error" -> return "root update service: ${st.detail}"
                "running" -> if (st.detail != lastDetail) {
                    lastDetail = st.detail
                    Log.i(TAG, "root update service: ${st.detail}")
                }
                else -> if (waited > START_TIMEOUT_MS) {
                    return "the root update service did not start (${names.updateService})"
                } else if (st?.state == "requested" && now() - lastStart >= RESTART_EVERY_MS) {
                    lastStart = now()
                    props.set("ctl.start", names.updateService)
                }
            }
            try { props.sleep(1_000) } catch (_: InterruptedException) { return null }
        }
        return null
    }

    private companion object {
        const val TAG = UpdateManager.TAG
        const val START_TIMEOUT_MS = 30_000L
        /** How often an unanswered request starts the service again (init ignores it while it runs). */
        const val RESTART_EVERY_MS = 4_000L
    }
}
