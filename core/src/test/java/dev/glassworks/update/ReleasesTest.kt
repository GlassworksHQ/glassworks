/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import dev.glassworks.pane.BlueprintLinks
import dev.glassworks.platform.AppBuild
import dev.glassworks.testing.RepoFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest

/** Release JSON parsing and asset selection, against a fixture shaped like GitHub's real response. */
class ReleasesTest {

    /** `Build.SUPPORTED_ABIS` on the S1 (32-bit userspace). */
    private val S1 = listOf("armeabi-v7a", "armeabi")

    private fun resource(name: String) = javaClass.classLoader!!.getResource("update/$name")!!.readText()
    private val latest = resource("release_latest.json")
    private fun edited(edit: JSONObject.() -> Unit) = JSONObject(latest).apply(edit).toString()
    private fun refusal(json: String): String = try {
        Releases.offer(Releases.parse(json), S1, ReleaseLine.AQARA_S1_PLUS)
        fail("expected a refusal"); ""
    } catch (e: ReleaseFormatException) {
        e.message!!
    }

    @Test fun parsesGithubRelease() {
        val r = Releases.parse(latest)
        assertEquals("v1.3.0", r.tag)
        assertEquals("Glassworks 1.3.0", r.name)
        assertFalse(r.draft)
        assertFalse(r.prerelease)
        assertEquals(listOf("s1-kiosk-1.3.0.apk", "s1-kiosk-1.3.0.apk.sha256"), r.assets.map { it.name })
        assertEquals(14L, r.assets[0].size)
        assertNotNull(r.assets[0].digest)
    }

    @Test fun selectsTheTwoAssets() {
        val o = Releases.offer(Releases.parse(latest), S1, ReleaseLine.AQARA_S1_PLUS)
        assertEquals(AppVersion(1, 3, 0), o.version)
        assertEquals("s1-kiosk-1.3.0.apk", o.apk!!.name)
        assertEquals("https://github.com/GlassworksHQ/glassworks/releases/download/v1.3.0/s1-kiosk-1.3.0.apk", o.apk.url)
        assertEquals("s1-kiosk-1.3.0.apk.sha256", o.sha256!!.name)
        assertEquals("https://github.com/GlassworksHQ/glassworks/releases/tag/v1.3.0", o.releaseUrl)
        assertTrue(o.notes.startsWith("## What's Changed"))
        // The fixture's .sha256 file and GitHub's own digest agree, as the manager requires.
        assertArrayEquals(o.apk.digest, Releases.parseSha256(resource("s1-kiosk-1.3.0.apk.sha256"), o.apk.name))
    }

    @Test fun extraAssetsAreIgnored() {
        val json = edited {
            getJSONArray("assets").put(JSONObject().put("name", "s1-kiosk-1.3.0-debug.apk").put("size", 9)
                .put("browser_download_url", "https://github.com/GlassworksHQ/glassworks/releases/download/v1.3.0/s1-kiosk-1.3.0-debug.apk"))
        }
        assertEquals("s1-kiosk-1.3.0.apk", Releases.offer(Releases.parse(json), S1, ReleaseLine.AQARA_S1_PLUS).apk!!.name)
    }

    @Test fun refusesDraftsAndPrereleases() {
        assertTrue(refusal(edited { put("draft", true) }).contains("draft"))
        assertTrue(refusal(edited { put("prerelease", true) }).contains("pre-release"))
        assertTrue(refusal(edited { put("tag_name", "v1.3.0-rc.1") }).contains("pre-release"))
    }

    @Test fun refusesOddTagsAndAssets() {
        assertTrue(refusal(edited { put("tag_name", "nightly") }).contains("not a version"))
        // Assets named for another version than the tag.
        assertTrue(refusal(edited { put("tag_name", "v1.3.1") }).contains("has no s1-kiosk-1.3.1.apk"))
        assertTrue(refusal(edited { put("assets", JSONArray()) }).contains("has no"))
        val noSha = edited { getJSONArray("assets").remove(1) }
        assertTrue(refusal(noSha).contains("s1-kiosk-1.3.0.apk.sha256"))
        val twoApks = edited { getJSONArray("assets").put(JSONObject(getJSONArray("assets").getJSONObject(0).toString())) }
        assertTrue(refusal(twoApks).contains("has no"))
        assertTrue(refusal(edited { getJSONArray("assets").getJSONObject(0).put("size", 0) }).contains("empty"))
        assertTrue(refusal(edited { getJSONArray("assets").getJSONObject(0).put("size", Releases.MAX_APK_BYTES + 1) }).contains("too large"))
    }

    @Test fun refusesUnexpectedDownloadUrls() {
        fun withUrl(u: String) = edited { getJSONArray("assets").getJSONObject(0).put("browser_download_url", u) }
        val good = "https://github.com/GlassworksHQ/glassworks/releases/download/v1.3.0/s1-kiosk-1.3.0.apk"
        for (bad in listOf(
            good.replace("https://", "http://"),
            good.replace("github.com", "evil.example"),
            good.replace("github.com", "github.com.evil.example"),
            good.replace("/v1.3.0/", "/v1.2.0/"),
            "$good?x=1",
            "https://github.com/GlassworksHQ/glassworks/raw/main/s1-kiosk-1.3.0.apk",
        )) {
            assertTrue(bad, refusal(withUrl(bad)).contains("unexpected download URL"))
        }
        // A renamed/transferred repo keeps working (GitHub redirects the API; the download path shape is the same).
        // This is how 0.4.3, built for aguilaair/aqara-s1-unleashed, takes releases after the moves.
        assertEquals(AppVersion(1, 3, 0), Releases.offer(Releases.parse(withUrl(good.replace("GlassworksHQ/", "newowner/"))), S1, ReleaseLine.AQARA_S1_PLUS).version)
    }

