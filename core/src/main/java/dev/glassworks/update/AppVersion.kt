/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

/**
 * A release version, `MAJOR.MINOR.PATCH[-PRERELEASE][+BUILD]` (SemVer 2.0.0), with an optional
 * leading `v` as in git tags. Ordering follows SemVer precedence: numeric core, then a pre-release
 * sorts before the release, identifiers compared numerically or lexically; build metadata is ignored.
 *
 * The same rule derives the Android versionCode (build-logic AppVersionCode.kt, docs/releasing.md "Versions"):
 * `major * 10000 + minor * 100 + patch`, so minor and patch must stay below 100. A beta `X.Y.0-beta.N` (N 1 to 49)
 * takes one of the 50 codes just below X.Y.0's, so it installs over the release before it, a later beta installs over
 * it, and X.Y.0 itself installs over every beta of it. Those codes are the previous minor's patches 50 to 99:
 * check-newer-than-released.sh refuses a beta whose code isn't above every release's. Any other pre-release has no
 * versionCode.
 */
data class AppVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<String> = emptyList(),
) : Comparable<AppVersion> {

    val isPreRelease: Boolean get() = preRelease.isNotEmpty()

    /** Deterministic versionCode (see class doc); null if out of range or a pre-release other than `X.Y.0-beta.N`. */
    val versionCode: Int?
        get() {
            if (major !in 0..9_999 || minor !in 0..99 || patch !in 0..99) return null
            val release = major * 10_000 + minor * 100 + patch
            if (preRelease.isEmpty()) return release
            val n = betaNumber ?: return null
            return if (patch == 0 && release >= BETA_ROOM) release - BETA_ROOM + n else null
        }

    /** N of a `-beta.N` pre-release (1 to [BETA_MAX]), else null. */
    val betaNumber: Int?
        get() = preRelease.takeIf { it.size == 2 && it[0] == "beta" && it[1].all(Char::isDigit) && it[1].length <= 2 }
            ?.get(1)?.toInt()?.takeIf { it in 1..BETA_MAX }

    override fun compareTo(other: AppVersion): Int {
        compareValues(major, other.major).let { if (it != 0) return it }
        compareValues(minor, other.minor).let { if (it != 0) return it }
        compareValues(patch, other.patch).let { if (it != 0) return it }
        // A version without pre-release identifiers has higher precedence.
        if (preRelease.isEmpty()) return if (other.preRelease.isEmpty()) 0 else 1
        if (other.preRelease.isEmpty()) return -1
        for (i in 0 until minOf(preRelease.size, other.preRelease.size)) {
            val c = compareIdentifier(preRelease[i], other.preRelease[i])
            if (c != 0) return c
        }
        return compareValues(preRelease.size, other.preRelease.size)
    }

    override fun toString(): String =
        "$major.$minor.$patch" + if (preRelease.isEmpty()) "" else "-" + preRelease.joinToString(".")

    companion object {
        /** The codes below a release that its betas may take. */
        const val BETA_ROOM = 50
        /** The highest beta number: beta.49 is the code just below its release's. */
        const val BETA_MAX = BETA_ROOM - 1

        private val RE = Regex(
            """^[vV]?(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})""" +
                """(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?$""",
        )

        /** Parses a version or tag (`1.2.3`, `v1.2.3-rc.1+abc`); null if it is not SemVer. */
        fun parse(s: String?): AppVersion? {
            val m = RE.matchEntire(s?.trim() ?: return null) ?: return null
            val pre = m.groupValues[4].takeIf { it.isNotEmpty() }?.split('.').orEmpty()
            // SemVer: numeric pre-release identifiers must not have leading zeros.
            if (pre.any { it.length > 1 && it.all(Char::isDigit) && it.startsWith('0') }) return null
            return AppVersion(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), pre)
        }

        private fun compareIdentifier(a: String, b: String): Int {
            val an = a.all(Char::isDigit)
            val bn = b.all(Char::isDigit)
            return when {
                an && bn -> compareValues(a.length, b.length).takeIf { it != 0 } ?: a.compareTo(b).coerceIn(-1, 1)
                an -> -1 // numeric identifiers have lower precedence than alphanumeric ones
                bn -> 1
                else -> a.compareTo(b).coerceIn(-1, 1)
            }
        }
    }
}
