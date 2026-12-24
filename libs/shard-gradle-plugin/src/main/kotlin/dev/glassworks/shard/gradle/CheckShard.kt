/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import dev.glassworks.shard.check.ReportText
import dev.glassworks.shard.check.ShardCheck
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Checks a built shard (shard-check): the same checks a marketplace submission gets. Prints what it found, writes it as
 * `check.json` and `check.md`, and fails on an error.
 */
@CacheableTask
public abstract class CheckShard : DefaultTask() {
    /** The package. */
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    public abstract val shard: RegularFileProperty

    /** The hardware it's useless without ([ShardExtension.requires]). */
    @get:Input public abstract val requires: ListProperty<String>

    /** The rules whose findings its author has looked at ([ShardExtension.accept]). */
    @get:Input public abstract val accept: ListProperty<String>

    /** Where the reports go. */
    @get:OutputDirectory
    public abstract val report: DirectoryProperty

    /** Checks it. */
    @TaskAction
    public fun check() {
        val found = try {
            ShardCheck.check(shard.get().asFile, requires.get(), accept.get())
        } catch (e: IllegalArgumentException) {
            throw GradleException("shard { requires }: ${e.message}", e)
        }
        val dir = report.get().asFile
        File(dir, "check.json").writeText(ReportText.json(found) + "\n")
        File(dir, "check.md").writeText(ReportText.markdown(found) + "\n")
        logger.quiet(ReportText.plain(found)) // the report is what the task is for: `-q` keeps it
        if (!found.passed) throw GradleException("the shard has errors to fix, listed above. What each means: https://www.glassworks.dev/docs/shards/checks")
    }
}
