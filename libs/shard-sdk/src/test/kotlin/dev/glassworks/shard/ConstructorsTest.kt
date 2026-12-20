/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Every public constructor the SDK ever had stays, with the same JVM signature: a shard built against an older SDK calls
 * it by that signature. A new parameter goes at the end, in a new constructor, and the old one stays as an explicit
 * secondary constructor (README.md, API versions).
 *
 * `constructors.txt` lists them all. A constructor missing from the API dump (`api/shard-sdk.api`) fails here; so does
 * one in the dump that the list doesn't have yet, so that each new one is recorded, and kept, from then on.
 */
class ConstructorsTest {
    private fun constructors(dump: List<String>): List<String> {
        var owner: String? = null
        val found = ArrayList<String>()
        for (line in dump) {
            Regex("""^public .*class ([\w/$]+)""").find(line)?.let { owner = it.groupValues[1] }
            if (line.trim() == "}") owner = null
            Regex("""^\s+public (?:synthetic )?fun <init> (\(.*\)V)$""").find(line)?.let { m ->
                found += "${owner ?: error("a constructor outside a class: $line")} ${m.groupValues[1]}"
            }
        }
        return found.sorted()
    }

    private val dump = File("api/shard-sdk.api").readLines()
    private val frozen = javaClass.getResource("constructors.txt")!!.readText().lines()
        .filter { it.isNotBlank() && !it.startsWith("#") }.sorted()

    @Test fun `no public constructor ever disappears`() {
        val missing = frozen - constructors(dump).toSet()
        assertEquals(
            "these public constructors are gone from the API dump; keep each as an explicit secondary constructor",
            emptyList<String>(), missing,
        )
    }

    @Test fun `every public constructor is recorded, so it's kept from now on`() {
        val unrecorded = constructors(dump) - frozen.toSet()
        assertEquals(
            "new public constructors: add these lines to src/test/resources/dev/glassworks/shard/constructors.txt",
            emptyList<String>(), unrecorded,
        )
    }

    @Test fun `the dump is read as it's written`() {
        val sample = listOf(
            "public final class dev/glassworks/shard/Setting\$Note : dev/glassworks/shard/Setting {",
            "\tpublic fun <init> (Ljava/lang/String;)V",
            "\tpublic final fun getText ()Ljava/lang/String;",
            "}",
            "public final class dev/glassworks/shard/OverlayOptions {",
            "\tpublic fun <init> ()V",
            "\tpublic synthetic fun <init> (Ljava/lang/Long;ILkotlin/jvm/internal/DefaultConstructorMarker;)V",
            "}",
        )
        assertEquals(
            listOf(
                "dev/glassworks/shard/OverlayOptions ()V",
                "dev/glassworks/shard/OverlayOptions (Ljava/lang/Long;ILkotlin/jvm/internal/DefaultConstructorMarker;)V",
                "dev/glassworks/shard/Setting\$Note (Ljava/lang/String;)V",
            ),
            constructors(sample),
        )
    }
}
