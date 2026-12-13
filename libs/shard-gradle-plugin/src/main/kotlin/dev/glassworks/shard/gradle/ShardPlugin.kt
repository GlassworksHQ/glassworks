/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardSigningKey
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.attributes.Attribute
import org.gradle.api.file.FileCollection
import java.io.File

/**
 * `dev.glassworks.shard`: builds an Android library module into a signed shard package,
 * `build/outputs/shard/<id>-<version>.gwp`, from its release variant. `assemble` builds it; so does the
 * `packageShard` task alone.
 *
 * What it does: runs D8 on the module's classes and its runtime dependencies, collects their native libraries per ABI,
 * adds the icon and words, writes the manifest from the [ShardExtension] (`shard { }`), and signs it all. A shard has
 * no Android resources or assets (a panel can't load another APK's), so a module with any is refused.
 *
 * What it leaves out of the dex: what the panel provides to every shard, the SDK and what its API is made of
 * ([PROVIDED]). Depend on the SDK with `compileOnly`.
 */
public class ShardPlugin : Plugin<Project> {
    /** Adds the `shard { }` block and the `shardD8` configuration, and the `packageShard` task once AGP is applied. */
    override fun apply(project: Project) {
        val ext = project.extensions.create("shard", ShardExtension::class.java)
        ext.apiVersion.convention(ShardManifest.API_VERSION)
        ext.minApp.convention(DEFAULT_MIN_APP)
        ext.uses.convention(emptyList())
        ext.icon.convention(project.layout.projectDirectory.file("src/main/shard/icon.svg"))
        ext.words.convention(project.layout.projectDirectory.dir("src/main/shard/words"))
        val defaultKey = File(project.gradle.gradleUserHomeDir, DEFAULT_KEY)
        ext.signingKey.convention(
            project.layout.file(
                project.providers.gradleProperty(KEY_PROPERTY)
                    .orElse(project.providers.environmentVariable(KEY_ENV))
                    .map { File(it) }
                    .orElse(defaultKey),
            ),
        )

        // D8 from Google's Maven repository, run in a JVM of its own: the version AGP 9.3 carries, overridable by
        // declaring another in the shardD8 configuration.
        val d8 = project.configurations.create(D8_CONFIGURATION) { c ->
            c.isCanBeConsumed = false
            c.isCanBeResolved = true
            c.description = "D8, which the dev.glassworks.shard plugin runs to make classes.dex"
            c.defaultDependencies { it.add(project.dependencies.create("com.android.tools:r8:$D8_VERSION")) }
        }

        var android = false
        project.pluginManager.withPlugin("com.android.library") {
            android = true
            configure(project, ext, d8)
        }
        project.afterEvaluate {
            if (!android) {
                throw GradleException(
                    "dev.glassworks.shard builds a shard from an Android library module: apply com.android.library in ${project.path} too",
                )
            }
        }
    }

