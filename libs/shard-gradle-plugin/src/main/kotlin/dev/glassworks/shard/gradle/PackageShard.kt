/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackage
import dev.glassworks.shard.format.ShardPackageWriter
import dev.glassworks.shard.format.ShardRefusal
import dev.glassworks.shard.format.ShardSigningKey
import dev.glassworks.shard.format.ShardWords
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.CompileClasspath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject

/**
 * Builds a shard package from an Android library's release AAR: D8, native libraries, icon, words, assets, manifest,
 * signature.
 * [ShardPlugin] sets it up as `packageShard`; its inputs mirror the `shard { }` block.
 */
@DisableCachingByDefault(because = "The package is signed with a private key that stays on this machine")
public abstract class PackageShard : DefaultTask() {
    /** The module's release AAR. */
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    public abstract val aar: RegularFileProperty

    /** The runtime dependencies' classes jars, without what the panel provides. */
    @get:Classpath
    public abstract val runtimeClasses: ConfigurableFileCollection

    /** The runtime dependencies' Android resources and assets: any file there is refused. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val runtimeResources: ConfigurableFileCollection

    /** The runtime dependencies' native library folders (`<abi>/lib*.so`). */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val runtimeJni: ConfigurableFileCollection

    /** The compile classpath, for D8's desugaring: the SDK, Kotlin's standard library and the rest. */
    @get:CompileClasspath
    public abstract val compileClasspath: ConfigurableFileCollection

    /** Android's `android.jar`, for D8. */
    @get:CompileClasspath
    public abstract val bootClasspath: ConfigurableFileCollection

    /** D8's jar and its dependencies. */
    @get:Classpath
    public abstract val d8: ConfigurableFileCollection

    /** manifest.json's `id`. */
    @get:Input public abstract val shardId: Property<String>

    /** manifest.json's `name`. */
    @get:Input public abstract val shardName: Property<String>

    /** manifest.json's `version`. */
    @get:Input public abstract val shardVersion: Property<String>

    /** manifest.json's `publisher`. */
    @get:Input public abstract val publisher: Property<String>

    /** manifest.json's `main`. */
    @get:Input public abstract val mainClass: Property<String>

    /** manifest.json's `apiVersion`. */
    @get:Input public abstract val apiVersion: Property<Int>

    /** manifest.json's `minApp`. */
    @get:Input public abstract val minApp: Property<String>

    /** manifest.json's `minSdk`, and D8's `--min-api`. */
    @get:Input public abstract val minSdk: Property<Int>

    /** manifest.json's `uses`. */
    @get:Input public abstract val uses: ListProperty<String>

    /** The icon: one SVG file. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    public abstract val icon: ConfigurableFileCollection

    /** The words files, `<lang>.json` each. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    public abstract val words: ConfigurableFileCollection

    /** The assets folder, `src/main/shard/assets` by default: its files go in the package's `assets/`. */
    @get:Internal
    public abstract val assetsDir: DirectoryProperty

    /** The files in [assetsDir], so a change to one builds again. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val assets: ConfigurableFileCollection

    /** The signing key file. Not an input (its contents are a secret); [signingKeyPath] is. */
    @get:Internal
    public abstract val signingKey: RegularFileProperty

    /** Where the signing key is, so switching keys builds again. */
    @get:Input public abstract val signingKeyPath: Property<String>

    /** The signing key's public half (never the private key), so a key replaced in place builds again. */
    @get:Input public abstract val signingPublicKey: Property<String>

    /** The root of the build: a signing key is never made in it, and one read from it earns a warning. */
    @get:Input public abstract val buildRoot: Property<String>

    /** The package, `build/outputs/shard/<id>-<version>.gwp`. */
    @get:OutputFile
    public abstract val output: RegularFileProperty

    /** Runs D8. */
    @get:Inject
    public abstract val exec: ExecOperations

