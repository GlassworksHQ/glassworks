/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ShardManifestTest {
    private val good = Packages.manifest()

    private fun rejects(contains: String, json: String) {
        try {
            ShardManifest.parse(json)
            fail("accepted: $json")
        } catch (e: ShardRefusal) {
            assertEquals(ShardRefusal.Kind.MANIFEST, e.kind)
            assertTrue("'${e.message}' should say '$contains'", e.message!!.contains(contains))
        }
    }

    private fun with(field: String, value: String) = good.toJson().replace(Regex("\"$field\": [^,\\n]+(?=,?\\n)"), Regex.escapeReplacement("\"$field\": $value"))

    @Test fun `toJson and parse round-trip, fields in a fixed order`() {
        val json = good.toJson()
        assertEquals(good, ShardManifest.parse(json))
        assertEquals(
            """
            {
              "format": 2,
              "id": "hello",
              "name": "Hello",
              "version": "1.0.0",
              "publisher": "Example",
              "main": "com.example.hello.HelloShard",
              "apiVersion": 1,
              "minSdk": 26,
              "abis": [],
              "uses": ["speaker"]
            }
            """.trimIndent() + "\n",
            json,
        )
        assertEquals("shard_hello_", good.entityPrefix)
    }

    @Test fun `format 1 manifests with minApp still parse, and format 2 refuses minApp`() {
        val v1 = """
            {
              "format": 1,
              "id": "hello",
              "name": "Hello",
              "version": "1.0.0",
              "publisher": "Example",
              "main": "com.example.hello.HelloShard",
              "apiVersion": 1,
              "minApp": "1.2.0",
              "minSdk": 26,
              "abis": [],
              "uses": ["speaker"]
            }
        """.trimIndent()
        assertEquals(good, ShardManifest.parse(v1))
        rejects("minApp must be a string", v1.replace("  \"minApp\": \"1.2.0\",\n", ""))
        rejects("minApp must be a string", v1.replace("\"minApp\": \"1.2.0\"", "\"minApp\": 120"))
        rejects("minApp must be MAJOR.MINOR.PATCH", v1.replace("\"minApp\": \"1.2.0\"", "\"minApp\": \"1.2\""))
        rejects("an unknown field \"sandbox\"", v1.replace("\"format\": 1,", "\"format\": 1, \"sandbox\": true,"))
        rejects("an unknown field \"minApp\"", good.toJson().replace("\"apiVersion\": 1,", "\"apiVersion\": 1, \"minApp\": \"1.2.0\","))
    }

    @Test fun `the id is lowercase letters and digits, without underscores`() {
        for (id in listOf("\"a\"", "\"Hello\"", "\"hello_world\"", "\"hello-world\"", "\"1hello\"", "\"${"a".repeat(33)}\"")) rejects("id must be", with("id", id))
        ShardManifest.parse(with("id", "\"sip2\""))
    }

    @Test fun `each field's rule`() {
        rejects("name must not be empty", with("name", "\"  \""))
        rejects("name must be at most 40", with("name", "\"${"x".repeat(41)}\""))
        rejects("name must be one line", with("name", "\"Two\\nlines\""))
        rejects("publisher must not start or end with a space", with("publisher", "\" Example\""))
        rejects("version must be MAJOR.MINOR.PATCH", with("version", "\"1.0\""))
        rejects("version must be MAJOR.MINOR.PATCH", with("version", "\"1.0.0-beta\""))
        rejects("version must be MAJOR.MINOR.PATCH", with("version", "\"01.0.0\""))
        rejects("main must be a class name", with("main", "\"not a class\""))
        rejects("apiVersion must be 1 or more", with("apiVersion", "0"))
        // A newer SDK's shard still reads: the panel then says it needs a newer Glassworks (installableOn), not "broken".
        assertEquals(ShardManifest.API_VERSION + 1, ShardManifest.parse(with("apiVersion", "${ShardManifest.API_VERSION + 1}")).apiVersion)
        rejects("minSdk must be 26", with("minSdk", "25"))
        rejects("abis may only name", with("abis", "[\"mips\"]"))
        rejects("abis names an ABI twice", with("abis", "[\"x86\", \"x86\"]"))
        rejects("uses may only name", with("uses", "[\"root\"]"))
        rejects("uses names something twice", with("uses", "[\"network\", \"network\"]"))
        rejects("only whole numbers", with("apiVersion", "1.5"))
        rejects("minSdk must be a whole number", with("minSdk", "\"26\""))
    }

    @Test fun `the JSON is read strictly`() {
        rejects("not valid JSON", "{")
        rejects("not a JSON object", "[]")
        rejects("the key \\\"id\\\" twice".replace("\\\"", "\""), good.toJson().replace("\"id\": \"hello\",", "\"id\": \"hello\", \"id\": \"evil\","))
        rejects("an unknown field \"sandbox\"", good.toJson().replace("\"format\": 2,", "\"format\": 2, \"sandbox\": true,"))
        rejects("text after the JSON value", good.toJson() + "{}")
        rejects("no format", good.toJson().replace("\"format\": 2,", ""))
        rejects("format 3, but this panel reads format 2", with("format", "3"))
        rejects("id must be a string", with("id", "null"))
    }

    @Test fun `versions compare by number, a prerelease as its release`() {
        assertTrue(ShardManifest.compareVersions("1.10.0", "1.9.9") > 0)
        assertTrue(ShardManifest.compareVersions("1.2.0", "1.2.1") < 0)
        assertEquals(0, ShardManifest.compareVersions("1.2.0-beta.3", "1.2.0"))
        assertEquals(0, ShardManifest.compareVersions("2.0.0", "2.0.0"))
    }
}
