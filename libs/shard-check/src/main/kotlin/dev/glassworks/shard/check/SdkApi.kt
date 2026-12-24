/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import dev.glassworks.shard.format.ShardManifest
import java.lang.invoke.MethodType

/** The public API a panel gives a shard, from the libraries' own dumps (`api/<name>.api`), which CI keeps true. */
internal class SdkApi private constructor(private val classes: Map<String, Entry>) {
    private class Entry(val supertypes: List<String>, val methods: Set<String>, val fields: Set<String>)

    /** Whether [type] (`Ldev/glassworks/shard/Shard;`) is part of it. */
    fun has(type: String): Boolean = plain(type) in classes

    /** Whether [method] can be called on a panel, counting what a class gets from outside the API, as from Object or Enum. */
    fun has(method: MethodRef): Boolean = find(plain(method.owner), method.name + method.descriptor)

    /** Whether [field] is there to read on a panel. */
    fun has(field: FieldRef): Boolean = findField(plain(field.owner), field.name)

    private fun findField(name: String, field: String): Boolean {
        val entry = classes[name] ?: return false
        return field in entry.fields || entry.supertypes.any { findField(it, field) }
    }

    private fun find(name: String, signature: String): Boolean {
        val entry = classes[name] ?: return inherited(name)?.contains(signature) ?: true
        if (signature in entry.methods || signature in OBJECT) return true
        return entry.supertypes.any { find(it, signature) }
    }

    companion object {
        private val CLASS = Regex("""^public .*?(?:class|interface) (\S+)(?: : (.+?))? \{$""")
        private val METHOD = Regex("""^\t(?:public|protected) .*?fun (\S+) (\(.*)$""")
        private val FIELD = Regex("""^\t(?:public|protected) .*?field (\S+) \S+$""")
        private val OBJECT = setOf(
            "toString()Ljava/lang/String;", "hashCode()I", "equals(Ljava/lang/Object;)Z", "getClass()Ljava/lang/Class;",
            "wait()V", "notify()V", "notifyAll()V",
        )

        private fun plain(type: String) = type.removePrefix("L").removeSuffix(";")

        /** The methods of a class outside the API that one in it extends, java/lang/Enum say, or null for one this JVM doesn't have. */
        private fun inherited(name: String): Set<String>? = try {
            Class.forName(name.replace('/', '.'), false, SdkApi::class.java.classLoader).methods
                .mapTo(HashSet()) { it.name + MethodType.methodType(it.returnType, it.parameterTypes).toMethodDescriptorString() }
        } catch (_: ClassNotFoundException) {
            null
        }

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
            var fields = HashSet<String>()
            for (line in dump.lineSequence().map { it.trimEnd('\r') }) {
                CLASS.find(line)?.let { m ->
                    name = m.groupValues[1]
                    supertypes = m.groupValues[2].split(", ").filter { it.isNotEmpty() }
                    methods = HashSet()
                    fields = HashSet()
                }
                METHOD.find(line)?.let { m -> methods += m.groupValues[1] + m.groupValues[2] }
                FIELD.find(line)?.let { m -> fields += m.groupValues[1] }
                if (line == "}") name?.let { classes[it] = Entry(supertypes, methods, fields); name = null }
            }
            return SdkApi(classes)
        }
    }
}

/** A text resource beside these classes, or null. */
internal fun resource(name: String): String? =
    SdkApi::class.java.getResourceAsStream("/dev/glassworks/shard/check/$name")?.use { it.readBytes().toString(Charsets.UTF_8) }
