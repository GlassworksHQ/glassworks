/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies `:glassworks-core` packages the build commit resource and normalizes/omits commit strings cleanly. */
class BuildCommitTest {
    @Test fun `build-commit resource is packaged and matches the expected format`() {
        val stream = BuildCommit::class.java.getResourceAsStream(BuildCommit.RESOURCE)
        assertNotNull("expected ${BuildCommit.RESOURCE} to be packaged in :glassworks-core", stream)
        val raw = stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
        assertEquals(BuildCommit.parse(raw), BuildCommit.sha)
        assertTrue(
            "expected empty or 7-40 hex chars from BuildCommit.sha, got '${BuildCommit.sha}'",
            BuildCommit.sha.isEmpty() || Regex("^[0-9a-f]{7,40}$").matches(BuildCommit.sha),
        )
    }

    @Test fun `parse normalizes valid commits and returns empty for omitted or invalid values`() {
        assertEquals("0123456789abcdef", BuildCommit.parse("  0123456789ABCDEF\n"))
        assertEquals("", BuildCommit.parse(""))
        assertEquals("", BuildCommit.parse(null))
        assertEquals("", BuildCommit.parse("not-a-commit"))
        assertEquals("", BuildCommit.parse("123456"))
    }
}
