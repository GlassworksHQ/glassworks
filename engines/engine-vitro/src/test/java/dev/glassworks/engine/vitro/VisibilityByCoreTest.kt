/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.VisibilityCondition.By
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

/**
 * Who checks a condition and what it answers, as HA's frontend 20261125.5 (`translate.ts`, `split.ts`,
 * `validate-condition.ts`, `check_time.ts`) and core 2026.12.2 (`helpers/condition/conditions.py`) have it.
 */
class VisibilityByCoreTest {
    private val language = HaLocale.current
    private val zone = TimeZone.getDefault()

    @After fun restore() {
        TimeZone.setDefault(zone)
        HaLocale.reset()
        HaLocale.set(language, notify = false)
    }

    private val entities = listOf(
        EntityState("light.a", "on", mapOf("brightness" to 150, "effect" to "rainbow", "lit" to true)),
        EntityState("sensor.n", "5", emptyMap()),
        EntityState("sensor.word", "high", emptyMap()),
        EntityState("sensor.none", "unknown", emptyMap()),
        EntityState("sensor.limit", "3", emptyMap()),
        EntityState("input_select.mode", "on", emptyMap()),
    ).associateBy { it.entityId }

    /** [before202612]: as 2026.10's and 2026.11's pages show it, where any error from core hides the card. */
    private fun shows(json: String, by: By = By.CORE, before202612: Boolean = false) = VisibilityCondition.allHold(
        listOf(VisibilityCondition.parse(JSONObject(json), by = by)), 0L, entities::get, 1024f, 600f, "robin", by = by, anErrorHides = before202612,
    )

    /** The page shows it, core's answer is an error: hidden, and hidden under a `not` too. */
    private fun fails(json: String) {
        assertEquals(json, false, shows(json))
        assertEquals("not $json", false, shows("""{"condition": "not", "conditions": [$json]}"""))
    }

    private fun both(json: String, shown: Boolean) {
        assertEquals(json, shown, shows(json))
        assertEquals("not $json", !shown, shows("""{"condition": "not", "conditions": [$json]}"""))
    }

    @Test fun aMissingEntityHidesTheCardWhateverTheConditionSays() {
        fails("""{"condition": "state", "entity": "light.gone", "state": "off"}""")
        fails("""{"condition": "state", "entity": "light.gone", "state": "unknown"}""")
        fails("""{"condition": "state", "entity": "light.gone", "state_not": "off"}""")
        fails("""{"condition": "numeric_state", "entity": "sensor.gone", "above": 1}""")
        fails("""{"condition": "state", "entity_id": "light.gone", "attribute": "effect", "state": "x"}""")
        // A sibling that holds still shows it.
        assertEquals(true, shows("""{"condition": "or", "conditions": [{"entity": "light.gone", "state": "on"}, {"entity": "light.a", "state": "on"}]}"""))
        assertEquals(true, shows("""{"condition": "not", "conditions": [{"entity": "light.gone", "state": "on"}, {"entity": "light.a", "state": "off"}]}"""))
    }

    @Test fun thePageStillChecksWhatCoreWouldReadOtherwise() {
        // `hasLegacyOnlySemantics`: an attribute, and a value or a bound that names an entity.
        both("""{"condition": "state", "entity": "light.gone", "attribute": "effect", "state_not": "off"}""", true)
        both("""{"condition": "state", "entity": "light.gone", "state_not": "sensor.word"}""", true)
        both("""{"condition": "state", "entity": "light.a", "state": "input_select.mode"}""", true)
        both("""{"condition": "numeric_state", "entity": "sensor.gone", "above": "sensor.limit"}""", false)
        both("""{"condition": "numeric_state", "entity": "sensor.n", "above": "sensor.limit"}""", true)
        both("""{"condition": "numeric_state", "entity": "sensor.n", "above": "sensor.word"}""", true)
    }

    /** `"attribute" in state && state.attribute !== undefined`: one that names nothing is the page's too, which reads the state. */
    @Test fun anEmptyAttributeLeavesTheConditionToThePage() {
        for (attribute in listOf("\"\"", "null")) {
            both("""{"entity": "light.a", "attribute": $attribute, "state": "on"}""", true)
            both("""{"entity": "light.gone", "attribute": $attribute, "state_not": "on"}""", true)
            both("""{"entity": "light.gone", "attribute": $attribute, "state": "unknown"}""", true)
        }
        // Core's own form, and every `numeric_state`: nothing has an attribute with no name.
        both("""{"condition": "state", "entity_id": "light.a", "attribute": "", "state": "on"}""", false)
        both("""{"condition": "numeric_state", "entity": "sensor.n", "attribute": "", "above": 1}""", false)
    }

