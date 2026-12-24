/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import java.io.File
import java.io.IOException
import kotlin.system.exitProcess

/**
 * `shard-check <file.gwp> [--json | --markdown] [--requires microphone,camera]`: prints a [Report], and exits with 1 when
 * something stops the shard, 2 when the file can't be read.
 */
public fun main(args: Array<String>) {
    val requires = args.indexOf("--requires").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }.orEmpty().split(',').filter { it.isNotEmpty() }
    val file = args.firstOrNull { it.endsWith(".gwp") } ?: run {
        System.err.println("usage: shard-check <file.gwp> [--json | --markdown] [--requires microphone,camera]")
        exitProcess(2)
    }
    val report = try {
        ShardCheck.check(File(file), requires)
    } catch (e: IOException) {
        val why = plain(e.message ?: "it can't be read")
        if ("--json" in args) println(ReportText.refusedJson(why)) else System.err.println("$file: $why")
        exitProcess(2)
    } catch (e: IllegalArgumentException) {
        System.err.println("--requires: ${e.message}")
        exitProcess(2)
    }
    println(
        when {
            "--json" in args -> ReportText.json(report)
            "--markdown" in args -> ReportText.markdown(report)
            else -> ReportText.plain(report)
        },
    )
    exitProcess(if (report.passed) 0 else 1)
}
