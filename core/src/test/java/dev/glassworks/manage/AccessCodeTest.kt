/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AccessCodeTest {
    private fun file(): File = File(Files.createTempDirectory("access").toFile(), "manage/access-code")

    @Test
    fun aNewCodeIsSixDigitsAndStaysTheSame() {
        val f = file()
        val code = AccessCode(f).current()
        assertEquals(6, code.length)
        assertTrue(code.all { it in '0'..'9' })
        assertEquals(code, AccessCode(f).current())
    }

    @Test
    fun theRightCodePassesWithOrWithoutASpace() {
        val a = AccessCode(file())
        val code = a.current()
        assertTrue(a.check(code) is AccessCode.Check.Ok)
        assertTrue(a.check(code.substring(0, 3) + " " + code.substring(3)) is AccessCode.Check.Ok)
    }

    @Test
    fun wrongCodesCountDownThenLockUntilTheWindowPasses() {
        var now = 1_000L
        val a = AccessCode(file(), clock = { now })
        val code = a.current()
        val wrong = if (code == "000000") "111111" else "000000"
        for (i in 1..9) assertEquals(10 - i, (a.check(wrong) as AccessCode.Check.Wrong).triesLeft)
        assertTrue(a.check(wrong) is AccessCode.Check.Locked)
        assertTrue(a.check(code) is AccessCode.Check.Locked)
        now += 15 * 60_000L + 1
        assertTrue(a.check(code) is AccessCode.Check.Ok)
    }

    @Test
    fun aNewCodeReplacesTheOldOne() {
        val f = file()
        val a = AccessCode(f)
        val old = a.current()
        var fresh = a.regenerate()
        while (fresh == old) fresh = a.regenerate()
        assertNotEquals(old, fresh)
        assertTrue(a.check(old) is AccessCode.Check.Wrong)
        assertEquals(fresh, AccessCode(f).current())
    }
}
