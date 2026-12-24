/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.URLClassLoader

/**
 * Compiles the shard's sources with the Kotlin compiler its own build uses, kept warm in this process, so a save is a
 * second's work and not a Gradle build's. The package a panel installs is still Gradle's.
 */
internal class Compiler(private val config: StudioConfig) {
    /** A compile's outcome: the classes when it worked, and what the compiler said. */
    class Result(val classes: File?, val problems: List<Problem>)

    /** One error or warning, with where it is when the compiler says. */
    class Problem(val error: Boolean, val file: String, val line: Int, val message: String)

    // Apart from everything here: the compiler brings its own Kotlin library.
    private val kotlin by lazy {
        System.setProperty("kotlin.environment.keepalive", "true")
        System.setProperty("kotlin.colors.enabled", "false")
        val loader = URLClassLoader(config.compiler.map { it.toURI().toURL() }.toTypedArray(), ClassLoader.getSystemClassLoader().parent)
        val type = loader.loadClass("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler")
        type to type.getMethod("exec", PrintStream::class.java, Array<String>::class.java)
    }
    private var round = 0
    private val all = File(config.work, "classes")

    /** Deletes every round's classes but [inUse]. */
    fun forget(inUse: File) { for (old in all.listFiles().orEmpty()) if (old != inUse) old.deleteRecursively() }

    fun compile(): Result {
        // A folder of its own for each round: the classes in use stay as they are, until [forget].
        val out = File(all, "${round++}").apply { deleteRecursively(); mkdirs() }
        val files = config.sources.flatMap { dir -> dir.walkTopDown().filter { it.isFile } }
        val java = files.filter { it.extension == "java" }
        val problems = ArrayList<Problem>()
        if (files.none { it.extension == "kt" || it.extension == "java" }) {
            return Result(null, listOf(Problem(true, "", 0, "No Kotlin or Java files in ${config.sources.joinToString { it.path }}")))
        }
        if (files.any { it.extension == "kt" }) {
            val said = ByteArrayOutputStream()
            val (compiler, exec) = kotlin
            // The options the shard plugin holds every shard to (KotlinFloor).
            val args = listOf(
                "-d", out.path, "-classpath", config.classpath.joinToString(File.pathSeparator), "-no-stdlib", "-no-reflect", "-no-jdk",
                "-jvm-target", "17", "-api-version", "2.1", "-jvm-default=no-compatibility", "-module-name", config.id,
            ) + config.sources.filter { it.isDirectory }.map { it.path }
            // A new one each time: one instance compiles once. Its loaded classes are what stays warm.
            val code = PrintStream(said, true, "UTF-8").use { exec.invoke(compiler.getDeclaredConstructor().newInstance(), it, args.toTypedArray()) }
            problems += problems(said.toString("UTF-8"))
            if ("$code" != "OK") {
                if (problems.none { it.error }) problems += Problem(true, "", 0, said.toString("UTF-8").lines().filter { l -> l.isNotBlank() && !l.trimStart().startsWith("at ") }.take(6).joinToString("\n"))
                return Result(null, problems)
            }
        }
        if (java.isNotEmpty()) {
            val said = ByteArrayOutputStream()
            val classpath = (config.classpath + out).joinToString(File.pathSeparator)
            if (javac(said, listOf("-d", out.path, "-classpath", classpath, "--release", "17", "-proc:none") + java.map { it.path }) != 0) {
                return Result(null, problems + Problem(true, "", 0, said.toString("UTF-8").trim()))
            }
        }
        return Result(out, problems)
    }

    /** `file:line:column: error: message`, a line each, from the compiler. */
    private fun problems(text: String) = text.lines().mapNotNull { line ->
        PROBLEM.matchEntire(line.trimEnd())?.let { m ->
            val (path, row, kind, message) = m.destructured
            val file = File(path.removePrefix("file:///").removePrefix("file://"))
            Problem(kind == "error", runCatching { file.relativeTo(config.project).invariantSeparatorsPath }.getOrDefault(file.path), row.toInt(), message)
        }
    }

    /** The JDK's own compiler, by reflection: Android's class library, which this module compiles against, has none. */
    private fun javac(out: ByteArrayOutputStream, args: List<String>): Int {
        val compiler = Class.forName("javax.tools.ToolProvider").getMethod("getSystemJavaCompiler").invoke(null)
            ?: error("Java sources need a JDK, and this is only a JRE")
        val run = Class.forName("javax.tools.Tool").methods.single { it.name == "run" }
        return run.invoke(compiler, null, out, out, args.toTypedArray()) as Int
    }

    private companion object {
        val PROBLEM = Regex("""(.+?):(\d+):\d+: (error|warning): (.*)""")
    }
}
