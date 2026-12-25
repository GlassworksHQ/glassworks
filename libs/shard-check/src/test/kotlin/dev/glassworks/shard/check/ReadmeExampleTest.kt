/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The README's example, which the root build checks line for line (`readmeSnippets`). */
class ReadmeExampleTest {
    fun review(gwp: File): Boolean {
        val report = ShardCheck.check(gwp)
        for (finding in report.findings) println("${finding.level}: ${finding.message} ${finding.fix}")
        for (panel in report.compatibility) println("${panel.name}: ${panel.verdict} ${panel.reason}")
        return report.passed
    }

    @Test fun `the README's example runs`() {
        val released = File(System.getProperty("glassworks.releasedShards")).listFiles { f -> f.name.endsWith(".gwp") }!!
        assertTrue(review(released.first()))
    }
}