    @Test fun malformedJsonNeverCrashes() {
        for (bad in listOf("", "null", "[]", "{", "{\"message\":\"Not Found\"}", "<html>rate limited</html>",
            "{\"tag_name\": 5, \"assets\": \"nope\"}")) {
            try {
                Releases.offer(Releases.parse(bad), S1, ReleaseLine.AQARA_S1_PLUS)
                fail("'$bad' should be refused")
            } catch (_: ReleaseFormatException) {
            }
        }
        // Nulls where GitHub allows them.
        val r = Releases.parse(edited { put("body", JSONObject.NULL); put("name", JSONObject.NULL) })
        assertEquals("", r.body)
        assertEquals("", r.name)
    }

    @Test fun parsesSha256Files() {
        val hex = "cb4870807289f0ebb14bbfc941421b08f5766fa0346c1828bd5f09a955ccd560"
        val want = MessageDigest.getInstance("SHA-256").digest("fake apk bytes".toByteArray())
        val apk = "s1-kiosk-1.3.0.apk"
        assertArrayEquals(want, Releases.parseSha256("$hex  $apk\n", apk))
        assertArrayEquals(want, Releases.parseSha256("$hex *$apk", apk)) // binary-mode sha256sum
        assertArrayEquals(want, Releases.parseSha256("\n${hex.uppercase()}\n", apk)) // bare digest
        assertNull(Releases.parseSha256("$hex  s1-kiosk-1.2.0.apk", apk)) // for another file
        assertNull(Releases.parseSha256(hex.drop(1), apk))
        assertNull(Releases.parseSha256("${hex.dropLast(1)}g  $apk", apk))
        assertNull(Releases.parseSha256("", apk))
        assertEquals(hex, Releases.hex(want))
    }

    @Test fun parsesGithubDigests() {
        val hex = "cb4870807289f0ebb14bbfc941421b08f5766fa0346c1828bd5f09a955ccd560"
        assertEquals(hex, Releases.hex(Releases.parseDigest("sha256:$hex")!!))
        assertNull(Releases.parseDigest("sha512:$hex"))
        assertNull(Releases.parseDigest(hex))
        assertNull(Releases.parseDigest(""))
        assertNull(Releases.parseDigest(null))
    }

    @Test fun summaryIsTidyAndShort() {
        val o = Releases.offer(Releases.parse(latest), S1, ReleaseLine.AQARA_S1_PLUS)
        val s = Releases.summary(o.notes)
        assertFalse(s.contains("Full Changelog"))
        assertFalse(s.contains("\r"))
        assertFalse(s.contains("\n\n\n"))
        assertTrue(s.length <= Releases.MAX_SUMMARY)
        assertEquals("Status\n\nnotes", Releases.summary("notes\n", "Status"))
        val long = Releases.summary("x".repeat(1000), "Install failed")
        assertEquals(Releases.MAX_SUMMARY, long.length)
        assertTrue(long.startsWith("Install failed\n\n") && long.endsWith("…"))
        // Never splits a surrogate pair.
        val emoji = Releases.summary("a".repeat(253) + "🚀" + "b")
        assertFalse(emoji.dropLast(1).last().isHighSurrogate())
    }

    @Test fun summaryFromTheChangelogNeverCutsInsideMarkdown() {
        // The v0.3.0 section of the repo's CHANGELOG.md: long, nested, with bold text across lines.
        val changelog = RepoFiles.file("CHANGELOG.md").readText()
        assertTrue("CHANGELOG.md has no ## [0.3.0] section", "## [0.3.0]" in changelog)
        val notes = changelog.substringAfter("## [0.3.0]").substringAfter("\n").substringBefore("\n## [")
        assertTrue("the 0.3.0 notes are too short to test the cut: ${notes.length}", notes.length > Releases.MAX_SUMMARY)
        val s = Releases.summary(notes)
        assertTrue(s, s.length <= Releases.MAX_SUMMARY)
        assertTrue(s, s.startsWith("**"))
        assertEquals(s, 0, Regex("\\*\\*").findAll(s).count() % 2)   // bold markers balanced
        assertFalse(s, s.contains("…"))                              // whole pieces, no mid-text cut
        assertFalse(s, s.lines().any { it.startsWith("  ") })        // no nested bullets
    }

    @Test fun summaryWithStatusAndShortNotes() {
        val s = Releases.summary("**One line.**\n\n### Fixed\n- A thing.\n- Another thing.", "Install failed: x")
        assertEquals("Install failed: x\n\n**One line.**\n\n### Fixed\n- A thing.\n- Another thing.", s)
    }

    // ---------------------------------------------------------------- one repo, several frames

    /** The fixture as release [version] under [tag] (assets and their URLs follow), optionally a draft. */
    private fun release(tag: String, version: String = "1.3.0", draft: Boolean = false): JSONObject {
        val json = latest.replace("1.3.0", version).replace("/download/v$version/", "/download/$tag/")
        return JSONObject(json).put("tag_name", tag).put("draft", draft)
    }
    private fun list(vararg r: JSONObject) = JSONArray(r.toList()).toString()

