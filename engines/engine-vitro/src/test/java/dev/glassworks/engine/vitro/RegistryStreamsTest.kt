/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.RegistryStreams
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RegistryStreamsTest {
    private var version: String? = "2027.1.0b0"
    private val requests = mutableListOf<() -> JSONObject>()
    private val events = mutableListOf<(JSONObject, Boolean) -> Unit>()
    private lateinit var refuse: (JSONObject?) -> Unit
    private var stopped = 0
    private var legacy = 0
    private var epoch = 1L
    private var reads = 0
    private val session = testSession(
        EntityStore(), haConfig = { JSONObject().put("version", version) },
        haConnectionEpoch = { epoch },
        callWs = { msg, done ->
            assertEquals("config/entity_registry/get", msg.getString("type"))
            reads++
            done(false, null, JSONObject().put("code", "timeout"))
        },
        subscribeWsFresh = { message, event, error ->
            requests += message
            events += event
            refuse = error
            ({ stopped++ })
        },
    )
    private val streams = RegistryStreams(session) { it?.optString("name") }
    private val heard = mutableListOf<Map<String, String?>>()
    private val ids = listOf("calendar.b", "calendar.a")

    private fun watch(keys: List<String> = ids) = streams.watch(keys, { heard += it }) {
        legacy++
        ({ legacy-- })
    }

    private fun send(json: String, first: Boolean = false) {
        events.first()(JSONObject(json), first)
        idleMainLooper()
    }

    @Test fun shareSnapshotsAndPatchesUntilTheLastWatcherLeaves() {
        val one = watch()
        val request = requests.single()()
        assertEquals("config/entity_registry/subscribe_entries", request.getString("type"))
        assertEquals("""["calendar.a","calendar.b"]""", request.getJSONArray("entity_ids").toString())
        send("""{"calendar.a":{"name":"A"},"calendar.b":null}""", first = true)
        val two = watch(ids.reversed() + "calendar.a")
        assertEquals(1, requests.size)
        assertEquals(2, heard.size)
        assertEquals(heard.first(), heard.last())
        send("""{"calendar.b":{"name":"B"}}""")
        assertEquals(mapOf("calendar.a" to "A", "calendar.b" to "B"), heard.last())
        one()
        assertEquals(0, stopped)
        // The client's held subscription builds the command again and marks the first event on each connection.
        assertEquals(request.toString(), requests.single()().toString())
        send("""{"calendar.a":null,"calendar.b":{"name":"C"}}""", first = true)
        assertEquals(mapOf("calendar.a" to null, "calendar.b" to "C"), heard.last())
        two()
        assertEquals(1, stopped)
        val three = watch()
        assertEquals(2, requests.size)
        send("""{"calendar.b":null}""")
        assertEquals(5, heard.size)
        three()
    }

    @Test fun aRefusalOrPartialSnapshotFallsBackWithoutClearingThePreviousAnswer() {
        val first = watch()
        send("""{"calendar.a":null,"calendar.b":{"name":"B"}}""", first = true)
        send("""{"calendar.a":null}""", first = true)
        assertEquals(1, legacy)
        assertEquals("B", heard.single()["calendar.b"])
        first()
        val second = watch()
        refuse(JSONObject().put("code", "unknown_command"))
        idleMainLooper()
        assertEquals(1, legacy)
        assertEquals(1, heard.size)
        second()
        assertEquals(0, legacy)
    }

    @Test fun aSecondCardCannotConfirmAnAlarmSettingFromThePreviousConnection() {
        val alarm = session.entityRegistryEntries.alarmDefaults
        val key = listOf("alarm_control_panel.home")
        val one = alarm.watch(key, {}) { error("unexpected fallback") }
        send("""{"alarm_control_panel.home":{"options":{"alarm_control_panel":{"default_code":"fixture"}}}}""", first = true)
        epoch++
        val answers = mutableListOf<Boolean>()
        val two = alarm.watch(key, { answers += it.getValue(key.single()) }) { error("unexpected fallback") }
        assertTrue(answers.isEmpty())
        send("""{"alarm_control_panel.home":null}""", first = true)
        assertEquals(listOf(false), answers)
        one()
        two()
    }

    @Test fun decemberStillAnswersOnceOnFailureWithoutRetriesOrADelayedDefault() {
        version = "2026.12.4"
        val answers = mutableListOf<JSONObject?>()
        val stop = session.entityRegistryEntries.watch("light.hall") { answers += it }
        idleMainLooper(60, TimeUnit.SECONDS)
        assertEquals(1, reads)
        assertEquals(listOf(null), answers)
        stop()
    }

    @Test fun aPartialSnapshotRetriesTheSharedReadTwiceAndStops() {
        var answers = 0
        val one = session.entityRegistryEntries.watch("light.hall") { answers++ }
        val two = session.entityRegistryEntries.watch("light.hall") { answers++ }
        send("{}", first = true)
        assertEquals(1, reads)
        one()
        idleMainLooper(60, TimeUnit.SECONDS)
        assertEquals(3, reads)
        assertEquals(1, answers)
        two()
    }

    @Test fun leavingCancelsTheRetryAndTheDeadline() {
        val stop = session.entityRegistryEntries.watch("light.hall") { error("already gone") }
        send("{}", first = true)
        stop()
        idleMainLooper(60, TimeUnit.SECONDS)
        assertEquals(1, reads)
    }

    @Test fun featuresOfOneEntityShareItsStreamWhileOthersHaveTheirOwn() {
        val names = mutableListOf<String?>()
        fun watchOne(id: String) = session.entityRegistryEntries.watch(id) { names += it?.optString("name") }
        val one = watchOne("cover.shade")
        val two = watchOne("cover.shade")
        val light = watchOne("light.hall")
        assertEquals(2, requests.size)
        send("""{"cover.shade":{"name":"Shade"}}""", first = true)
        assertEquals(listOf("Shade", "Shade"), names)
        one()
        send("""{"cover.shade":null}""")
        assertEquals(listOf("Shade", "Shade", null), names)
        assertEquals(0, stopped)
        two()
        light()
        assertEquals(2, stopped)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun presetsArriveWithoutMovingTheNextCard() {
        for (density in FirstReadPage.DENSITIES) {
            val page = FirstReadPage(version, """{"type":"tile","entity":"timer.tea","features":[{"type":"timer-presets"}]}""",
                density = density, states = listOf(EntityState("timer.tea", "idle", mapOf("friendly_name" to "Tea timer"))))
            fun below(): Int {
                val tile = page.all().filterIsInstance<TileCardView>().single { it.config.entity == "light.below" }
                return IntArray(2).also(tile::getLocationInWindow)[1]
            }
            fun picture(name: String) {
                val dir = System.getProperty("vitro.mockupDir") ?: return
                if (density != 1f) return
                val image = Bitmap.createBitmap(page.picture(), 0, 0, 480, 240)
                File(dir, "timer-$name.png").apply { parentFile?.mkdirs() }.outputStream().use {
                    image.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            try {
                page.idle(600)
                val top = below()
                picture("waiting")
                page.subscriptions("config/entity_registry/subscribe_entries").single().event(
                    JSONObject("""{"timer.tea":{"options":{"timer":{"presets":[60,180,300]}}}}"""),
                )
                page.idle()
                assertEquals("density $density", top, below())
                picture("loaded")
            } finally {
                page.close()
            }
        }
    }

    @Test fun onlyAReportedJanuaryServerGetsTheCommand() {
        for (release in listOf(null, "2026.10.4", "2026.11.3", "2026.12.4")) {
            version = release
            val stop = watch()
            assertEquals(1, legacy)
            stop()
        }
        assertTrue(requests.isEmpty())
    }
}
