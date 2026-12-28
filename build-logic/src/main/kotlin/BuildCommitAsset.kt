/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File

private val GIT_COMMIT_HEX = Regex("^[0-9a-f]{7,40}$")

fun normalizeGitCommit(raw: String?): String =
    raw?.trim()?.lowercase()?.takeIf(GIT_COMMIT_HEX::matches).orEmpty()

/**
 * Writes the resolved Git commit SHA into an Android application asset (`glassworks-build-commit.txt`).
 * Kept in app assets rather than `:glassworks-core` Java resources so per-commit SHA changes never
 * invalidate library/engine unit test caches and APK packaging always tracks SHA changes incrementally.
 */
abstract class BuildCommitAsset : DefaultTask() {
    @get:Input
    abstract val commit: Property<String>

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun write() {
        val dir = output.get().asFile
        dir.mkdirs()
        File(dir, "glassworks-build-commit.txt").writeText(commit.get())
    }
}

/** Reads the checked-out Git HEAD commit directly from `.git` (handling worktrees and packed-refs, no `git` binary needed). */
abstract class GitHeadValueSource : ValueSource<String, GitHeadValueSource.Params> {
    interface Params : ValueSourceParameters {
        val repoDir: DirectoryProperty
    }

    override fun obtain(): String {
        val root = parameters.repoDir.get().asFile
        val dotGit = File(root, ".git")
        val gitDir = when {
            dotGit.isDirectory -> dotGit
            dotGit.isFile -> {
                val line = runCatching { dotGit.readText().trim() }.getOrNull().orEmpty()
                if (!line.startsWith("gitdir:")) return ""
                val target = line.removePrefix("gitdir:").trim()
                File(target).let { if (it.isAbsolute) it else File(root, target) }
            }
            else -> return ""
        }
        val commonDir = runCatching { File(gitDir, "commondir").readText().trim() }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?.let { rel -> File(rel).let { if (it.isAbsolute) it else File(gitDir, rel) } }
            ?: gitDir
        var current = runCatching { File(gitDir, "HEAD").readText().trim() }.getOrNull().orEmpty()
        val seen = HashSet<String>()
        for (hop in 0 until 8) {
            if (!current.startsWith("ref:")) return current
            val ref = current.removePrefix("ref:").trim()
            if (ref.isEmpty() || !seen.add(ref)) return ""
            val looseValue = listOf(gitDir, commonDir)
                .map { File(it, ref) }
                .firstOrNull { it.isFile }
                ?.let { runCatching { it.readText().trim() }.getOrNull().orEmpty() }
            if (!looseValue.isNullOrEmpty()) {
                current = looseValue
                continue
            }
            val packed = File(commonDir, "packed-refs")
            if (packed.isFile) {
                runCatching { packed.readLines() }.getOrNull().orEmpty().forEach { line ->
                    if (!line.startsWith("#") && !line.startsWith("^")) {
                        val parts = line.trim().split(Regex("\\s+"), limit = 2)
                        if (parts.size == 2 && parts[1] == ref) return parts[0]
                    }
                }
            }
            return ""
        }
        return ""
    }
}