    @Test fun tagsOfThisAppOnly() {
        assertEquals(AppVersion(1, 2, 3), Releases.tagVersion("v1.2.3"))
        assertEquals(AppVersion(1, 2, 3), Releases.tagVersion("aqara-s1-plus-v1.2.3"))
        assertNull(Releases.tagVersion("lululemon-mirror-v1.2.3"))
        assertNull(Releases.tagVersion("esphome-api-v1.2.3"))
        assertNull(Releases.tagVersion("libs/esphome-api/v1.2.3")) // libs-release.yml's tags (#153)
        assertNull(Releases.tagVersion("aqara-s1-v1.2.3"))
        assertNull(Releases.tagVersion("installer-files-3"))
    }

    // ---------------------------------------------------------------- the generic app's own releases (#23)

    /** The fixture as a release of Glassworks for generic Android: its tag, and its APK names for [abis]. */
    private fun genericRelease(
        version: String = "1.3.0",
        abis: List<String> = listOf("arm64-v8a", "armeabi-v7a"),
        tag: String = "generic-android-v$version",
        stem: String = "glassworks-generic-android",
    ): JSONObject {
        val base = JSONObject(release(tag, version).toString())
        val template = base.getJSONArray("assets")
        val assets = JSONArray()
        for (abi in abis) for (i in 0 until template.length()) {
            val a = JSONObject(template.getJSONObject(i).toString())
            val name = a.getString("name").replace("s1-kiosk-", "$stem-$abi-")
            a.put("name", name).put("browser_download_url", "https://github.com/GlassworksHQ/glassworks/releases/download/$tag/$name")
            assets.put(a)
        }
        return base.put("assets", assets)
    }

    private val tablet = listOf("arm64-v8a")

    @Test fun theGenericAppReadsOnlyItsOwnTags() {
        val line = ReleaseLine.GENERIC_ANDROID
        assertEquals(AppVersion(1, 2, 3), line.tagVersion("generic-android-v1.2.3"))
        assertNull("The S1 app's plain tags aren't its", line.tagVersion("v1.2.3"))
        assertNull(line.tagVersion("aqara-s1-plus-v1.2.3"))
        assertNull("nor are its tags the S1 app's", Releases.tagVersion("generic-android-v1.2.3"))
        assertNull(ReleaseLine.AQARA_S1_PLUS.tagVersion("generic-android-v1.2.3"))
    }

    @Test fun theGenericAppTakesItsOwnApkForTheDevicesAbi() {
        val o = Releases.offer(Releases.parse(genericRelease().toString()), tablet, ReleaseLine.GENERIC_ANDROID)
        assertEquals(AppVersion(1, 3, 0), o.version)
        assertEquals("glassworks-generic-android-arm64-v8a-1.3.0.apk", o.apk!!.name)
        assertEquals("glassworks-generic-android-arm64-v8a-1.3.0.apk.sha256", o.sha256!!.name)
        val armv7 = Releases.offer(Releases.parse(genericRelease().toString()), listOf("armeabi-v7a", "armeabi"), ReleaseLine.GENERIC_ANDROID)
        assertEquals("glassworks-generic-android-armeabi-v7a-1.3.0.apk", armv7.apk!!.name)
    }

    @Test fun neitherAppTakesTheOthersRelease() {
        // Newest first: the S1 app's 2.0.0 after the generic app's 1.3.0, and the other way round.
        val both = Releases.parseList(list(release("aqara-s1-plus-v2.0.0", "2.0.0"), genericRelease("1.3.0")))
        val generic = Releases.newest(both, tablet, ReleaseLine.GENERIC_ANDROID)
        assertEquals(AppVersion(1, 3, 0), generic.offer!!.version)
        assertNull(generic.problem)
        val s1 = Releases.newest(Releases.parseList(list(genericRelease("2.0.0"), release("v1.3.0"))), S1, ReleaseLine.AQARA_S1_PLUS)
        assertEquals(AppVersion(1, 3, 0), s1.offer!!.version)
        assertNull(s1.problem)
        assertNull("The S1 app's APK under a generic tag is no offer", Releases.newest(Releases.parseList(list(release("generic-android-v2.0.0", "2.0.0"))), tablet, ReleaseLine.GENERIC_ANDROID).offer)
    }

    /** The legacy build's release (#198): its own tag and APK names, as [genericRelease]'s. */
    private fun legacyRelease(version: String = "1.3.0") =
        genericRelease(version, tag = "generic-android-legacy-v$version", stem = "glassworks-generic-android-legacy")

    /** #198: the legacy build (Android 6-7) has its own line, and the generic one never reads its tags, nor back. */
    @Test fun theLegacyBuildReadsOnlyItsOwnTags() {
        val legacy = ReleaseLine.GENERIC_ANDROID_LEGACY
        assertEquals(AppVersion(1, 2, 3), legacy.tagVersion("generic-android-legacy-v1.2.3"))
        assertNull(legacy.tagVersion("generic-android-v1.2.3"))
        assertNull(legacy.tagVersion("v1.2.3"))
        assertNull(legacy.tagVersion("aqara-s1-plus-v1.2.3"))
        assertNull("the generic line's prefix is a prefix of the legacy one's: still not its tag", ReleaseLine.GENERIC_ANDROID.tagVersion("generic-android-legacy-v1.2.3"))
        assertNull(ReleaseLine.AQARA_S1_PLUS.tagVersion("generic-android-legacy-v1.2.3"))
    }

