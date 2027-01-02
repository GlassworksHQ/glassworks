/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import dev.glassworks.esphome.UpdateStateData
import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.FrameRelease
import dev.glassworks.i18n.Catalog

private val T = Catalog("update")

/**
 * One line said twice (docs/i18n.md): [ha] in English, what Home Assistant gets, and [shown], the same in the panel's
 * language at the moment it's read, for the panel's own screens.
 */
class Said(val ha: String, private val panel: () -> String) {
    val shown: String get() = panel()
    override fun toString() = ha

    companion object {
        val NOTHING = Said("") { "" }
    }
}

/** The version of a frame's own parts on this device (#139), as the Device page and Home Assistant show it. */
sealed interface FrameVersion {
    /** Home Assistant's version, in English. */
    val shown: String

    /** The Device page's version, in the panel's language. */
    val label: String

    /** Whether [latest] is newer than this. A device from before the stamps is older than every release. */
    fun olderThan(latest: AppVersion): Boolean

    /**
     * Stamped by Kiln or the S1's loader. [bundle] false: the loader's record says no bundle is loaded (none yet, or a
     * bad one), so the device runs its boot image's own copies under the boot image's version, and that version's
     * bundle is still an update (S1 frame 1.0.0: the boot image and the first bundle are both 1.0.0). Home Assistant
     * can't compare the shown "1.0.0 (boot image)" with "1.0.0", so it offers the update, as for [BeforeStamps].
     */
    data class Stamped(val version: AppVersion, val bundle: Boolean = true) : FrameVersion {
        override val shown get() = if (bundle) version.toString() else "$version ($BOOT_IMAGE)"
        override val label get() = if (bundle) version.toString() else T("update.frame.version.boot_image", "version" to version.toString())
        override fun olderThan(latest: AppVersion) = latest > version || (!bundle && latest == version)
    }

    /** Flashed before the stamps, or the stamp isn't a version. [image]: what it runs, when the frame can tell. */
    data class BeforeStamps(val image: String?) : FrameVersion {
        override val shown get() = "Before $FIRST" + image?.let { " ($it)" }.orEmpty()
        override val label get() = if (image == null) T("update.frame.version.before", "first" to FIRST)
            else T("update.frame.version.before_image", "first" to FIRST, "image" to image)
        override fun olderThan(latest: AppVersion) = true
    }

    companion object {
        /** The first frame version: frames start at 1.0.0, with Glassworks 1.0.0. */
        const val FIRST = "1.0.0"
        const val BOOT_IMAGE = "boot image"

        fun of(release: FrameRelease): FrameVersion =
            AppVersion.parse(release.stamp)?.let(::Stamped) ?: BeforeStamps(release.image)
    }
}

/** A frame release's signed bundle (release.yml, from frame.json's `release.frame.assets`): the zip the app stages for the loader, and its `.sha256`. */
data class FrameBundleAssets(val zip: ReleaseAsset, val sha256: ReleaseAsset) {
    companion object {
        /** The Release workflow's name for [frameId]'s bundle at [version]. */
        fun zipName(frameId: String, version: AppVersion) = "frame-bundle-$frameId-$version.zip"

        /** The bundle in [r] for [frameId] at [version], or null when the release has none (the Mirror's notice-only releases). */
        fun of(r: GithubRelease, frameId: String, version: AppVersion): FrameBundleAssets? {
            val name = zipName(frameId, version)
            fun one(n: String) = r.assets.singleOrNull { it.name == n }?.takeIf { Releases.isReleaseDownload(it.url, r.tag, n) }
            val zip = one(name)?.takeIf { it.size in 1..FrameBundleZip.MAX_ZIP } ?: return null
            val sha = one("$name.sha256") ?: return null
            return FrameBundleAssets(zip, sha)
        }
    }
}

/**
 * A published frame release: `frames/<id>/v<version>` on GitHub Releases. [bundle]: its signed bundle, on a frame whose
 * releases carry one (the S1's); null on the others, which install some other way ([FrameRelease.install]).
 */
