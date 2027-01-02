/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import dev.glassworks.platform.PackageFacts
import dev.glassworks.platform.Platform
import java.io.File
import java.security.MessageDigest

/**
 * Gets a release's APK into [dir] and checks it against the release's SHA-256 and this app ([ApkCheck]): the one way
 * for the wall panel's updates ([UpdateManager]) and Glassworks Pocket's. Runs on the caller's thread, and throws what
 * the network or the storage throws.
 */
internal class ApkDownload(private val context: Context, private val http: UpdateHttp, private val dir: File) {

    /** What [get] came to. [Stopped]: the caller said it's over. */
    sealed class Result {
        class Ready(val apk: File, val sha256: ByteArray) : Result()
        class Refused(val why: Why, val reason: String) : Result()
        data object Stopped : Result()
        /** The one that was here already isn't the release's, and is gone: it would have to be downloaded again. */
        data object Unusable : Result()
    }

    /**
     * [RELEASE]: the release or the file isn't what it should be. [SHORT]: the download ended early. [KEY]: it's the
     * release's file, for this app, and this app is signed with another key.
     */
    enum class Why { STORAGE, RELEASE, SHORT, KEY }

    interface Progress {
        /** The caller has given up on it: asked as the bytes come in. */
        fun over(): Boolean
        fun downloaded(fraction: Double)
        /** All of it is there. */
        fun complete()
        fun verifying() {}
    }

    private val pending get() = File(dir, UpdateHelper.PENDING_NAME)

    /** [offer]'s APK, checked, at `pending.apk`. With [reuse], one that's there already and is the release's stays. */
    fun get(offer: UpdateOffer, progress: Progress, reuse: Boolean = false): Result {
        // A Google Play build's offer has no APK (#1499); it never gets here, as Install opens Play instead.
        val apk = offer.apk ?: return refused("the release has no APK for this app")
        val sha = offer.sha256 ?: return refused("the release has no .sha256 for this app")
        if (!reuse) cleanup() else discardPart()
        if (!dir.isDirectory && !dir.mkdirs()) return Result.Refused(Why.STORAGE, "cannot create ${dir.path}")

        // One of another size is an older release's.
        val kept = pending.takeIf { reuse && it.isFile && it.length() == apk.size }
        if (kept == null) pending.delete()
        if (kept == null) full(apk)?.let { return it }
        if (progress.over()) return Result.Stopped
        val expected = Releases.parseSha256(http.text(sha.url, Releases.MAX_SHA_BYTES), apk.name) ?: return refused("malformed ${sha.name}")
        apk.digest?.let { gh -> if (!gh.contentEquals(expected)) return refused("${sha.name} disagrees with GitHub's digest of ${apk.name}") }

        if (kept != null) {
            if (recheck(kept, expected, offer.version) == null) return Result.Ready(kept, expected)
            return if (kept.delete()) Result.Unusable else Result.Refused(Why.STORAGE, kept.path)
        }
        if (progress.over()) return Result.Stopped
        val part = File(dir, PART)
        var renamed = false
        try {
            val digest = when (val got = download(apk, part, progress)) {
                is Got.Bytes -> got.digest
                is Got.Not -> return got.why
            }
            if (!digest.contentEquals(expected)) return refused(mismatch(digest, expected))
            progress.verifying()
            refusal(part, offer.version)?.let { return it }
            if (!part.renameTo(pending)) return Result.Refused(Why.STORAGE, "cannot move the APK into place")
            renamed = true
            return Result.Ready(pending, expected)
        } finally {
            if (!renamed) part.delete()
        }
    }

