import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.security.MessageDigest

/**
 * The web extension's `extension/manifest.json`, with a version that changes with its files. GeckoView installs a built-in
 * extension again only when its version differs from the installed one (`ensureBuiltIn`). Raised by hand it was forgotten: a
 * panel that updates the app has to get the new extension too (#4302).
 */
abstract class HelperManifest : DefaultTask() {
    /** The manifest as it's written, its version the first two numbers. */
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val manifest: RegularFileProperty

    /** All else in the extension. */
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val files: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun write() {
        val out = outputDir.file("extension/manifest.json").get().asFile
        out.parentFile.mkdirs()
        out.writeText(versioned(manifest.get().asFile.readText(), files.get().asFile))
    }

    companion object {
        private val VERSION = Regex("""("version"\s*:\s*")(\d+\.\d+)(")""")

        /** [manifest] with a third number: made of it and of every file in [dir], nine digits at most (Gecko's limit). */
        fun versioned(manifest: String, dir: File): String {
            if (VERSION.findAll(manifest).count() != 1) throw GradleException("the extension's manifest needs one version of two numbers")
            val sum = MessageDigest.getInstance("SHA-256")
            sum.update(manifest.toByteArray())
            for (f in dir.walkTopDown().filter { it.isFile }.sortedBy { it.relativeTo(dir).invariantSeparatorsPath }) {
                sum.update("\u0000${f.relativeTo(dir).invariantSeparatorsPath}\u0000".toByteArray())
                sum.update(f.readBytes())
            }
            val number = java.math.BigInteger(1, sum.digest()).mod(java.math.BigInteger.valueOf(1_000_000_000)).toLong()
            return VERSION.replace(manifest) { "${it.groupValues[1]}${it.groupValues[2]}.$number${it.groupValues[3]}" }
        }
    }
}