    /** Its id is the product in the update check's User-Agent (glassworks-generic-android-legacy/1.2.3). */
    @Test fun theLegacyLinesIdIsItsOwn() {
        assertEquals("glassworks-generic-android-legacy", ReleaseLine.GENERIC_ANDROID_LEGACY.id)
        assertEquals("glassworks-generic-android", ReleaseLine.GENERIC_ANDROID.id)
    }

    /** Each line's tag for a version is one its own update check reads as that version, and no other line's. */
    @Test fun eachLineTagsAVersionWithItsOwnPrefix() {
        assertEquals("aqara-s1-plus-v0.5.0", ReleaseLine.AQARA_S1_PLUS.tag("0.5.0"))
        assertEquals("generic-android-v0.5.0", ReleaseLine.GENERIC_ANDROID.tag("0.5.0"))
        assertEquals("generic-android-legacy-v0.5.0", ReleaseLine.GENERIC_ANDROID_LEGACY.tag("0.5.0"))
        val lines = listOf(ReleaseLine.AQARA_S1_PLUS, ReleaseLine.GENERIC_ANDROID, ReleaseLine.GENERIC_ANDROID_LEGACY)
        for (line in lines) {
            assertEquals(line.id, AppVersion.parse("0.5.0"), line.tagVersion(line.tag("0.5.0")))
            for (other in lines - line) assertNull("${other.id} reads ${line.tag("0.5.0")}", other.tagVersion(line.tag("0.5.0")))
        }
    }

    /**
     * A release's blueprint links point at its own line's tag (#592): `v0.4.4` was the last plain S1 tag, and
     * a link to a tag that doesn't exist fails in Home Assistant's import dialog. A test build keeps its commit
     * and a development build follows main, on every line.
     */
    @Test fun eachLinesBlueprintsComeFromItsOwnReleaseTag() {
        val release = AppBuild("0.5.0", 500, debug = false)
        assertEquals("aqara-s1-plus-v0.5.0", BlueprintLinks.ref(release, ReleaseLine.AQARA_S1_PLUS::tag))
        assertEquals("generic-android-v0.5.0", BlueprintLinks.ref(release, ReleaseLine.GENERIC_ANDROID::tag))
        assertEquals("generic-android-legacy-v0.5.0", BlueprintLinks.ref(release, ReleaseLine.GENERIC_ANDROID_LEGACY::tag))
        for (line in listOf(ReleaseLine.AQARA_S1_PLUS, ReleaseLine.GENERIC_ANDROID, ReleaseLine.GENERIC_ANDROID_LEGACY)) {
            assertEquals("28c157d", BlueprintLinks.ref(release.copy(testBuild = "28c157d"), line::tag))
            assertEquals("main", BlueprintLinks.ref(AppBuild("0.1.0", 1, debug = true), line::tag))
        }
    }

    /** pane-api can't see [AppVersion]: its copy of the versionCode rule must agree, betas too. */
    @Test fun blueprintRefsAgreeWithTheVersionCodeRule() {
        val tag = { v: String -> "t-$v" }
        for (v in listOf("0.0.1", "0.5.0", "1.0.9", "1.1.0-beta.1", "1.1.0-beta.49", "2.0.0-beta.7", "1.1.1-beta.1", "1.1.0-rc.1")) {
            val code = AppVersion.parse(v)!!.versionCode
            if (code == null) assertEquals(v, "main", BlueprintLinks.ref(AppBuild(v, 1, debug = false), tag))
            else assertEquals(v, "t-$v", BlueprintLinks.ref(AppBuild(v, code, debug = false), tag))
        }
    }

    /**
     * One page holds three app lines and the libraries now: GitHub's largest (100). At 7 kB a release on average
     * and 10 kB at most (2026-11-16), a full page is about 1 MB, inside the check's cap with room to spare.
     */
    @Test fun oneCheckReadsAHundredReleasesWithinItsCap() {
        assertTrue(Releases.LIST_URL, Releases.LIST_URL.endsWith("?per_page=100"))
        assertTrue(UpdateManager.MAX_JSON_BYTES >= 100 * 10 * 1024 * 3)
    }

    @Test fun theLegacyBuildTakesItsOwnApkAndNeitherTakesTheOthers() {
        val o = Releases.offer(Releases.parse(legacyRelease().toString()), listOf("arm64-v8a", "armeabi-v7a", "armeabi"), ReleaseLine.GENERIC_ANDROID_LEGACY)
        assertEquals("glassworks-generic-android-legacy-arm64-v8a-1.3.0.apk", o.apk!!.name)
        // Newest first: the generic 2.0.0 above the legacy 1.3.0, and the other way round.
        val legacy = Releases.newest(Releases.parseList(list(genericRelease("2.0.0"), legacyRelease("1.3.0"))), tablet, ReleaseLine.GENERIC_ANDROID_LEGACY)
        assertEquals(AppVersion(1, 3, 0), legacy.offer!!.version)
        assertNull(legacy.problem)
        val generic = Releases.newest(Releases.parseList(list(legacyRelease("2.0.0"), genericRelease("1.3.0"))), tablet, ReleaseLine.GENERIC_ANDROID)
        assertEquals(AppVersion(1, 3, 0), generic.offer!!.version)
        assertNull(generic.problem)
    }

