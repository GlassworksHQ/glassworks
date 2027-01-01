package dev.glassworks.shellyxl.relay

import android.system.Os
import java.io.File

/**
 * The i-series base behind the panel, with its relay [outputs], as the panel finds it: there is nothing to choose.
 * Shelly's firmware measures the base at boot and leaves the number in [BaseReport.PROPERTY]. Which number means which
 * base: frames/shelly-wall-display-x1i/research/wall-base.md.
 */
enum class WallBase(val outputs: Int) {
    ONE(1),
    TWO(2),

    /** Nothing drives its dimmer yet, and it has no relay. */
    DIMMER(0),
    NONE(0);

    companion object {
        /** More than any base, or no base, can measure. */
        private const val MAX = 5_000

        /** The base for the panel's number, or null when that says nothing usable: silence never takes a control away. */
        fun of(report: String?): WallBase? {
            val digits = report?.trim()?.takeIf { s -> s.all { it in '0'..'9' } }
            return when (digits?.toIntOrNull()) {
                null -> null
                in 250..349 -> TWO
                in 350..449 -> DIMMER
                in 0..999 -> ONE
                in 1_000..MAX -> NONE
                else -> null
            }
        }
    }
}

/**
 * Where the panel's number comes from: the firmware's property, or, where Android keeps that from apps, the file the
 * frame agent puts it in (docs/frame-agent.md). Only root can write the file, and
 * [STATUS] says it is from this boot: one left in `/data` may be about another base.
 */
class BaseReport(
    private val prop: (String) -> String,
    private val file: File = File(FILE),
    private val ownerUid: (File) -> Int? = { f -> runCatching { Os.lstat(f.path).st_uid }.getOrNull() },
) {
    /** Set once per boot, so read once. */
    private val own by lazy { prop(PROPERTY).trim() }

    /** The number, "" when the panel doesn't say, or null while its frame agent may still be starting. */
    fun read(): String? {
        if (own.isNotEmpty()) return own
        return when (prop(STATUS).trim()) {
            "ok" -> published()
            // The agent publishes the base before its version, so one with no status is from before this.
            "" -> if (prop(AGENT_VERSION).isBlank()) null else ""
            else -> ""
        }
    }

    private fun published(): String {
        if (ownerUid(file) != 0 || file.parentFile?.let(ownerUid) != 0) return ""
        return runCatching { file.readText().trim() }.getOrDefault("")
    }

    companion object {
        const val PROPERTY = "ro.hardware.power.board.mv"
        const val FILE = "/data/glassworks-pub/wall-base"
        const val STATUS = "sys.glassworks.wall_base.status"
        const val AGENT_VERSION = "sys.glassworks.agent.version"
    }
}
