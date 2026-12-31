/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Every test class that stores a sign-in in HaAuth takes it away again ([NoSignInLeft]), or a later class fails on it. */
class NoSignInLeftTest {
    @Test fun everyTestThatSignsInCleansUp() {
        val signsIn = File(RepoFiles.root, "engines/engine-vitro/src/test/java").walkTopDown()
            .filter { it.extension == "kt" && it.nameWithoutExtension != "NoSignInLeftTest" }
            .map { it.nameWithoutExtension to it.readText() }
            .filter { (_, text) -> "HaAuth.init(" in text || "HaAuth.signInStored(" in text }.toList()
        assertEquals("the search still finds them", true, signsIn.any { it.first == "MainActivitySignInTest" })
        assertEquals("add @get:Rule val noSignInLeft = NoSignInLeft() to", emptyList<String>(),
            signsIn.filterNot { "= NoSignInLeft()" in it.second }.map { it.first })
    }
}
