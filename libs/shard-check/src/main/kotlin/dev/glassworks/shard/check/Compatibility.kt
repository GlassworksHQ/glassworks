/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import dev.glassworks.shard.format.ShardManifest

/**
 * Whether a shard runs on one frame.
 *
 * @property frame The frame's id, as in `frames/<id>`.
 * @property name Its name.
 * @property verdict Whether it runs there.
 * @property reason Why not, or what it depends on; empty when it runs.
 */
public class Compatibility internal constructor(public val frame: String, public val name: String, public val verdict: Verdict, public val reason: String) {
    /** Whether a shard runs on a frame. */
    public enum class Verdict {
        /** It installs and has everything it needs. */
        RUNS,

        /** It installs, and part of it needs hardware the frame doesn't have. Or the frame doesn't say whether it has what the shard needs. */
        DEPENDS,

        /** The frame's Glassworks refuses it, or it can't do its job there. */
        NO,
    }

    /** The frames Glassworks runs on, from the repo's own data. */
    public companion object {
        private const val UNKNOWN = "?"

        /**
         * [manifest] against every frame. [requires] is the hardware the shard is useless without (`microphone`,
         * `speaker`, `camera`), as its catalog entry says; what it only [ShardManifest.uses] makes a frame without it
         * [Verdict.DEPENDS]. Throws [IllegalArgumentException] when [requires] names anything else.
         */
        public fun of(manifest: ShardManifest, requires: List<String> = emptyList()): List<Compatibility> {
            val unknown = requires - HARDWARE.toSet()
            require(unknown.isEmpty()) { "requires is any of ${HARDWARE.joinToString()}, not ${unknown.joinToString()}" }
            return checkNotNull(resource("frames.tsv")) { "shard-check was built without the frames" }
                .lines().filter { it.isNotBlank() }.map { row ->
                    val (id, name, api, abis, provides) = row.trimEnd('\r').split('\t')
                    val (verdict, reason) = judge(manifest, requires, api, abis, provides)
                    Compatibility(id, name, verdict, reason)
                }
        }

        private fun judge(m: ShardManifest, requires: List<String>, api: String, abis: String, provides: String): Pair<Verdict, String> {
            val sdk = api.toIntOrNull()
            if (sdk != null && sdk < m.minSdk) return Verdict.NO to "needs Android API ${m.minSdk}; it has $sdk"
            val (verdict, reason) = judgeHardware(m, requires, abis, provides)
            // A frame that's many devices, or one with more than one Android: no shard needs less than MIN_SDK.
            if (sdk != null || m.minSdk <= ShardManifest.MIN_SDK || verdict == Verdict.NO) return verdict to reason
            return Verdict.DEPENDS to listOf("needs Android API ${m.minSdk}", reason).filter { it.isNotEmpty() }.joinToString("; ")
        }

        private fun judgeHardware(m: ShardManifest, requires: List<String>, abis: String, provides: String): Pair<Verdict, String> {
            if (m.abis.isNotEmpty() && abis != UNKNOWN) {
                val offered = abis.split(',')
                if (offered.none { it in m.abis }) return Verdict.NO to "no native libraries for ${offered.joinToString()}"
                // The app runs as one ABI, and which one varies on a frame that lists two.
                val missing = offered.filter { it !in m.abis }
                if (missing.isNotEmpty()) return Verdict.DEPENDS to "no native libraries for ${missing.joinToString()}"
            }
            val hardware = HARDWARE.filter { it in m.uses || it in requires }
            if (provides == UNKNOWN) {
                return if (hardware.isEmpty()) Verdict.RUNS to "" else Verdict.DEPENDS to "needs a ${hardware.joinToString(" and a ")}"
            }
            val missing = hardware.filter { it !in provides.split(',') }
            return when {
                missing.isEmpty() -> Verdict.RUNS to ""
                missing.any { it in requires } -> Verdict.NO to "no ${missing.joinToString(" or ")}"
                else -> Verdict.DEPENDS to "no ${missing.joinToString(" or ")}"
            }
        }

        private val HARDWARE = listOf("microphone", "speaker", "camera")
    }
}
