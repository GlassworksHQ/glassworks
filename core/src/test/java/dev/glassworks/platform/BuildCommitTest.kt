/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies `:glassworks-core` bakes a valid Git commit SHA resource into builds from a Git checkout. */
class BuildCommitTest {
    @Test fun `build-commit resource contains a valid hex git commit sha`() {
        assertTrue(
            "expected 7-40 hex chars from BuildCommit.sha, got '${BuildCommit.sha}'",
            Regex("^[0-9a-f]{7,40}$").matches(BuildCommit.sha),
        )
    }
}
