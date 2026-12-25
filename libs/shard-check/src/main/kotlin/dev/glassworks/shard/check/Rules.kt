/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import dev.glassworks.shard.check.Finding.Level.ERROR
import dev.glassworks.shard.check.Finding.Level.REVIEW
import dev.glassworks.shard.check.Finding.Level.WARNING
import dev.glassworks.shard.format.ShardPackage

/** The rules. Each adds what it finds; none depends on another. docs/shards/checks.md lists them for authors. */
internal class Rules(shard: ShardPackage, private val code: Code) {
    private val manifest = shard.manifest
    private val out = ArrayList<Finding>()

    /** What was found. A rule the author [accepted] stays in the report, as something to look at. */
    fun run(accepted: Collection<String> = emptyList()): List<Finding> {
        mainClass()
        providedClasses()
        sdkSurface()
        missingClasses()
        uses()
        claims()
        storage()
        nativeLibraries()
        secrets()
        homeAddresses()
        capabilities()
        for (rule in accepted.distinct()) if (out.none { it.rule == rule }) {
            add(WARNING, "unused-accept", "It accepts \"$rule\", and no check found that.", "Remove \"$rule\" from shard { accept }.")
        }
        return out.map { if (it.rule in accepted && it.level != REVIEW) Finding(REVIEW, it.rule, "Accepted by its author: ${it.message}", it.fix) else it }
    }

    private fun add(level: Finding.Level, rule: String, message: String, fix: String = "") { out += Finding(level, rule, plain(message), plain(fix)) }

    /** Whether the code calls [method] of [owner], or any of its methods. */
    private fun calls(owner: String, vararg method: String) = code.calls.any { it.owner == owner && (method.isEmpty() || it.name in method) }
    private fun uses(api: Api) = calls(api.owner, *api.methods)

    private fun mainClass() {
        val type = "L" + manifest.main.replace('.', '/') + ";"
        val main = code.defined[type]
        if (main == null) {
            add(ERROR, "main-class", "The manifest's main, ${manifest.main}, isn't in the package.", "Set shard { main } to your Shard class.")
            return
        }
        if (!main.canBeMade) {
            add(ERROR, "main-constructor", "A panel can't make ${manifest.main}: that takes a public class that isn't abstract, with a public constructor without arguments.",
                "Give it both, and do the setup in start().")
        }
        if (!isShard(main)) add(ERROR, "main-class", "${manifest.main} doesn't implement $SHARD.", "Implement Shard in it.")
    }

    private fun isShard(main: DexClass): Boolean {
        val seen = HashSet<String>()
        val todo = ArrayDeque(listOf(main))
        while (todo.isNotEmpty()) {
            val c = todo.removeLast()
            if (SHARD_TYPE in c.interfaces) return true
            for (t in c.interfaces + listOfNotNull(c.superclass)) if (seen.add(t)) code.defined[t]?.let(todo::add)
        }
        return false
    }

    private fun providedClasses() {
        // The newest SDK, whatever this one was built for: a panel that has the class uses its own.
        val packed = code.defined.keys.filter { it in STDLIB || SdkApi.newest.has(it) }
        if (packed.isEmpty()) return
        add(ERROR, "packs-provided", "It packs ${count(packed.size, "class")} the panel provides, like ${readable(packed.min())}.",
            "Depend on shard-sdk with compileOnly, and build with the dev.glassworks.shard plugin.")
    }

    private fun sdkSurface() {
        val api = SdkApi.of(manifest.apiVersion)
        if (api == null) {
            add(WARNING, "newer-sdk", "It needs SDK apiVersion ${manifest.apiVersion}, newer than this check knows, so its SDK calls weren't checked.",
                "Update the dev.glassworks.shard plugin.")
            return
        }
        val (newer, outside) = code.types.filter { it.startsWith("Ldev/glassworks/") && it !in code.defined && !api.has(it) }.partition { SdkApi.newest.has(it) }
        if (outside.isNotEmpty()) {
            add(ERROR, "panel-internals", "It uses ${list(outside.map(::readable))}, which isn't part of the shard SDK. A panel won't load it.",
                "Use what ShardContext gives you. Missing something? Open an issue.")
        }
        val unknown = newer.map(::readable) +
            code.calls.filter { api.has(it.owner) && !api.has(it) }.map { readable(it.owner) + "." + it.name } +
            code.fields.filter { api.has(it.owner) && !api.has(it) }.map { readable(it.owner) + "." + it.name }
        if (unknown.isNotEmpty()) {
            add(ERROR, "sdk-version", "It uses ${list(unknown)}, which SDK apiVersion ${manifest.apiVersion} doesn't have.",
                "Raise shard { apiVersion }, or don't use it.")
        }
    }

