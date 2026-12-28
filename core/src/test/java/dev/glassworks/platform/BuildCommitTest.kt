/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import org.junit.Assert.assertEquals
import org.junit.Test

/** Verifies [BuildCommit] asset naming and commit SHA normalization. */
class BuildCommitTest {
    @Test fun `parse normalizes valid commits and returns empty for omitted or invalid values`() {
        assertEquals("glassworks-build-commit.txt", BuildCommit.ASSET)
        assertEquals("0123456789abcdef", BuildCommit.parse("  0123456789ABCDEF\n"))
        assertEquals("", BuildCommit.parse(""))
        assertEquals("", BuildCommit.parse(null))
        assertEquals("", BuildCommit.parse("not-a-commit"))
        assertEquals("", BuildCommit.parse("123456"))
    }
}