data class FrameOffer(
    val version: AppVersion, val tag: String, val notes: String, val releaseUrl: String, val bundle: FrameBundleAssets? = null,
) {
    companion object {
        fun tagPrefix(frameId: String) = "frames/$frameId/v"

        /** The newest stable release of [frameId] in [releases], or null. Drafts, pre-releases and other tags are skipped. */
        fun newest(releases: List<GithubRelease>, frameId: String): FrameOffer? {
            val prefix = tagPrefix(frameId)
            return releases.asSequence()
                .filter { !it.draft && !it.prerelease && it.tag.startsWith(prefix) }
                .mapNotNull { r -> AppVersion.parse(r.tag.removePrefix(prefix))?.takeUnless { it.isPreRelease }?.let { r to it } }
                .maxByOrNull { it.second }
                ?.let { (r, v) -> FrameOffer(v, r.tag, r.body, r.htmlUrl.takeIf { it.startsWith("https://") }.orEmpty(), FrameBundleAssets.of(r, frameId, v)) }
        }
    }
}

/**
 * The Frame update entity (#139): this device's frame version and the newest release of its frame, and on a frame that
 * [installs] its bundles from here (the S1 with the loader), the install: download, check, stage, restart
 * ([FrameInstaller] drives it). Elsewhere nothing installs from here, and the card says how ([FrameRelease.install]).
 *
 * ```
 * IDLE --install, newer release with a bundle--> DOWNLOADING (%) --> CHECKING --> STAGING --> RESTARTING
 *   any phase --failure / timeout--> IDLE with "Install of frame X failed: why" on top of the summary
 * ```
 * A staged bundle loads at the restart, which ends this process; the new version comes from the loader's stamp at the
 * next start. Each install is an [Attempt]; calls for one that already ended are ignored. Thread-safe.
 */