    @Test fun anEntityFiltersRowsAreThePagesOwn() {
        assertEquals(true, shows("""{"condition": "state", "entity": "light.gone", "state_not": "off"}""", By.PAGE))
        assertEquals(false, shows("""{"condition": "state", "entity": "sensor.n", "state": 5}""", By.PAGE))
        assertEquals(true, shows("""{"condition": "state", "entity": "sensor.n", "state_not": 5}""", By.PAGE))
    }

    @Test fun aValueThatIsNotTextNeverMatches() {
        both("""{"condition": "state", "entity": "sensor.n", "state": "5"}""", true)
        // Core's schema takes text alone: an error.
        fails("""{"condition": "state", "entity": "sensor.n", "state": 5}""")
        fails("""{"condition": "state", "entity": "light.a", "state": true}""")
        fails("""{"condition": "state", "entity": "sensor.n", "state_not": [4, "6"]}""")
        // The page compares an attribute's text strictly.
        both("""{"condition": "state", "entity": "light.a", "attribute": "brightness", "state": "150"}""", true)
        both("""{"condition": "state", "entity": "light.a", "attribute": "brightness", "state": 150}""", false)
        both("""{"condition": "state", "entity": "light.a", "attribute": "lit", "state_not": true}""", true)
        // Core compares the attribute itself, in its own form.
        both("""{"condition": "state", "entity_id": "light.a", "attribute": "brightness", "state": 150}""", true)
        both("""{"condition": "state", "entity_id": "light.a", "attribute": "brightness", "state": "150"}""", false)
        both("""{"condition": "state", "entity_id": "light.a", "attribute": "lit", "state": true}""", true)
        both("""{"condition": "state", "entity_id": "light.a", "attribute": "nope", "state": "unknown"}""", false)
        fails("""{"condition": "state", "entity_id": "light.a", "state_not": "off"}""")
    }

    @Test fun aStateThatIsNoNumberFailsANumericCondition() {
        both("""{"condition": "numeric_state", "entity": "sensor.n", "above": 4, "below": 6}""", true)
        both("""{"condition": "numeric_state", "entity": "sensor.n", "above": 5}""", false)
        fails("""{"condition": "numeric_state", "entity": "sensor.word", "above": 4}""")
        both("""{"condition": "numeric_state", "entity": "sensor.none", "above": 4}""", false)
        both("""{"condition": "numeric_state", "entity": "light.a", "attribute": "brightness", "above": 100}""", true)
        both("""{"condition": "numeric_state", "entity": "light.a", "attribute": "nope", "above": 100}""", false)
        // A bound that says nothing: `translate.ts` asks whether it's a number.
        both("""{"condition": "numeric_state", "entity": "sensor.n", "above": "junk"}""", true)
        both("""{"condition": "numeric_state", "entity": "sensor.word", "above": "junk"}""", false)
    }