    private fun missingClasses() {
        val missing = code.types.filter { t -> t !in code.defined && !t.startsWith("Ldev/glassworks/") && t !in STDLIB && PLATFORM.none { t.startsWith(it) } }
        val kotlinx = missing.filter { it.startsWith("Lkotlin") }
        if (kotlinx.isNotEmpty()) {
            add(ERROR, "missing-class", "It uses ${list(kotlinx.map(::readable))}, which isn't in the package and isn't in the Kotlin standard library panels have.",
                "Declare the dependency with implementation, so it's packed.")
        }
        val rest = missing - kotlinx.toSet()
        if (rest.isNotEmpty()) {
            add(WARNING, "missing-class", "Its code names ${list(rest.map(::readable))}, which isn't in the package.",
                "Fine for a library's optional parts. If your code needs it, declare it with implementation.")
        }
    }

    private fun uses() {
        for ((use, apis) in USES) {
            val hit = apis.firstOrNull(::uses)?.toString() ?: NATIVE_USES[use].orEmpty().firstOrNull { it in code.imports }?.let { "$it, native" }
            val declared = use in manifest.uses
            if (hit != null && !declared) {
                add(ERROR, "undeclared-$use", "It uses the $use ($hit), and its manifest doesn't say so. Owners see that list before they install.",
                    "Add \"$use\" to shard { uses }.")
            }
            // Native code can reach any of them in ways the import table doesn't show.
            if (hit == null && declared && code.natives.isEmpty()) {
                add(WARNING, "unused-$use", "Its manifest declares the $use, and nothing in it uses the $use.", "Remove \"$use\" from shard { uses }.")
            }
        }
        // Low-latency audio is one library both ways: declaring either end of it is an answer.
        val audio = code.imports.firstOrNull { it.startsWith("AAudio") || it == "slCreateEngine" }
        if (audio != null && "microphone" !in manifest.uses && "speaker" !in manifest.uses) {
            add(ERROR, "undeclared-audio", "Its native code opens audio ($audio), and its manifest declares neither the microphone nor the speaker.",
                "Add \"microphone\", \"speaker\" or both to shard { uses }.")
        }
    }

    private fun claims() {
        val records = RECORDERS.firstOrNull(::uses)
        if (records != null && !calls(CONTEXT, "getMicrophone")) {
            add(ERROR, "unclaimed-microphone", "It records ($records) without taking the microphone, so it fights the panel's wake word for it.",
                "Call context.microphone.take() first, and release() after.")
        }
        val opens = CAMERAS.firstOrNull(::uses)
        if (opens != null) {
            add(ERROR, "own-camera", "It opens the camera itself ($opens). The panel shares one camera, and this takes it from presence and streaming.",
                "Use context.camera and its analyze().")
        }
        val plays = PLAYERS.firstOrNull(::uses)
        if (plays != null && !calls(CONTEXT, "getSpeaker")) {
            add(WARNING, "unclaimed-speaker", "It plays sound ($plays) without taking the speaker, so it plays over voice and calls.",
                "Call context.speaker.take() first, and release() after.")
        }
    }

    private fun storage() {
        val own = STORAGE.firstOrNull(::uses) ?: return
        add(WARNING, "panel-storage", "It opens storage through the app's context ($own). That's Glassworks' own, shared with every shard, and it stays behind when yours is removed.",
            "Use context.prefs, context.files and context.secrets.")
    }

    private fun nativeLibraries() {
        for ((path, elf) in code.natives) {
            val folder = path.split('/')[1]
            if (elf.abi != folder) {
                add(ERROR, "native-abi", "$path is built for ${elf.abi ?: "another processor"}, not $folder.", "Put it in lib/${elf.abi ?: "<abi>"}.")
            } else if (folder in SIXTY_FOUR_BIT && elf.pageAlignment < PAGE_16K) {
                add(WARNING, "native-page-size", "$path is aligned to ${elf.pageAlignment / 1024} KB pages. Panels on Android 15 and later may use 16 KB ones and won't load it.",
                    "Link it with -Wl,-z,max-page-size=16384.")
            }
        }
    }

