/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import dev.glassworks.shard.format.ShardManifest

/** The public API a panel gives a shard, from the libraries' own dumps (`api/<name>.api`), which CI keeps true. */
internal class SdkApi private constructor(private val classes: Map<String, Entry>) {
    private class Entry(val supertypes: List<String>, val methods: Set<String>)

    /** Whether [type] (`Ldev/glassworks/shard/Shard;`) is part of it. */
    fun has(type: String): Boolean = plain(type) in classes

    /** Whether [method] can be called on a panel. True for what a class gets from outside the API, as from Object. */
    fun has(method: MethodRef): Boolean = find(plain(method.owner), method.name + method.descriptor)

    private fun find(name: String, signature: String): Boolean {
        val entry = classes[name] ?: return true
        if (signature in entry.methods || signature in OBJECT) return true
        return entry.supertypes.any { find(it, signature) }
    }

    companion object {
        private val CLASS = Regex("""^public .*?(?:class|interface) (\S+)(?: : (.+?))? \{$""")
        private val METHOD = Regex("""^\tpublic .*?fun (\S+) (\(.*)$""")
        private val OBJECT = setOf(
            "toString()Ljava/lang/String;", "hashCode()I", "equals(Ljava/lang/Object;)Z", "getClass()Ljava/lang/Class;",
            "wait()V", "notify()V", "notifyAll()V",
        )

        private fun plain(type: String) = type.removePrefix("L").removeSuffix(";")

        /** The newest API this module knows. */
        val newest: SdkApi by lazy { checkNotNull(of(ShardManifest.API_VERSION)) { "shard-check was built without the newest SDK's dump" } }

        /** The API of SDK [apiVersion], with esphome-api's, or null for a version newer than this module. */
        fun of(apiVersion: Int): SdkApi? {
            val sdk = resource("sdk-$apiVersion.api") ?: return null
            return parse(sdk + "\n" + checkNotNull(resource("esphome.api")) { "shard-check was built without esphome-api's dump" })
        }

        fun parse(dump: String): SdkApi {
            val classes = HashMap<String, Entry>()
            var name: String? = null
            var supertypes = emptyList<String>()
            var methods = HashSet<String>()
            for (line in dump.lineSequence().map { it.trimEnd('\r') }) {
                CLASS.find(line)?.let { m ->
                    name = m.groupValues[1]
                    supertypes = m.groupValues[2].split(", ").filter { it.isNotEmpty() }
                    methods = HashSet()
                }
                METHOD.find(line)?.let { m -> methods += m.groupValues[1] + m.groupValues[2] }
                if (line == "}") name?.let { classes[it] = Entry(supertypes, methods); name = null }
            }
            return SdkApi(classes)
        }
    }
}

/** A text resource beside these classes, or null. */
internal fun resource(name: String): String? =
    SdkApi::class.java.getResourceAsStream("/dev/glassworks/shard/check/$name")?.use { it.readBytes().toString(Charsets.UTF_8) }