    @Test fun aScreenConditionReadsListsTheHeightAndTheOrientation() {
        fun at(query: String, w: Int, h: Int) = VisibilityCondition.evaluateMediaQuery(query, w.toFloat(), h.toFloat())
        val phoneAndDesktop = "(min-width: 0px) and (max-width: 767px), (min-width: 1024px) and (max-width: 1279px)"
        assertEquals(listOf(true, false, true, false), listOf(480, 800, 1024, 1280).map { at(phoneAndDesktop, it, 600) })
        assertEquals(true, at("(orientation: landscape)", 960, 480))
        assertEquals(false, at("(orientation: landscape)", 480, 960))
        assertEquals("a square is portrait", true, at("(orientation: portrait)", 480, 480))
        assertEquals(true, at("SCREEN and (min-height: 480px) and (Orientation: portrait)", 480, 480))
        assertEquals(false, at("(max-height: 479.5px)", 480, 480))
        for (unread in listOf("(prefers-contrast: more)", "(pointer: coarse)", "(min-width: 100px), print", "not all and (min-width: 1px)", "(400px < width > 200px)", "(min-width: 600)", "(min-width: 1px),", "screen")) {
            assertEquals(unread, null, at(unread, 480, 480))
            assertEquals("not $unread", false, shows("""{"condition": "not", "conditions": [{"condition": "screen", "media_query": "$unread"}]}"""))
        }
        assertEquals(true, at("(width >= 480px)", 480, 480))
        assertEquals(false, at("(width > 480px)", 480, 480))
        assertEquals(true, at("(400px <= width <= 800px)", 480, 480))
        assertEquals(true, at("(800px >= width > 400px)", 480, 480))
        assertEquals("em is 16px initial font size", true, at("(min-width: 30em)", 480, 480))
        assertEquals(false, at("(min-width: 31rem)", 480, 480))
        assertEquals(true, at("only screen and (width > 0)", 480, 480))
        assertEquals(true, VisibilityCondition.evaluateMediaQuery("(hover: none)", 480f, 480f, canHover = false))
        assertEquals(false, VisibilityCondition.evaluateMediaQuery("(hover: hover)", 480f, 480f, canHover = false))
        assertEquals(true, VisibilityCondition.evaluateMediaQuery("(hover)", 480f, 480f, canHover = true))
        assertEquals(true, VisibilityCondition.evaluateMediaQuery("(prefers-color-scheme: dark)", 480f, 480f, prefersDark = true))
        assertEquals(false, VisibilityCondition.evaluateMediaQuery("(prefers-color-scheme: light)", 480f, 480f, prefersDark = true))
        both("""{"condition": "screen", "media_query": ""}""", false)
    }

    @Test fun aTimeConditionReadsTheZoneOfTheProfile() {
        // Thursday 23:30 in Tokyo is Thursday 15:30 in Berlin, and Friday 00:30 there an hour later.
        val at = Instant.parse("2026-12-24T14:30:00Z").toEpochMilli()
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
        HaLocale.reset()
        HaLocale.applyConfig(JSONObject().put("time_zone", "Asia/Tokyo"))
        fun holds(json: String, ms: Long) = VisibilityCondition.allHold(listOf(VisibilityCondition.parse(JSONObject(json))), ms, entities::get, 1024f, 600f, null)
        val evening = """{"condition": "time", "after": "23:00", "before": "23:45"}"""
        val friday = """{"condition": "time", "weekdays": ["fri"]}"""
        val bound = listOf(VisibilityCondition.parse(JSONObject(evening)))
        HaLocale.set(FrontendLocale(timeZone = "server"), notify = false)
        assertEquals(true, holds(evening, at))
        assertEquals(listOf(false, true), listOf(at, at + 3_600_000).map { holds(friday, it) })
        assertEquals("15 min to its end", 900_000L + 250, VisibilityCondition.msUntilNextTimeBound(bound, at))
        HaLocale.set(FrontendLocale(timeZone = "local"), notify = false)
        assertEquals(false, holds(evening, at))
        assertEquals(false, holds(friday, at + 3_600_000))
        assertEquals(27_000_000L + 250, VisibilityCondition.msUntilNextTimeBound(bound, at))
    }

    private val on = """{"entity": "light.a", "state": "on"}"""
    private val off = """{"entity": "light.a", "state": "off"}"""
    private val gone = """{"entity": "light.gone", "state": "on"}"""
    private val unquoted = """{"entity": "sensor.n", "state": 5}"""
    private val me = """{"condition": "user", "users": ["robin"]}"""
    private fun group(name: String, vararg conditions: String) = """{"condition": "$name", "conditions": [${conditions.joinToString()}]}"""