    /** Builds and signs the package. */
    @TaskAction
    public fun build() {
        val work = temporaryDir.apply { deleteRecursively(); mkdirs() }
        val manifest = try {
            ShardManifest(
                id = shardId.get(), name = shardName.get(), version = shardVersion.get(), publisher = publisher.get(),
                main = mainClass.get(), apiVersion = apiVersion.get(), minApp = minApp.get(), minSdk = minSdk.get(),
                abis = emptyList(), uses = uses.get(),
            )
        } catch (e: ShardRefusal) {
            throw GradleException("shard { }: ${e.message!!.removePrefix("manifest.json: ")}")
        }

        val aarDir = File(work, "aar")
        unzip(aar.get().asFile, aarDir)
        val resources = aarDir.resolve("res").walkTopDown().filter { it.isFile }.toList()
        if (resources.isNotEmpty()) {
            throw GradleException(
                "a shard has no Android resources (a panel can't load them), but this module has ${resources.size}, like " +
                    "res/${resources.first().relativeTo(aarDir.resolve("res")).invariantSeparatorsPath}. Build views in code, " +
                    "and put text in src/main/shard/words.",
            )
        }
        runtimeResources.files.flatMap { root -> root.walkTopDown().filter { it.isFile }.toList() }.firstOrNull()?.let { f ->
            throw GradleException(
                "a shard has no Android resources or assets, but a dependency brings some, like ${f.path}. Use a " +
                    "dependency without them, or one that only needs its code.",
            )
        }
        if (manifest.apiVersion > ShardManifest.API_VERSION) {
            throw GradleException("shard { apiVersion }: this plugin knows SDK apiVersion ${ShardManifest.API_VERSION} at most; update the plugin")
        }
        if (aarDir.resolve("assets").walkTopDown().any { it.isFile }) {
            throw GradleException("a shard has no Android assets (a panel can't load them): put files it reads in src/main/shard/assets instead.")
        }

        val program = listOf(aarDir.resolve("classes.jar")) +
            (aarDir.resolve("libs").listFiles { f -> f.name.endsWith(".jar") }?.sortedBy { it.name } ?: emptyList()) +
            runtimeClasses.files.sortedBy { it.path }
        val mainEntry = manifest.main.replace('.', '/') + ".class"
        if (program.none { jar -> jar.isFile && ZipFile(jar).use { it.getEntry(mainEntry) != null } }) {
            throw GradleException("shard { main }: no class ${manifest.main} in this module or its dependencies")
        }

        val dexDir = File(work, "dex").apply { mkdirs() }
        dex(program.filter { it.isFile }, dexDir, manifest.minSdk)
        val dexes = dexDir.listFiles { f -> f.name.endsWith(".dex") }?.sortedBy { it.name } ?: emptyList()
        if (dexes.isEmpty()) throw GradleException("D8 made no classes.dex")

        val files = LinkedHashMap<String, File>()
        for (d in dexes) files[d.name] = d
        val natives = nativeLibraries(aarDir.resolve("jni"), runtimeJni.files)
        files.putAll(natives)
        files.putAll(AssetFolder.collect(assetsDir.get().asFile))
        val iconFile = icon.files.singleOrNull()?.takeIf { it.isFile }
            ?: throw GradleException("no shard icon: put an SVG at src/main/shard/icon.svg, or set shard { icon }")
        files[ShardPackage.ICON] = iconFile
        for (w in words.files.sortedBy { it.name }) {
            val lang = w.name.removeSuffix(".json")
            if (!ShardWords.isLanguage(lang)) throw GradleException("words: ${w.name} isn't named for a language, like en.json or pt-BR.json")
            files["words/${w.name}"] = w
        }
        if ("words/${ShardWords.SOURCE}.json" !in files) {
            throw GradleException("no English words: put src/main/shard/words/en.json in the module (or set shard { words })")
        }

        val key = signingKey()
        val abis = natives.keys.map { it.split('/')[1] }.distinct().sorted()
        val full = ShardManifest(
            manifest.id, manifest.name, manifest.version, manifest.publisher, manifest.main, manifest.apiVersion,
            manifest.minApp, manifest.minSdk, abis, manifest.uses,
        )
        val out = output.get().asFile
        val written = try {
            ShardPackageWriter.write(out, full, files, key)
        } catch (e: ShardRefusal) {
            throw GradleException("the shard package was refused: ${e.message}", e)
        }
        logger.lifecycle(
            "Shard ${full.id} ${full.version}: ${out.path} " +
                "(${out.length() / 1024} KB${if (abis.isEmpty()) "" else ", ${abis.joinToString()}"}), signed by ${written.publisher.fingerprint}",
        )
    }