    private fun secrets() {
        fun look(where: String, texts: List<String>) {
            for ((what, pattern) in SECRETS) if (texts.any(pattern::containsMatchIn)) {
                add(ERROR, "secret", "There's what looks like $what in $where. Anyone who downloads the shard can read it.",
                    "Remove it and revoke it. Ask the owner for theirs with Setting.Password or Setting.SignIn.")
            }
        }
        // Never quoted: a report ends up in a log.
        look("its code", code.dexes.flatMap { it.strings })
        for ((path, text) in code.texts) look(path, listOf(text))
    }

    private fun homeAddresses() {
        val hosts = (code.dexes.flatMap { it.strings } + code.texts.values).flatMap { t -> HOME_ADDRESS.findAll(t).map { it.value } }.distinct()
        if (hosts.isNotEmpty()) {
            add(WARNING, "home-address", "It has ${count(hosts.size, "address")} from a home network in it. Someone else's home won't have that.",
                "Make it a setting.")
        }
    }

    private fun capabilities() {
        for ((rule, capability) in CAPABILITIES) {
            val hit = capability.apis.firstOrNull(::uses)?.toString() ?: capability.symbols.firstOrNull { it in code.imports }?.let { "$it, native" } ?: continue
            add(REVIEW, rule, "${capability.says} ($hit).")
        }
        if (code.natives.isNotEmpty()) {
            add(REVIEW, "native-code", "It ships native code (${list(code.natives.keys.map { it.substringAfterLast('/') }.distinct())}), which these checks can hardly look into.")
        }
    }

    /** A platform API: some or all of a class's methods. */
    internal class Api(val owner: String, vararg val methods: String) {
        override fun toString() = readable(owner).substringAfterLast('.') + if (methods.isEmpty() || methods[0] == "<init>") "" else "." + methods[0]
    }

    private class Capability(val says: String, val apis: List<Api>, val symbols: List<String> = emptyList())