    /** `splitConditionTree`: what core checks of a group is one subscription, and its schema refuses all of it for one value. */
    @Test fun aValueWithoutQuotesFailsAllThatGoesToCoreWithIt() {
        assertEquals("the lamp is on, and it still hides", false, shows(group("or", unquoted, on)))
        assertEquals(false, shows(group("not", unquoted, off)))
        assertEquals("deeper down too", false, shows(group("or", on, group("and", on, unquoted))))
        // A group core checks only part of splits: the page's part can still show it, from 2026.12.
        assertEquals(true, shows(group("or", me, unquoted, off)))
        assertEquals(true, shows(group("not", unquoted, group("not", me))))
        // A null is no text either (`state:` with nothing after it), alone, in a list or beside a `state_not` that holds.
        for (empty in listOf(
            """{"entity": "light.a", "state": null}""", """{"entity": "light.a", "state_not": null}""", """{"entity": "light.a", "state": [null, "on"]}""",
            """{"entity": "light.a", "state": null, "state_not": "off"}""", """{"entity_id": "light.a", "state": null}""",
            """{"entity_id": "light.a", "state": "on", "state_not": "off"}""", """{"condition": "state", "entity_id": "light.a", "attribute": null, "state": "on"}""",
            """{"condition": "numeric_state", "entity": "sensor.n", "attribute": null, "above": 1}""",
        )) {
            fails(empty)
            assertEquals("$empty beside one that holds", false, shows(group("or", empty, on)))
        }
        // The page skips it: Bubble Card, and an entity-filter's rows.
        for (by in listOf(By.BUBBLE, By.PAGE)) for (json in listOf("""{"entity": "light.a", "state": [null, "on"]}""", """{"entity": "light.a", "state": null, "state_not": "off"}"""))
            assertEquals("$by $json", true, shows(json, by))
        // A missing entity isn't the schema's: core still lets a sibling settle its group.
        assertEquals(true, shows(group("or", gone, on)))
        assertEquals(true, shows(group("not", gone, off)))
    }

    /** `condition-evaluator-controller.ts`: an error hid the card in 2026.10 and 2026.11, even one that didn't matter. */
    @Test fun beforeHomeAssistant202612AnErrorHidesTheCardWhateverElseHolds() {
        for ((json, now) in listOf(group("or", me, gone) to true, group("or", me, unquoted) to true, group("or", gone, off) to false, group("not", gone, group("not", me)) to true)) {
            assertEquals(json, now, shows(json))
            assertEquals("$json before", false, shows(json, before202612 = true))
        }
        // Core itself settles this one, so there's no error in any release.
        for (json in listOf(group("or", gone, on), group("not", gone, off), on)) assertEquals("$json before", true, shows(json, before202612 = true))
    }

    /** `if (!condition.conditions) return true`; core gets an empty list for a null (`logicalChildren`), so only `and` holds. */
    @Test fun aGroupWithoutConditionsHolds() {
        for (name in listOf("and", "or", "not")) for (by in By.values()) {
            assertEquals("$name $by", true, shows("""{"condition": "$name"}""", by))
            assertEquals("$name $by, null", by != By.CORE || name == "and", shows("""{"condition": "$name", "conditions": null}""", by))
        }
        assertEquals("an empty one of any", false, shows(group("or")))
    }

    /** Bubble Card 3.4.3's `validate-condition.js`, for its sub-buttons. */
    @Test fun aBubbleCardChecksItsConditionsItsOwnWay() {
        fun bubble(json: String) = shows(json, By.BUBBLE)
        assertEquals("a missing entity is unavailable", true, bubble("""{"entity": "light.gone", "state": "unavailable"}"""))
        assertEquals(false, bubble("""{"entity": "light.gone", "state_not": "unavailable"}"""))
        assertEquals(false, bubble("""{"entity": "light.gone", "state": "unknown"}"""))
        assertEquals("its attribute too", true, bubble("""{"entity": "light.gone", "attribute": "effect", "state": "unavailable"}"""))
        assertEquals("`not` needs all of them false", false, bubble(group("not", on, off)))
        assertEquals(true, bubble(group("not", off, off)))
        assertEquals("HA's needs one", true, shows(group("not", on, off)))
        assertEquals("a state is text", false, bubble(unquoted))
        assertEquals(true, bubble("""{"entity": "sensor.n", "state": "5"}"""))
        for (value in listOf("150", "\"150\"")) assertEquals(value, true, bubble("""{"entity": "light.a", "attribute": "brightness", "state": $value}"""))
        for (value in listOf("1", "0", "\"1\"")) assertEquals("true is no $value", false, bubble("""{"entity": "light.a", "attribute": "lit", "state": $value}"""))
        for (value in listOf("true", "\"true\"")) assertEquals(value, true, bubble("""{"entity": "light.a", "attribute": "lit", "state": $value}"""))
        assertEquals("one it doesn't have matches nothing", false, bubble("""{"entity": "light.a", "attribute": "nope", "state": "unknown"}"""))
        assertEquals("another entity's state", true, bubble("""{"entity": "light.a", "state": "input_select.mode"}"""))
        assertEquals("Bubble Card lays out no columns", true, VisibilityCondition.ViewColumns(3.0, null).evaluate(entities::get, viewColumns = 1, by = By.BUBBLE))
    }
}