class FrameUpdateModel(
    private val release: FrameRelease,
    private val title: String,
    /** Whether Install works on this device ([installs]); false: it says how instead. */
    val installs: Boolean = false,
) {
    enum class Phase { IDLE, DOWNLOADING, CHECKING, WAITING, STAGING, RESTARTING }

    data class Attempt(val id: Int, val offer: FrameOffer, val bundle: FrameBundleAssets)

    /** What [begin] did: started [Started.attempt], or refused, and why ([Refused.why], a sentence for the card). */
    sealed interface Begin {
        class Started(val attempt: Attempt) : Begin
        class Refused(val why: Said) : Begin {
            /** Why, in English: the log's. */
            val reason: String get() = why.ha
        }
    }

    private enum class Kind { NONE, INFO, ERROR }

    @Volatile var installed: FrameVersion = FrameVersion.of(release)
        private set

    /** Why the loader rejected the installed bundle at this boot ("" when it doesn't say); null when it didn't. */
    @Volatile var rejected: String? = null
        private set

    @Volatile private var checked = false
    @Volatile var offer: FrameOffer? = null
        private set

    private var attempt: Attempt? = null
    private var nextId = 1
    private var phase = Phase.IDLE
    private var phaseSince = 0L
    private var percent = 0
    private var status = Said.NOTHING
    private var kind = Kind.NONE

    @get:Synchronized val currentPhase: Phase get() = phase

    /** An install is running: the app update waits for it, and it for the app update. */
    val busy: Boolean get() = currentPhase != Phase.IDLE

    /** The bundle is being written to the device, or the restart that loads it is on its way. */
    val writing: Boolean get() = currentPhase.let { it == Phase.STAGING || it == Phase.RESTARTING }

    val updateAvailable: Boolean get() = newer() != null

    /** The last offer when it is newer than [installed], read once so a check landing meanwhile can't mix two offers. */
    private fun newer(): FrameOffer? = offer?.takeIf { installed.olderThan(it.version) }

    /** A check succeeded; [offer] is null when the frame has no release yet. */
    fun onChecked(offer: FrameOffer?) {
        this.offer = offer
        checked = true
    }

    /**
     * At start, on a frame that [installs]: the loader's [record]. No bundle loaded: the stamp is the boot image's own
     * version ([FrameVersion.Stamped.bundle]). A bad one: also [rejected], with the loader's [why] ([BundleAgent.rejected]).
     * A bundle staged and not loaded: an update whose restart didn't happen.
     */
    @Synchronized fun onLoaderRecord(record: FrameBundleState?, why: String? = null) {
        if (record == null) return
        (installed as? FrameVersion.Stamped)?.let { if (record.loaded == null) installed = it.copy(bundle = false) }
        rejected = if (record.state == "bad") why?.trim().orEmpty() else null
        val staged = record.staged
        if (staged != null && staged != record.loaded && phase == Phase.IDLE && kind == Kind.NONE) {
            setStatus(Said("Frame $staged is staged. It loads at the next restart.") { T("update.frame.staged", "version" to staged.toString()) }, Kind.INFO)
        }
    }

    /**
     * Starts an install of the newer release, or says why not. [busy]: why the device can't now (an app update), or
     * null. A refusal the person should see stays on the card until the next try; "up to date" doesn't.
     */
    @Synchronized fun begin(now: Long, busy: Said?): Begin {
        if (!installs) return Begin.Refused(release.install?.let { Said(it) { it } } ?: NOT_HERE)
        if (phase != Phase.IDLE) return Begin.Refused(ALREADY)
        if (busy != null) return refuse(busy)
        if (!checked) return Begin.Refused(NOT_CHECKED)
        val o = newer() ?: return Begin.Refused(UP_TO_DATE)
        val v = o.version.toString()
        val b = o.bundle ?: return refuse(Said("Frame $v has no bundle for this device.") { T("update.frame.no_bundle.sentence", "version" to v) })
        val a = Attempt(nextId++, o, b)
        attempt = a
        enter(Phase.DOWNLOADING, now)
        setStatus(Said("Downloading frame $v") { T("update.frame.downloading", "version" to v) }, Kind.INFO)
        return Begin.Started(a)
    }

    private fun refuse(why: Said): Begin.Refused {
        setStatus(Said("Not installed: ${why.ha}") { T("update.frame.not_installed", "why" to why.shown) }, Kind.ERROR)
        return Begin.Refused(why)
    }

    /** Whether [a] is still the running install. */
    @Synchronized fun isActive(a: Attempt): Boolean = attempt === a && phase != Phase.IDLE

    /** Download progress (0..1). True when the whole percent changed (worth publishing). */
    @Synchronized fun onProgress(a: Attempt, fraction: Double): Boolean {
        if (!isActive(a) || phase != Phase.DOWNLOADING) return false
        val p = (fraction.coerceIn(0.0, 1.0) * 100).toInt()
        if (p == percent) return false
        percent = p
        return true
    }

    /** [a] moved on to [p], with Home Assistant's card line [line]; the panel's says the same in its language. */
    @Synchronized fun onPhase(a: Attempt, p: Phase, now: Long, line: String) {
        if (!isActive(a) || p == Phase.IDLE) return
        enter(p, now)
        val v = a.offer.version.toString()
        setStatus(Said(line) {
            when (p) {
                Phase.CHECKING -> T("update.frame.checking", "version" to v)
                Phase.WAITING -> T("update.frame.waiting")
                Phase.STAGING -> T("update.frame.staging", "version" to v)
                Phase.RESTARTING -> T("update.frame.restarting", "version" to v)
                Phase.DOWNLOADING, Phase.IDLE -> T("update.frame.downloading", "version" to v)
            }
        }, Kind.INFO)
    }

    /** Ends [a] with an error, [reason] (the installer's, in English, also on the panel); false if it had already ended. */
    @Synchronized fun onFailed(a: Attempt, reason: String): Boolean = onFailed(a, Said(reason) { reason })

    /** Ends [a] with an error; false if it had already ended. */
    @Synchronized fun onFailed(a: Attempt, why: Said): Boolean {
        if (!isActive(a)) return false
        fail(why)
        return true
    }

    /** Ends an install stuck in one phase for too long; returns why, or null if nothing expired. */
    @Synchronized fun expire(now: Long): String? {
        val limit = when (phase) {
            Phase.IDLE -> return null
            Phase.DOWNLOADING -> UpdateModel.DOWNLOAD_TIMEOUT_MS
            Phase.CHECKING, Phase.RESTARTING -> UpdateModel.INSTALL_TIMEOUT_MS
            Phase.WAITING -> UPDATER_TIMEOUT_MS
            Phase.STAGING -> STAGING_TIMEOUT_MS
        }
        if (now - phaseSince < limit) return null
        val stuck = phase
        val reason = if (stuck == Phase.WAITING) T.english("update.frame.timed_out.waiting")
            else "timed out while ${stuck.name.lowercase()}"
        val why = Said(reason) {
            when (stuck) {
                Phase.CHECKING -> T("update.frame.timed_out.checking")
                Phase.WAITING -> T("update.frame.timed_out.waiting")
                Phase.STAGING -> T("update.frame.timed_out.staging")
                Phase.RESTARTING -> T("update.frame.timed_out.restarting")
                Phase.DOWNLOADING, Phase.IDLE -> T("update.frame.timed_out.downloading")
            }
        }
        fail(why)
        return why.ha
    }

    /** The Device page's Frame version row: the installed version, and the newer one with how to install it. */
    fun detail(): String {
        val why = rejected
        val shown = when {
            why == null -> installed.label
            why.isEmpty() -> T("update.frame.detail.rejected", "version" to installed.label)
            else -> T("update.frame.detail.rejected_why", "version" to installed.label, "why" to why)
        }
        val o = newer() ?: return shown
        // How to install it is the frame's own words (frame.json), in English until frames carry their languages.
        return T("update.frame.detail.out", "detail" to shown, "version" to o.version.toString()) + release.install?.let { ". $it" }.orEmpty()
    }

    /** Home Assistant's card line for a [rejected] bundle. */
    private fun rejectedLine(): String? = rejected?.let { w ->
        "The frame bundle was rejected at boot" + w.ifEmpty { null }?.let { " ($it)" }.orEmpty() + ", so the panel runs its boot image's copies."
    }

    /** The Device page's Frame update row, on a frame that [installs]: what Install does now, or how the last one went. */
    @Synchronized fun installLine(): String {
        val o = newer()
        return when {
            phase == Phase.DOWNLOADING -> T("update.frame.progress", "status" to status.shown, "percent" to percent)
            phase != Phase.IDLE || status.ha.isNotEmpty() -> status.shown
            !checked -> T("update.frame.not_checked")
            o == null -> T("update.frame.up_to_date")
            o.bundle == null -> T("update.frame.no_bundle", "version" to o.version.toString())
            else -> T("update.frame.out", "version" to o.version.toString())
        }
    }

    // HA clears a skip when latest_version changes, even with missing_state set. Don't send
    // the installed version as a placeholder before the first successful check (#1964).
    fun entityState(): UpdateStateData? = if (checked) view() else null

    @Synchronized fun view(): UpdateStateData {
        val o = newer()
        val now = listOfNotNull(rejectedLine(), status.ha.takeIf { it.isNotEmpty() }).joinToString("\n")
        val top = listOfNotNull(release.install, now.ifEmpty { null }).joinToString("\n")
        return UpdateStateData(
            missingState = !checked,
            inProgress = phase != Phase.IDLE,
            hasProgress = phase == Phase.DOWNLOADING,
            progress = if (phase == Phase.DOWNLOADING) percent.toFloat() else 0f,
            currentVersion = installed.shown,
            // Up to date (or not checked yet): latest = installed, which Home Assistant shows as no update (UpdateModel.view).
            latestVersion = o?.version?.toString() ?: installed.shown,
            title = title,
            releaseSummary = when {
                o != null -> Releases.summary(o.notes, top)
                now.isNotEmpty() -> Releases.summary("", now)
                else -> ""
            },
            releaseUrl = o?.releaseUrl.orEmpty(),
        )
    }

    private fun fail(why: Said) {
        val v = attempt?.offer?.version?.toString()
        attempt = null
        enter(Phase.IDLE, phaseSince)
        setStatus(Said("Install of ${if (v == null) "the frame update" else "frame $v"} failed: ${why.ha}") {
            if (v == null) T("update.frame.failed_update", "why" to why.shown) else T("update.frame.failed", "version" to v, "why" to why.shown)
        }, Kind.ERROR)
    }

    private fun enter(p: Phase, now: Long) {
        phase = p
        phaseSince = now
        if (p != Phase.DOWNLOADING) percent = 0
    }

    private fun setStatus(s: Said, k: Kind) {
        status = s
        kind = k
    }

    companion object {
        /**
         * Whether [release]'s bundles install from Home Assistant on this device: the frame says it installs from there
         * ([FrameRelease.install] null: the S1 with its loader) and its agent declares [AgentCapability.FRAME_BUNDLE]
         * (frame.json's `agent.capabilities`). Frame data only, no device read: the release must also carry a bundle.
         */
        fun installs(release: FrameRelease, agent: FrameAgent): Boolean =
            release.install == null && AgentCapability.FRAME_BUNDLE in agent.declared

        /** Beta.2 can wait 10 minutes for memory and then compile for about 3. Allow 2 more for a slow panel. */
        const val UPDATER_TIMEOUT_MS = 15 * 60_000L
        /** The loader copies up to 96 MiB and checks each file: more time than an APK install. */
        const val STAGING_TIMEOUT_MS = 15 * 60_000L
        val NOT_HERE = Said("Frame updates don't install from here on this device.") { T("update.frame.not_here") }
        val ALREADY = Said("A frame update is installing already.") { T("update.frame.already") }
        val NOT_CHECKED = Said("The panel hasn't checked for frame updates yet. Try again in a minute.") { T("update.frame.not_checked_yet") }
        val UP_TO_DATE = Said("The frame is up to date.") { T("update.frame.up_to_date_sentence") }
    }
}