    // ---------------------------------------------------------------- the Google Play build (#1499)

    /** The generic app's release with the word that Play serves it: the asset play-sync.yml adds. */
    private fun onPlay(release: JSONObject, version: String = "1.3.0", url: String? = null): JSONObject {
        val tag = release.getString("tag_name")
        val name = "google-play-$version.txt"
        return release.put("assets", release.getJSONArray("assets").put(JSONObject()
            .put("name", name).put("size", 40)
            .put("browser_download_url", url ?: "https://github.com/GlassworksHQ/glassworks/releases/download/$tag/$name")))
    }

    /** It reads the generic app's tags (its releases are the same versions), under its own User-Agent id. */
    @Test fun thePlayBuildReadsTheGenericAppsTags() {
        val play = ReleaseLine.GENERIC_ANDROID_PLAY
        assertEquals("dev.glassworks.play", play.playId)
        assertEquals(AppVersion(1, 2, 3), play.tagVersion("generic-android-v1.2.3"))
        assertEquals("generic-android-v1.2.3", play.tag("1.2.3"))
        assertNull(play.tagVersion("v1.2.3"))
        assertEquals("glassworks-generic-android-play", play.id)
        assertNull("only the Play build waits for Play", ReleaseLine.GENERIC_ANDROID.playId)
        assertNull(ReleaseLine.GENERIC_ANDROID_LEGACY.playId)
        assertNull(ReleaseLine.AQARA_S1_PLUS.playId)
    }

    /** Offered once Play serves it, with no APK to download: Play installs it, on any ABI. */
    @Test fun thePlayBuildTakesAReleaseOncePlayServesIt() {
        val play = ReleaseLine.GENERIC_ANDROID_PLAY
        val waiting = Releases.newest(Releases.parseList(list(genericRelease("1.3.0"))), tablet, play)
        assertNull("not on Play yet: nothing to offer", waiting.offer)
        assertEquals("release generic-android-v1.3.0 is not on Google Play yet", waiting.problem)

        val o = Releases.offer(Releases.parse(onPlay(genericRelease("1.3.0")).toString()), listOf("x86_64"), play)
        assertEquals(AppVersion(1, 3, 0), o.version)
        assertNull(o.apk)
        assertNull(o.sha256)

        // 1.4.0 is out on GitHub, Play still serves 1.3.0: Play's is the offer.
        val both = Releases.newest(Releases.parseList(list(genericRelease("1.4.0"), onPlay(genericRelease("1.3.0")))), tablet, play)
        assertEquals(AppVersion(1, 3, 0), both.offer!!.version)
    }

    /** Another version's word, or one from outside the release's own downloads, is no word. */
    @Test fun thePlayBuildReadsOnlyThatReleasesOwnWord() {
        val play = ReleaseLine.GENERIC_ANDROID_PLAY
        val otherVersion = onPlay(genericRelease("1.4.0"), version = "1.3.0")
        assertNull(Releases.newest(Releases.parseList(list(otherVersion)), tablet, play).offer)
        val elsewhere = onPlay(genericRelease("1.3.0"), url = "https://example.com/google-play-1.3.0.txt")
        assertNull(Releases.newest(Releases.parseList(list(elsewhere)), tablet, play).offer)
    }

    /** Play has testing tracks of its own: a pre-release's word never reaches Stable, nor a draft's. */
    @Test fun thePlayBuildSkipsPreReleasesAndDrafts() {
        val play = ReleaseLine.GENERIC_ANDROID_PLAY
        val beta = onPlay(genericRelease("1.3.0")).put("prerelease", true)
        assertNull(Releases.newest(Releases.parseList(list(beta)), tablet, play).offer)
        val draft = onPlay(genericRelease("1.3.0")).put("draft", true)
        assertNull(Releases.newest(Releases.parseList(list(draft)), tablet, play).offer)
    }

    @Test fun prefixedTagIsInstallable() {
        val o = Releases.offer(Releases.parse(release("aqara-s1-plus-v1.3.0").toString()), S1, ReleaseLine.AQARA_S1_PLUS)
        assertEquals(AppVersion(1, 3, 0), o.version)
        assertEquals("https://github.com/GlassworksHQ/glassworks/releases/download/aqara-s1-plus-v1.3.0/s1-kiosk-1.3.0.apk", o.apk!!.url)
    }

    @Test fun picksThisAppsNewestReleaseAmongOthers() {
        // Newest first, as GitHub lists them: another frame and a library released after this app.
        val other = release("lululemon-mirror-v2.0.0", "2.0.0")
        val lib = release("libs/esphome-api/v1.1.0", "1.1.0")
        val pick = Releases.newest(Releases.parseList(list(other, lib, release("aqara-s1-plus-v1.4.0", "1.4.0"), release("v1.3.0"))), S1, ReleaseLine.AQARA_S1_PLUS)
        assertEquals(AppVersion(1, 4, 0), pick.offer!!.version)
        assertNull(pick.problem)
    }

    @Test fun oldPlainTagsStillCount() {
        val pick = Releases.newest(Releases.parseList(list(release("installer-files-3"), release("v1.3.0"))), S1, ReleaseLine.AQARA_S1_PLUS)
        assertEquals(AppVersion(1, 3, 0), pick.offer!!.version)
    }