    /** Why [apk], downloaded before, mustn't be installed as [version]; null when it still may. */
    fun recheck(apk: File, sha256: ByteArray, version: AppVersion): String? {
        val md = MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { input ->
            val buf = ByteArray(BUFFER)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        val digest = md.digest()
        return if (digest.contentEquals(sha256)) refusal(apk, version)?.reason else mismatch(digest, sha256)
    }

    private fun mismatch(got: ByteArray, expected: ByteArray) =
        "SHA-256 mismatch (got ${Releases.hex(got).take(16)}…, release says ${Releases.hex(expected).take(16)}…)"

    fun cleanup() {
        dir.listFiles()?.forEach { it.delete() }
    }

    /** Removes a half-written download, leaving any finished `pending.apk` in place. */
    fun discardPart() {
        File(dir, PART).delete()
    }

    private fun full(apk: ReleaseAsset): Result? = dir.usableSpace.takeIf { it < room(apk) }
        ?.let { Result.Refused(Why.STORAGE, "not enough storage (${it / 1_048_576} MiB free)") }

    /** There's room for Android's own copy of [apk]. */
    fun fits(apk: File): Boolean = dir.usableSpace >= apk.length() + FREE_SPACE_MARGIN

    private fun refused(reason: String) = Result.Refused(Why.RELEASE, reason)

    private sealed class Got {
        class Bytes(val digest: ByteArray) : Got()
        class Not(val why: Result) : Got()
    }

    /** Streams the APK into [part], reporting progress; its SHA-256, or why not. */
    private fun download(apk: ReleaseAsset, part: File, progress: Progress): Got {
        fun not(reason: String, why: Why = Why.RELEASE) = Got.Not(Result.Refused(why, reason))
        val c = http.get(apk.url)
        try {
            http.checkOk(c)
            val len = c.contentLength.toLong() // an Int is enough under MAX_APK_BYTES; contentLengthLong is API 24 (#198)
            if (len > Releases.MAX_APK_BYTES) return not("download too large ($len bytes)")
            if (apk.size > 0 && len > 0 && len != apk.size) return not("size $len differs from the release's ${apk.size}")
            val total = if (len > 0) len else apk.size
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L
            c.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(BUFFER)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (progress.over()) return Got.Not(Result.Stopped)
                        done += n
                        if (done > Releases.MAX_APK_BYTES || (total > 0 && done > total)) return not("download larger than announced")
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                        if (total > 0) progress.downloaded(done.toDouble() / total)
                    }
                    out.fd.sync()
                }
            }
            if (total > 0 && done != total) return not("download incomplete ($done of $total bytes)", Why.SHORT)
            progress.complete()
            return Got.Bytes(md.digest())
        } finally {
            c.disconnect()
        }
    }

    /** PackageManager facts about [apk] vs this app, through [ApkCheck]. */
    @Suppress("DEPRECATION")
    private fun refusal(apk: File, expected: AppVersion): Result.Refused? {
        val pm = context.packageManager
        // Both flags: on Android 9/10, getPackageArchiveInfo with only GET_SIGNING_CERTIFICATES leaves
        // signingInfo null for a downloaded (not installed) APK, so a signed release looked unsigned
        // (found on the panel with 0.4.0). GET_SIGNATURES still fills `signatures` there.
        val flags = if (Platform.hasSigningInfo) {
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(apk.path, flags)?.let(::facts)
        val installed = facts(pm.getPackageInfo(context.packageName, flags))
        val reason = ApkCheck.refusal(archive, installed, expected) ?: return null
        val key = archive != null && archive.packageName == installed.packageName && ApkCheck.differentKey(archive, installed)
        return Result.Refused(if (key) Why.KEY else Why.RELEASE, reason)
    }

    @Suppress("DEPRECATION")
    private fun facts(p: PackageInfo): ApkFacts {
        val signers = ApkCheck.pickSigners(PackageFacts.signers(p), p.signatures?.map { it.toByteArray() })
        return ApkFacts(p.packageName.orEmpty(), p.versionName, PackageFacts.versionCode(p), signers)
    }

    companion object {
        private const val PART = "download.part"
        private const val BUFFER = 64 * 1024
        private const val FREE_SPACE_MARGIN = 32L * 1024 * 1024

        /** The storage an update takes: the download, and Android's copy of it. */
        fun room(apk: ReleaseAsset): Long = apk.size.coerceAtLeast(0) * 2 + FREE_SPACE_MARGIN

        /**
         * Hands [apk] to Android's installer as an update of this app, in a session of its own. [ready] hears the session's
         * id once the APK is in it, and gives what Android is to answer to. A session that can't be handed over is gone again.
         */
        fun commit(context: Context, apk: File, ready: (Int) -> android.content.IntentSender) {
            val pi = context.packageManager.packageInstaller
            val id = pi.createSession(UpdateManager.sessionParams(context.packageName, apk.length(), Platform))
            var handedOver = false
            try {
                pi.openSession(id).use { s: PackageInstaller.Session ->
                    s.openWrite("base.apk", 0, apk.length()).use { out ->
                        apk.inputStream().use { it.copyTo(out, BUFFER) }
                        s.fsync(out)
                    }
                    s.commit(ready(id))
                }
                handedOver = true
            } finally {
                if (!handedOver) runCatching { pi.abandonSession(id) }
            }
        }
    }
}