    private fun configure(project: Project, ext: ShardExtension, d8: Configuration) {
        val components = project.extensions.getByType(LibraryAndroidComponentsExtension::class.java)
        components.onVariants(components.selector().withBuildType("release")) { variant ->
            val minSdk = variant.minSdk.apiLevel
            if (minSdk < ShardManifest.MIN_SDK) {
                throw GradleException(
                    "${project.path}: shards run on Android 8 and later. Set android.defaultConfig.minSdk = ${ShardManifest.MIN_SDK} " +
                        "or later (it's $minSdk).",
                )
            }
            // One task per release variant: packageShard for the plain release, package<Variant>Shard (output in a folder
            // of its own) for each flavor's, so two flavors never write one file.
            val plain = variant.name == "release"
            val taskName = if (plain) TASK else "package${variant.name.replaceFirstChar { it.uppercase() }}Shard"
            val outDir = if (plain) "outputs/shard" else "outputs/shard/${variant.name}"
            val task = project.tasks.register(taskName, PackageShard::class.java) { t ->
                t.group = "build"
                t.description = "Builds the shard package, build/$outDir/<id>-<version>.gwp, from the ${variant.name} variant."
                t.aar.set(variant.artifacts.get(SingleArtifact.AAR))
                t.runtimeClasses.from(view(variant.runtimeConfiguration, "android-classes-jar", provided = false))
                // A plain jar has no native-libraries variant: lenient, so it adds none instead of failing.
                t.runtimeJni.from(view(variant.runtimeConfiguration, "android-jni", provided = false, lenient = true))
                // Resources and assets a dependency would bring: a shard can't have them, so they're refused.
                t.runtimeResources.from(view(variant.runtimeConfiguration, "android-res", provided = false, lenient = true))
                t.runtimeResources.from(view(variant.runtimeConfiguration, "android-assets", provided = false, lenient = true))
                t.compileClasspath.from(view(variant.compileConfiguration, "android-classes-jar", provided = true))
                t.bootClasspath.from(components.sdkComponents.bootClasspath)
                t.d8.from(d8)
                t.shardId.set(ext.id)
                t.shardName.set(ext.name)
                t.shardVersion.set(ext.version)
                t.publisher.set(ext.publisher)
                t.mainClass.set(ext.main)
                t.apiVersion.set(ext.apiVersion)
                t.minApp.set(ext.minApp)
                t.minSdk.set(minSdk)
                t.uses.set(ext.uses)
                t.icon.from(ext.icon)
                t.words.from(ext.words.map { dir -> project.fileTree(dir) { it.include("*.json") } })
                t.signingKey.set(ext.signingKey)
                t.signingKeyPath.set(ext.signingKey.map { it.asFile.absolutePath })
                // The key's public half, so a key replaced at the same path builds the package again.
                t.signingPublicKey.set(ext.signingKey.map { publicKeyOf(it.asFile) })
                t.buildRoot.set(project.rootDir.absolutePath)
                t.output.set(project.layout.buildDirectory.file(ext.id.zip(ext.version) { id, v -> "$outDir/$id-$v.gwp" }))
            }
            project.tasks.named("assemble") { it.dependsOn(task) }
        }
    }

    /** The public key in key file [f] as a keyring line, or a marker when there's none yet (made on first build). */
    private fun publicKeyOf(f: File): String =
        if (!f.isFile) "none" else runCatching { ShardSigningKey.read(f).publicKey.toString() }.getOrElse { "unreadable" }

    /**
     * [configuration]'s files of AGP's [artifactType]: a dependency's classes jar, or its native libraries folder. With
     * [provided] false, without what the panel provides ([PROVIDED]); with true, everything (D8's classpath). [lenient]
     * skips a dependency without that artifact type.
     */
    private fun view(configuration: Configuration, artifactType: String, provided: Boolean, lenient: Boolean = false): FileCollection =
        configuration.incoming.artifactView { v ->
            v.attributes { it.attribute(ARTIFACT_TYPE, artifactType) }
            if (!provided) v.componentFilter { id -> id !is ModuleComponentIdentifier || "${id.group}:${id.module}" !in PROVIDED }
            v.lenient(lenient)
        }.files

    /** The plugin's names and defaults. */
    public companion object {
        /** The task that builds the package. */
        public const val TASK: String = "packageShard"

        /** The configuration D8 is resolved from. */
        public const val D8_CONFIGURATION: String = "shardD8"

        /** The D8 (`com.android.tools:r8`) the plugin runs unless [D8_CONFIGURATION] names another. */
        public const val D8_VERSION: String = "9.3.28"

        /** [ShardExtension.minApp]'s default: 1.2.0, the first Glassworks with shards. */
        public const val DEFAULT_MIN_APP: String = "1.2.0"

        /** The Gradle property that names the signing key file. */
        public const val KEY_PROPERTY: String = "glassworks.shard.key"

        /** The environment variable that names the signing key file. */
        public const val KEY_ENV: String = "GLASSWORKS_SHARD_KEY"

        /** The default signing key file, under the Gradle user home. */
        public const val DEFAULT_KEY: String = "glassworks/shard-signing.key"

        /**
         * The modules the panel provides to every shard, left out of its dex: the SDK, the libraries its API is made
         * of, and Kotlin's standard library, which the SDK's types (functions, lists, pairs) share with the panel.
         */
        public val PROVIDED: Set<String> = setOf(
            "dev.glassworks:shard-sdk",
            "dev.glassworks:esphome-api",
            "org.bouncycastle:bcprov-jdk18on",
            "org.jetbrains.kotlin:kotlin-stdlib",
            "org.jetbrains.kotlin:kotlin-stdlib-common",
            "org.jetbrains.kotlin:kotlin-stdlib-jdk7",
            "org.jetbrains.kotlin:kotlin-stdlib-jdk8",
            "org.jetbrains:annotations",
        )

        private val ARTIFACT_TYPE: Attribute<String> = Attribute.of("artifactType", String::class.java)
    }
}
