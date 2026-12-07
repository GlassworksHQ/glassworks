/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.IslandCardSizes
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The island card answers kept in memory are keyed by the whole card config, and a card whose config changes on
 * every edit (or a dashboard of generated cards) brings a new key each time: they're capped as the stored ones are,
 * the least recently used going first, so a long-running panel doesn't grow them for good. Pure JVM.
 */
class IslandCardSizesBoundTest {
    private val cap = 512

    @Before fun clean() = IslandCardSizes.clear()

    @After fun cleanUp() = IslandCardSizes.clear()

    private fun custom(i: Int) = JSONObject().put("type", "custom:acme-card").put("n", i)

    private fun builtIn(i: Int) = JSONObject().put("type", "entities").put("n", i)

    @Suppress("UNCHECKED_CAST")
    private fun held(name: String): Int {
        val v = IslandCardSizes::class.java.getDeclaredField(name).apply { isAccessible = true }.get(IslandCardSizes)
        return when (v) {
            is Map<*, *> -> v.size
            is Collection<*> -> v.size
            else -> (v.javaClass.getDeclaredMethod("size").apply { isAccessible = true }.invoke(v) as Int)
        }
    }

    @Test fun answersPastTheCapEvictTheOldest() {
        for (i in 0 until cap + 100) IslandCardSizes.record(custom(i), 2.0)
        assertTrue("${held("sizes")} answers held", held("sizes") <= cap)
        assertNull("the oldest answer went first", IslandCardSizes.size(custom(0)))
        assertEquals(2.0, IslandCardSizes.size(custom(cap + 99))!!, 0.0)
        // A built-in card's answer (the same map) is capped with them.
        for (i in 0 until cap + 100) IslandCardSizes.record(builtIn(i), 3.0)
        assertTrue(held("sizes") <= cap)
        assertNull(IslandCardSizes.size(builtIn(0)))
        assertEquals(3.0, IslandCardSizes.size(builtIn(cap + 99))!!, 0.0)
    }

    @Test fun aRecentlyReadAnswerOutlivesOlderOnes() {
        for (i in 0 until cap) IslandCardSizes.record(custom(i), 2.0)
        // Read again (a layout uses it): it's the most recent, so newer answers push the others out first.
        assertNotNull(IslandCardSizes.size(custom(0)))
        for (i in cap until cap + 10) IslandCardSizes.record(custom(i), 2.0)
        assertNotNull("a card still on screen kept its answer", IslandCardSizes.size(custom(0)))
        assertNull(IslandCardSizes.size(custom(1)))
    }

    @Test fun cardsReadAsUnknownAreCapped() {
        // No answer and nothing stored: each read marks the card unknown until its island answers.
        for (i in 0 until cap + 100) assertNull(IslandCardSizes.size(custom(i)))
        assertTrue("${held("unknown")} unknown cards held", held("unknown") <= cap)
    }

    @Test fun gridAnswersPastTheCapEvictTheOldest() {
        val options = JSONObject().put("columns", 6).put("rows", 2)
        for (i in 0 until cap + 100) IslandCardSizes.recordGrid(custom(i), options)
        assertTrue("${held("gridAnswers")} grid answers held", held("gridAnswers") <= cap)
        assertNull("the oldest grid answer went first", IslandCardSizes.gridOptions(custom(0)))
        assertEquals(6, IslandCardSizes.gridOptions(custom(cap + 99))!!.getInt("columns"))
    }
}