    @Test fun aRefusedNewerReleaseStillOffersTheOlderOne() {
        val pick = Releases.newest(Releases.parseList(list(release("aqara-s1-plus-v1.4.0", "1.4.0", draft = true), release("v1.3.0"))), S1, ReleaseLine.AQARA_S1_PLUS)
        assertEquals(AppVersion(1, 3, 0), pick.offer!!.version)
        assertTrue(pick.problem!!.contains("draft"))
    }

    @Test fun noReleaseOfThisAppIsNotAProblem() {
        val pick = Releases.newest(Releases.parseList(list(release("lululemon-mirror-v2.0.0", "2.0.0"))), S1, ReleaseLine.AQARA_S1_PLUS)
        assertNull(pick.offer)
        assertNull(pick.problem)
        assertNull(Releases.newest(emptyList(), S1, ReleaseLine.AQARA_S1_PLUS).offer)
    }

    /** The fixture with an arm64-v8a APK and `.sha256` beside the S1's, as the release workflow publishes them. */
    private fun withArm64(json: String = latest): String = JSONObject(json).apply {
        val assets = getJSONArray("assets")
        for (i in 0 until assets.length()) {
            val a = JSONObject(assets.getJSONObject(i).toString())
            val name = a.getString("name").replace("s1-kiosk-", "s1-kiosk-arm64-v8a-")
            a.put("name", name).put("size", a.getLong("size") + 1)
                .put("browser_download_url", a.getString("browser_download_url").substringBeforeLast('/') + "/" + name)
            assets.put(a)
        }
    }.toString()

    @Test fun theS1AssetNameNeverChanges() {
        // Panels up to 0.4.3 look only for this name, and the web installer too.
        assertEquals("s1-kiosk-1.3.0.apk", ApkAbi.ARMEABI_V7A.apkName(AppVersion(1, 3, 0)))
        assertEquals("s1-kiosk-1.3.0.apk.sha256", ApkAbi.ARMEABI_V7A.shaName(AppVersion(1, 3, 0)))
        assertEquals("s1-kiosk-arm64-v8a-1.3.0.apk", ApkAbi.ARM64_V8A.apkName(AppVersion(1, 3, 0)))
    }

    @Test fun theS1TakesItsOwnApkWhenArm64IsThereToo() {
        val o = Releases.offer(Releases.parse(withArm64()), S1, ReleaseLine.AQARA_S1_PLUS)
        assertEquals("s1-kiosk-1.3.0.apk", o.apk!!.name)
        assertEquals("s1-kiosk-1.3.0.apk.sha256", o.sha256!!.name)
    }

    @Test fun anArm64DeviceTakesTheArm64Apk() {
        for (abis in listOf(listOf("arm64-v8a"), listOf("arm64-v8a", "armeabi-v7a", "armeabi"))) {
            val o = Releases.offer(Releases.parse(withArm64()), abis, ReleaseLine.AQARA_S1_PLUS)
            assertEquals("$abis", "s1-kiosk-arm64-v8a-1.3.0.apk", o.apk!!.name)
            assertEquals("https://github.com/GlassworksHQ/glassworks/releases/download/v1.3.0/s1-kiosk-arm64-v8a-1.3.0.apk", o.apk.url)
            assertEquals("s1-kiosk-arm64-v8a-1.3.0.apk.sha256", o.sha256!!.name)
            assertEquals(15L, o.apk.size)
        }
    }

    @Test fun anArm64DeviceThatRuns32BitFallsBackToTheS1Apk() {
        // Every release up to 0.4.3 has only the armeabi-v7a APK.
        val o = Releases.offer(Releases.parse(latest), listOf("arm64-v8a", "armeabi-v7a", "armeabi"), ReleaseLine.AQARA_S1_PLUS)
        assertEquals("s1-kiosk-1.3.0.apk", o.apk!!.name)
    }

    @Test fun anArm64OnlyDeviceRefusesAReleaseWithoutArm64() {
        val e = try { Releases.offer(Releases.parse(latest), listOf("arm64-v8a"), ReleaseLine.AQARA_S1_PLUS); null } catch (e: ReleaseFormatException) { e }
        assertTrue(e!!.message!!.contains("has no s1-kiosk-arm64-v8a-1.3.0.apk"))
        // newest() skips such releases for the next one that has the device's APK.
        val pick = Releases.newest(Releases.parseList(list(release("v1.3.0"), JSONObject(withArm64(release("v1.2.0", "1.2.0").toString())))), listOf("arm64-v8a"), ReleaseLine.AQARA_S1_PLUS)
        assertEquals(AppVersion(1, 2, 0), pick.offer!!.version)
        assertTrue(pick.problem!!.contains("arm64-v8a"))
    }

