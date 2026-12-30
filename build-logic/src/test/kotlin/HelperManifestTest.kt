import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The extension's version ([HelperManifest]): another one for any change in its files, else the same. */
class HelperManifestTest {
    @get:Rule val tmp = TemporaryFolder()
    private val manifest = """{ "manifest_version": 2, "version": "1.8", "name": "Helper" }"""

    private fun version(text: String, dir: File) = Regex(""""version": "([^"]*)"""").find(HelperManifest.versioned(text, dir))!!.groupValues[1]

    @Test fun anyChangeIsAnotherVersion() {
        val dir = tmp.newFolder()
        val script = File(dir, "content.js").apply { writeText("a") }
        val first = version(manifest, dir)
        assertEquals("the same files, the same version", first, version(manifest, dir))
        script.writeText("b")
        val second = version(manifest, dir)
        File(dir, "more.js").writeText("")
        val third = version(manifest, dir)
        val fourth = version(manifest.replace("Helper", "Help"), dir)
        assertEquals("$first, $second, $third, $fourth", 4, setOf(first, second, third, fourth).size)
        for (v in listOf(first, second, third, fourth)) assertTrue(v, Regex("""1\.8\.(0|[1-9]\d{0,8})""").matches(v))
    }

    @Test fun onlyTheVersionChangesInTheManifest() {
        val dir = tmp.newFolder().also { File(it, "content.js").writeText("a") }
        val out = HelperManifest.versioned(manifest, dir)
        assertNotEquals(manifest, out)
        assertEquals(manifest, out.replace(Regex("""1\.8\.\d+"""), "1.8"))
    }

    /** The real one, as both engines' builds read it. */
    @Test fun theExtensionsOwnManifestGetsOne() {
        val main = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "engines/engine-gecko/src/main") }.first { it.isDirectory }
        assertTrue(version(File(main, "extension/manifest.json").readText(), File(main, "assets/extension")).startsWith("1.8."))
    }
}
