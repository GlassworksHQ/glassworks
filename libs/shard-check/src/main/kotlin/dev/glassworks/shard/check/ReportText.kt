/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import dev.glassworks.shard.check.Compatibility.Verdict

/**
 * [text] without what would end its line, hide or turn it round where it's shown: a package's names are a stranger's, and
 * a report goes to a terminal, a build log and a pull request.
 */
internal fun plain(text: String): String = text.replace(UNSEEN, "\uFFFD")

/** Control characters, line and paragraph separators, and what turns text round. Not what joins emoji or Persian letters. */
private val UNSEEN = Regex("[\\p{Cc}\\u2028\\u2029\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

/** A [Report] as people and programs read it. */
public object ReportText {
    /** For a terminal. */
    public fun plain(report: Report): String = buildString {
        val m = report.shard.manifest
        appendLine("${plain(m.name)} ${m.version} (${m.id}), by ${plain(m.publisher)}")
        appendLine("Key ${report.shard.publisher.fingerprint}. Uses ${m.uses.joinToString().ifEmpty { "nothing" }}.")
        for (f in report.findings) {
            appendLine()
            appendLine("${f.level.name.lowercase().padEnd(8)}${f.message}  [${f.rule}]")
            if (f.fix.isNotEmpty()) appendLine("        → ${f.fix}")
        }
        appendLine()
        appendLine("Panels")
        for (c in report.compatibility) appendLine("  ${mark(c.verdict)} ${c.name}${if (c.reason.isEmpty()) "" else ": ${c.reason}"}")
        appendLine()
        append(verdict(report))
    }

    /** For a pull request or a job summary. What came from the package is escaped: it's a stranger's text. */
    public fun markdown(report: Report): String = buildString {
        val m = report.shard.manifest
        appendLine("### ${escape(m.name)} ${m.version} (`${m.id}`)")
        appendLine()
        appendLine("Published by ${escape(m.publisher)}, key `${report.shard.publisher.fingerprint}`. Uses ${m.uses.joinToString().ifEmpty { "nothing" }}.")
        appendLine()
        if (report.findings.isNotEmpty()) {
            appendLine("| | Finding | What to do |")
            appendLine("|---|---|---|")
            for (f in report.findings) appendLine("| ${f.level.name.lowercase()} | ${escape(f.message)} (`${f.rule}`) | ${escape(f.fix)} |")
            appendLine()
        }
        appendLine("| Panel | |")
        appendLine("|---|---|")
        for (c in report.compatibility) appendLine("| ${c.name} | ${mark(c.verdict)} ${escape(c.reason)} |")
        appendLine()
        append(verdict(report))
    }

    /** For a program. */
    public fun json(report: Report): String {
        val m = report.shard.manifest
        return obj(
            "passed" to report.passed, "id" to m.id, "name" to m.name, "version" to m.version, "publisher" to m.publisher,
            "key" to report.shard.publisher.toString(), "fingerprint" to report.shard.publisher.fingerprint,
            "apiVersion" to m.apiVersion, "minApp" to m.minApp, "minSdk" to m.minSdk, "abis" to m.abis, "uses" to m.uses,
            "languages" to report.shard.languages,
            "findings" to report.findings.map { Raw(obj("level" to it.level.name.lowercase(), "rule" to it.rule, "message" to it.message, "fix" to it.fix)) },
            "panels" to report.compatibility.map { Raw(obj("id" to it.frame, "name" to it.name, "verdict" to it.verdict.name.lowercase(), "reason" to it.reason)) },
        )
    }

    internal fun refusedJson(why: String) = obj("passed" to false, "refused" to why)

    private fun verdict(report: Report): String {
        val n = report.findings.count { it.level == Finding.Level.ERROR }
        return when {
            n == 0 -> "Checks passed. They find mistakes, not malice: a shard has the same access as Glassworks."
            n == 1 -> "1 error to fix."
            else -> "$n errors to fix."
        }
    }

    private fun mark(v: Verdict) = when (v) { Verdict.RUNS -> "✓"; Verdict.DEPENDS -> "~"; Verdict.NO -> "✗" }

    private fun escape(s: String) = plain(s).replace("&", "&amp;").replace("<", "&lt;").replace(Regex("([\\\\|`*_\\[\\]@#])"), "\\\\$1")

    /** JSON already written, kept as it is by [value]. */
    private class Raw(val text: String)

    private fun obj(vararg fields: Pair<String, Any>) = fields.joinToString(",", "{", "}") { (k, v) -> "${quote(k)}:${value(v)}" }

    private fun value(v: Any): String = when (v) {
        is Raw -> v.text
        is List<*> -> v.joinToString(",", "[", "]") { value(it!!) }
        is String -> quote(v)
        else -> v.toString()
    }

    private fun quote(s: String) = buildString {
        append('"')
        for (c in s) when {
            c == '"' || c == '\\' -> append('\\').append(c)
            c < ' ' || c == '\u2028' || c == '\u2029' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}