    @Test fun anAbiWithHalfItsPairIsSkippedForTheNextOne() {
        // arm64 APK uploaded, its .sha256 not (yet): a device that also runs 32-bit takes the complete S1 pair.
        val halfArm64 = JSONObject(withArm64()).apply {
            val assets = getJSONArray("assets")
            (0 until assets.length()).first { assets.getJSONObject(it).getString("name") == "s1-kiosk-arm64-v8a-1.3.0.apk.sha256" }
                .let { assets.remove(it) }
        }.toString()
        val o = Releases.offer(Releases.parse(halfArm64), listOf("arm64-v8a", "armeabi-v7a", "armeabi"), ReleaseLine.AQARA_S1_PLUS)
        assertEquals("s1-kiosk-1.3.0.apk", o.apk!!.name)
        assertEquals("s1-kiosk-1.3.0.apk.sha256", o.sha256!!.name)
        val e = try { Releases.offer(Releases.parse(halfArm64), listOf("arm64-v8a"), ReleaseLine.AQARA_S1_PLUS); null } catch (e: ReleaseFormatException) { e }
        assertTrue(e!!.message!!.contains("has no s1-kiosk-arm64-v8a-1.3.0.apk with s1-kiosk-arm64-v8a-1.3.0.apk.sha256"))
    }

    @Test fun aRepeatedDeviceAbiCountsOnce() {
        assertEquals(listOf(ApkAbi.ARM64_V8A, ApkAbi.ARMEABI_V7A), ApkAbi.among(listOf("arm64-v8a", "armeabi-v7a", "arm64-v8a", "armeabi", "armeabi-v7a")))
        val e = try { Releases.offer(Releases.parse(latest), listOf("arm64-v8a", "arm64-v8a"), ReleaseLine.AQARA_S1_PLUS); null } catch (e: ReleaseFormatException) { e }
        assertEquals("release v1.3.0 has no s1-kiosk-arm64-v8a-1.3.0.apk with s1-kiosk-arm64-v8a-1.3.0.apk.sha256", e!!.message)
    }

    @Test fun aReleaseWithOnlyTheSha256IsNotAPair() {
        val noApk = edited { getJSONArray("assets").remove(0) } // the fixture's s1-kiosk-1.3.0.apk
        assertEquals(listOf("s1-kiosk-1.3.0.apk.sha256"), Releases.parse(noApk).assets.map { it.name })
        val e = try { Releases.offer(Releases.parse(noApk), S1, ReleaseLine.AQARA_S1_PLUS); null } catch (e: ReleaseFormatException) { e }
        assertEquals("release v1.3.0 has no s1-kiosk-1.3.0.apk with s1-kiosk-1.3.0.apk.sha256", e!!.message)
    }

    @Test fun theRefusalNamesEveryPairTheDeviceCouldUse() {
        val e = try { Releases.offer(Releases.parse(edited { put("assets", JSONArray()) }), listOf("arm64-v8a", "armeabi-v7a", "armeabi"), ReleaseLine.AQARA_S1_PLUS); null }
            catch (e: ReleaseFormatException) { e }
        assertEquals(
            "release v1.3.0 has no s1-kiosk-arm64-v8a-1.3.0.apk with s1-kiosk-arm64-v8a-1.3.0.apk.sha256" +
                " or s1-kiosk-1.3.0.apk with s1-kiosk-1.3.0.apk.sha256",
            e!!.message,
        )
    }

    @Test fun aDeviceWithNoBuiltAbiGetsNoOffer() {
        val e = try { Releases.offer(Releases.parse(withArm64()), listOf("x86_64"), ReleaseLine.AQARA_S1_PLUS); null } catch (e: ReleaseFormatException) { e }
        assertTrue(e!!.message!!.contains("no APK is built for this device's ABIs (x86_64)"))
    }

    @Test fun malformedListIsRefused() {
        for (bad in listOf("", "{}", "[1]", "[{\"assets\": []}]")) {
            try { Releases.parseList(bad); fail("accepted '$bad'") } catch (_: ReleaseFormatException) {}
        }
    }

    // ---------------------------------------------------------------- update channel (#605)

    private fun beta(r: JSONObject) = r.put("prerelease", true)

    @Test fun stableIgnoresPrereleasesWithoutAProblem() {
        val list = Releases.parseList(list(beta(release("aqara-s1-plus-v1.4.0", "1.4.0")), release("v1.3.0")))
        val pick = Releases.newest(list, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.STABLE)
        assertEquals(AppVersion(1, 3, 0), pick.offer!!.version)
        assertFalse(pick.offer!!.prerelease)
        assertNull("a beta is no problem on Stable", pick.problem)
        assertEquals("the default is Stable", pick.offer, Releases.newest(list, S1, ReleaseLine.AQARA_S1_PLUS).offer)
    }

    @Test fun betaTakesTheHighestOfBoth() {
        val newerBeta = Releases.parseList(list(beta(release("aqara-s1-plus-v1.4.0", "1.4.0")), release("v1.3.0")))
        val b = Releases.newest(newerBeta, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.BETA).offer!!
        assertEquals(AppVersion(1, 4, 0), b.version)
        assertTrue(b.prerelease)
        // A stable newer than the last beta (the beta promoted, or a later stable): Beta takes the stable.
        val newerStable = Releases.parseList(list(release("aqara-s1-plus-v1.5.0", "1.5.0"), beta(release("aqara-s1-plus-v1.4.0", "1.4.0"))))
        val s = Releases.newest(newerStable, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.BETA).offer!!
        assertEquals(AppVersion(1, 5, 0), s.version)
        assertFalse(s.prerelease)
    }