    private companion object {
        const val SHARD = "dev.glassworks.shard.Shard"
        const val SHARD_TYPE = "Ldev/glassworks/shard/Shard;"
        const val CONTEXT = "Ldev/glassworks/shard/ShardContext;"
        const val PAGE_16K = 16_384L
        val SIXTY_FOUR_BIT = setOf("arm64-v8a", "x86_64")

        /** What every panel has besides Kotlin's standard library ([STDLIB]). */
        val PLATFORM = listOf(
            "Landroid/", "Ljava/", "Ljavax/", "Ldalvik/", "Lorg/json/", "Lorg/xml/", "Lorg/w3c/", "Lorg/xmlpull/",
            "Lorg/jetbrains/annotations/", "Lorg/intellij/lang/annotations/",
        )
        val STDLIB: Set<String> by lazy {
            checkNotNull(resource("kotlin.txt")) { "shard-check was built without Kotlin's class list" }.lineSequence().mapTo(HashSet()) { "L$it;" }
        }

        val RECORDERS = listOf(
            Api("Landroid/media/AudioRecord;", "<init>"), Api("Landroid/media/AudioRecord\$Builder;", "<init>"),
            Api("Landroid/media/MediaRecorder;", "<init>"), Api("Landroid/speech/SpeechRecognizer;", "createSpeechRecognizer"),
        )
        val PLAYERS = listOf(
            Api("Landroid/media/AudioTrack;", "<init>"), Api("Landroid/media/AudioTrack\$Builder;", "<init>"),
            Api("Landroid/media/MediaPlayer;", "<init>", "create"), Api("Landroid/media/SoundPool\$Builder;", "<init>"),
            Api("Landroid/media/ToneGenerator;", "<init>"), Api("Landroid/media/Ringtone;", "play"), Api("Landroid/speech/tts/TextToSpeech;", "<init>"),
        )
        val CAMERAS = listOf(Api("Landroid/hardware/Camera;", "open"), Api("Landroid/hardware/camera2/CameraManager;", "openCamera"))

        /** What each of the manifest's `uses` looks like in code. */
        val USES: Map<String, List<Api>> = mapOf(
            "network" to listOf(
                Api("Ljava/net/URL;", "openConnection", "openStream"), Api("Ljava/net/Socket;", "<init>", "connect"),
                Api("Ljava/net/ServerSocket;", "<init>"), Api("Ljava/net/DatagramSocket;", "<init>"), Api("Ljava/net/MulticastSocket;", "<init>"),
                Api("Ljavax/net/SocketFactory;", "createSocket"), Api("Ljavax/net/ssl/SSLSocketFactory;", "createSocket"),
                Api("Ljava/nio/channels/SocketChannel;", "open"), Api("Ljava/nio/channels/DatagramChannel;", "open"),
                Api("Ljava/net/InetAddress;", "getByName", "getAllByName"), Api("Landroid/net/nsd/NsdManager;"),
                Api("Landroid/webkit/WebView;", "loadUrl"), Api("Ldev/glassworks/shard/HomeAssistantMedia;"),
            ),
            "microphone" to RECORDERS + Api(CONTEXT, "getMicrophone"),
            "speaker" to PLAYERS + Api(CONTEXT, "getSpeaker"),
            "camera" to CAMERAS + Api(CONTEXT, "getCamera"),
        )
        val NATIVE_USES = mapOf("network" to listOf("connect", "sendto", "getaddrinfo"))

        val STORAGE = listOf("getSharedPreferences", "getFilesDir", "getDataDir", "getDir", "openOrCreateDatabase", "getDatabasePath", "openFileInput", "openFileOutput")
            .map { Api("Landroid/content/Context;", it) } + Api("Landroid/preference/PreferenceManager;", "getDefaultSharedPreferences")

        val CAPABILITIES = mapOf(
            "loads-code" to Capability(
                "It can load code that isn't in the package",
                listOf(
                    Api("Ldalvik/system/DexClassLoader;"), Api("Ldalvik/system/PathClassLoader;"), Api("Ldalvik/system/InMemoryDexClassLoader;"),
                    Api("Ljava/lang/System;", "load"), Api("Ljava/lang/Runtime;", "load"),
                ),
                listOf("dlopen", "android_dlopen_ext"),
            ),
            "runs-programs" to Capability(
                "It can run other programs", listOf(Api("Ljava/lang/Runtime;", "exec"), Api("Ljava/lang/ProcessBuilder;", "start")),
                listOf("execve", "execvp", "execl", "posix_spawn", "system", "popen"),
            ),
            "local-sockets" to Capability("It talks to other processes on the panel", listOf(Api("Landroid/net/LocalSocket;"))),
            "opens-reflection" to Capability(
                "It reaches past what a class makes public",
                listOf(Api("Ljava/lang/reflect/AccessibleObject;", "setAccessible"), Api("Ljava/lang/reflect/Field;", "setAccessible"),
                    Api("Ljava/lang/reflect/Method;", "setAccessible"), Api("Ljava/lang/reflect/Constructor;", "setAccessible")),
            ),
            "web-page" to Capability("It shows a web page", listOf(Api("Landroid/webkit/WebView;"))),
            "browser-cookies" to Capability("It reads the browser's cookies", listOf(Api("Landroid/webkit/CookieManager;"))),
            "installs-apps" to Capability("It can install apps", listOf(Api("Landroid/content/pm/PackageInstaller;"))),
        )

        val SECRETS = mapOf(
            // With the key itself after it, on its own line or after a few headers. Code that reads keys has the first line alone.
            "a private key" to Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----(?:\\s|\\\\[rn]|[A-Za-z-]+: [^\\n]*\\n)*[A-Za-z0-9+/=]{40}"),
            "a Glassworks shard signing key" to Regex("GLASSWORKS-SHARD-KEY 1\\s"),
            "a Home Assistant token" to Regex("eyJ[A-Za-z0-9_-]{10,}\\.eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{20,}"),
            "a GitHub token" to Regex("\\bgh[pousr]_[A-Za-z0-9]{36,}"),
            "an AWS key" to Regex("\\bAKIA[0-9A-Z]{16}\\b"),
            "a Google API key" to Regex("\\bAIza[0-9A-Za-z_-]{35}\\b"),
        )
        val HOME_ADDRESS = Regex("(?<![0-9.])(?:192\\.168|10\\.\\d{1,3}|172\\.(?:1[6-9]|2\\d|3[01]))\\.\\d{1,3}\\.\\d{1,3}(?![0-9.])")

        fun readable(type: String) = type.removePrefix("L").removeSuffix(";").replace('/', '.').replace('$', '.').let { if (it.length > MAX_NAME) it.take(MAX_NAME) + "…" else it }
        const val MAX_NAME = 120
        fun count(n: Int, what: String) = if (n == 1) "one $what" else "$n $what" + if (what.endsWith("s")) "es" else "s"

        /** The first few of [names], sorted, and how many more. */
        fun list(names: List<String>): String {
            val sorted = names.distinct().sorted()
            return sorted.take(3).joinToString() + if (sorted.size > 3) " and ${sorted.size - 3} more" else ""
        }
    }
}