    /** The key, made on first use, never inside the build. */
    private fun signingKey(): ShardSigningKey {
        val file = signingKey.get().asFile.absoluteFile
        val inBuild = file.canonicalFile.startsWith(File(buildRoot.get()).canonicalFile)
        if (!file.isFile) {
            if (inBuild) {
                throw GradleException(
                    "no signing key at ${file.path}, and the plugin won't make one inside the project, where it could end up " +
                        "in a repository. Leave shard { signingKey } unset to use ~/.gradle/glassworks/shard-signing.key.",
                )
            }
            val made = ShardSigningKey.generate()
            made.write(file)
            logger.warn(
                "Made a new shard signing key at ${file.path}, fingerprint ${made.publicKey.fingerprint}. Back it up and keep " +
                    "it private: updates to your shards must be signed with this key.",
            )
        }
        if (inBuild) logger.warn("The shard signing key ${file.path} is inside the project: keep it out of every repository.")
        return try {
            ShardSigningKey.read(file)
        } catch (e: IllegalArgumentException) {
            throw GradleException("${file.path} isn't a shard signing key: ${e.message}")
        }
    }

    /** D8, release mode, in a JVM of its own. */
    private fun dex(program: List<File>, out: File, minApi: Int) {
        val args = ArrayList<String>()
        args += listOf("--release", "--min-api", minApi.toString(), "--output", out.path)
        for (f in bootClasspath.files) args += listOf("--lib", f.path)
        for (f in compileClasspath.files) if (f.exists() && f !in program) args += listOf("--classpath", f.path)
        // A response file: a big classpath outgrows Windows' command line.
        val response = File(out.parentFile, "d8-args.txt").apply { writeText((args + program.map { it.path }).joinToString("\n")) }
        exec.javaexec { spec ->
            spec.classpath(d8)
            spec.mainClass.set("com.android.tools.r8.D8")
            spec.args("@${response.path}")
        }
    }

    /**
     * Native libraries by package path, `lib/<abi>/lib*.so`, from the AAR's `jni/` and the dependencies' folders. The
     * same library twice for one ABI is an error.
     */
    private fun nativeLibraries(jni: File, deps: Set<File>): Map<String, File> {
        val out = LinkedHashMap<String, File>()
        for (root in listOf(jni) + deps.sortedBy { it.path }) {
            if (!root.isDirectory) continue
            for (f in root.walkTopDown().filter { it.isFile }.sortedBy { it.path }) {
                val rel = f.relativeTo(root).invariantSeparatorsPath
                val path = "lib/$rel"
                if (!ShardPackage.allowedPath(path)) {
                    throw GradleException(
                        "native library $rel: a shard's are <abi>/lib<name>.so, for ${ShardManifest.ABIS.joinToString()}",
                    )
                }
                if (out.put(path, f) != null) throw GradleException("two native libraries are $path")
            }
        }
        return out
    }

    private fun unzip(zip: File, to: File) {
        ZipFile(zip).use { z ->
            for (e in z.entries()) {
                val target = File(to, e.name)
                if (!target.canonicalPath.startsWith(to.canonicalPath + File.separator)) throw GradleException("${zip.name}: ${e.name} is outside it")
                if (e.isDirectory) { target.mkdirs(); continue }
                target.parentFile.mkdirs()
                z.getInputStream(e).use { input -> target.outputStream().use { input.copyTo(it) } }
            }
        }
    }
}