    @Test fun aPromotedBetaIsTheSameOfferOnBothChannels() {
        // Promoting un-marks the pre-release on the same release: same tag, same APK.
        val promoted = Releases.parseList(list(release("aqara-s1-plus-v1.4.0", "1.4.0")))
        val stable = Releases.newest(promoted, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.STABLE).offer!!
        val beta = Releases.newest(promoted, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.BETA).offer!!
        assertEquals(stable, beta)
        assertEquals("s1-kiosk-1.4.0.apk", stable.apk!!.name)
    }

    @Test fun betaStillRefusesDraftsAndSemverPrereleaseTags() {
        val r = Releases.parse(beta(release("v1.4.0-rc.1", "1.4.0")).toString())
        try {
            Releases.offer(r, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.BETA); fail("expected a refusal")
        } catch (e: ReleaseFormatException) { assertTrue(e.message!!.contains("pre-release")) }
        val pick = Releases.newest(Releases.parseList(list(release("aqara-s1-plus-v1.5.0", "1.5.0", draft = true), release("v1.3.0"))), S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.BETA)
        assertEquals(AppVersion(1, 3, 0), pick.offer!!.version)
        assertTrue(pick.problem!!.contains("draft"))
    }

    @Test fun betaTakesASemverBetaAndThenItsRelease() {
        val beta1 = beta(release("aqara-s1-plus-v1.4.0-beta.1", "1.4.0-beta.1"))
        val beta2 = beta(release("aqara-s1-plus-v1.4.0-beta.2", "1.4.0-beta.2"))
        val betas = Releases.parseList(list(beta2, beta1, release("v1.3.0")))
        val b = Releases.newest(betas, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.BETA)
        assertNull(b.problem)
        assertEquals(AppVersion.parse("1.4.0-beta.2"), b.offer!!.version)
        assertTrue(b.offer!!.prerelease)
        assertEquals("s1-kiosk-1.4.0-beta.2.apk", b.offer!!.apk!!.name)
        assertEquals("s1-kiosk-1.4.0-beta.2.apk.sha256", b.offer!!.sha256!!.name)
        // 1.4.0 is released on its own: newer than every beta of it, on both channels.
        val released = Releases.parseList(list(release("aqara-s1-plus-v1.4.0", "1.4.0"), beta2, beta1, release("v1.3.0")))
        for (ch in UpdateChannel.entries) {
            val o = Releases.newest(released, S1, ReleaseLine.AQARA_S1_PLUS, ch).offer!!
            assertEquals(ch.name, AppVersion(1, 4, 0), o.version)
            assertFalse(ch.name, o.prerelease)
        }
    }

    @Test fun stableNeverTakesASemverBetaEvenUnmarked() {
        // Published without --prerelease by mistake: still a beta.
        val list = Releases.parseList(list(release("aqara-s1-plus-v1.4.0-beta.1", "1.4.0-beta.1"), release("v1.3.0")))
        val pick = Releases.newest(list, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.STABLE)
        assertEquals(AppVersion(1, 3, 0), pick.offer!!.version)
        assertNull(pick.problem)
        assertTrue(Releases.newest(list, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.BETA).offer!!.prerelease)
    }

    @Test fun aBetaWithoutAVersionCodeIsRefused() {
        val r = Releases.parse(beta(release("aqara-s1-plus-v1.4.1-beta.1", "1.4.1-beta.1")).toString())
        try {
            Releases.offer(r, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.BETA); fail("expected a refusal")
        } catch (e: ReleaseFormatException) { assertTrue(e.message, e.message!!.contains("other than X.Y.0-beta.N")) }
    }

    @Test fun betaReadsOnlyItsOwnLinesPrereleases() {
        // Every line on Beta: another line's beta, however high, is never offered.
        val all = Releases.parseList(list(
            beta(genericRelease("3.0.0")), beta(legacyRelease("2.5.0")), beta(release("aqara-s1-plus-v2.0.0", "2.0.0")),
            genericRelease("1.3.0"), legacyRelease("1.2.0"), release("v1.1.0", "1.1.0"),
        ))
        assertEquals(AppVersion(2, 0, 0), Releases.newest(all, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.BETA).offer!!.version)
        assertEquals(AppVersion(3, 0, 0), Releases.newest(all, tablet, ReleaseLine.GENERIC_ANDROID, UpdateChannel.BETA).offer!!.version)
        assertEquals(AppVersion(2, 5, 0), Releases.newest(all, tablet, ReleaseLine.GENERIC_ANDROID_LEGACY, UpdateChannel.BETA).offer!!.version)
        assertEquals(AppVersion(1, 1, 0), Releases.newest(all, S1, ReleaseLine.AQARA_S1_PLUS, UpdateChannel.STABLE).offer!!.version)
        assertEquals(AppVersion(1, 3, 0), Releases.newest(all, tablet, ReleaseLine.GENERIC_ANDROID, UpdateChannel.STABLE).offer!!.version)
        assertEquals(AppVersion(1, 2, 0), Releases.newest(all, tablet, ReleaseLine.GENERIC_ANDROID_LEGACY, UpdateChannel.STABLE).offer!!.version)
    }

    @Test fun aChannelReadsBackAsSaved() {
        assertEquals(UpdateChannel.BETA, UpdateChannel.of("beta"))
        assertEquals(UpdateChannel.STABLE, UpdateChannel.of("stable"))
        assertEquals("none saved: Stable", UpdateChannel.STABLE, UpdateChannel.of(null))
        assertEquals("unknown: Stable", UpdateChannel.STABLE, UpdateChannel.of("nightly"))
    }
}
