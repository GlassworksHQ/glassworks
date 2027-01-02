/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifyRequestTest {
    private val ha = "http://homeassistant.local:8123"

    private fun post(message: String = "Someone is at the door", title: String = "Doorbell", data: String = "") =
        (NotifyRequest.parse(message, title, data, ha) as NotifyCommand.Post).notification

    private fun refused(data: String, message: String = "m", base: String? = ha): String =
        assertThrows(IllegalArgumentException::class.java) { NotifyRequest.parse(message, "t", data, base, wallMs = wall) }.message!!

    @Test
    fun aPlainNotification() {
        val n = post(data = "")
        assertEquals("Doorbell", n.title)
        assertEquals("Someone is at the door", n.message)
        assertEquals(Priority.NORMAL, n.priority)
        assertEquals(Sound.CHIME, n.sound)
        assertNull(n.tag); assertNull(n.image); assertNull(n.url); assertNull(n.timeoutS)
        assertTrue(n.actions.isEmpty())
        assertFalse(n.sticky)
        assertEquals(n, post(data = "{}"))
        assertEquals(n, post(data = "  "))
    }

    @Test
    fun theDoorbellRecipe() {
        val n = post(data = """
            {"tag": "doorbell", "priority": "high", "sound": "doorbell", "url": "/dashboard-door/0", "timeout": 90,
             "image": "/api/camera_proxy/camera.porch",
             "actions": [{"action": "open_gate", "title": "Open the gate"}, {"action": "snooze", "title": "Snooze", "uri": "/lovelace/1"}],
             "sticky": true, "channel": "doorbell", "color": "#ff0000", "ttl": 0}
        """)
        assertEquals("doorbell", n.tag)
        assertEquals(Priority.HIGH, n.priority)
        assertEquals(Sound.DOORBELL, n.sound)
        assertEquals("$ha/dashboard-door/0", n.url)
        assertEquals("$ha/api/camera_proxy/camera.porch", n.image)
        assertEquals(90, n.timeoutS)
        assertEquals(
            listOf(NotificationAction("open_gate", "Open the gate"), NotificationAction("snooze", "Snooze", "$ha/lovelace/1")),
            n.actions,
        )
        assertTrue(n.sticky)
    }

    @Test
    fun clearNotificationByTag() {
        assertEquals("doorbell", (NotifyRequest.parse("clear_notification", "", """{"tag":"doorbell"}""", ha) as NotifyCommand.Clear).tag)
        assertTrue(refused("{}", message = "clear_notification").contains("tag"))
    }

    @Test
    fun companionPriorities() {
        assertEquals(Priority.HIGH, post(data = """{"priority":"high"}""").priority)
        assertEquals(Priority.NORMAL, post(data = """{"priority":"normal"}""").priority)
        assertEquals(Priority.LOW, post(data = """{"push":{"interruption-level":"passive"}}""").priority)
        assertEquals(Priority.HIGH, post(data = """{"push":{"interruption-level":"time-sensitive"}}""").priority)
        assertEquals(Priority.CRITICAL, post(data = """{"push":{"interruption-level":"critical"}}""").priority)
        // priority wins over the iOS key
        assertEquals(Priority.LOW, post(data = """{"priority":"low","push":{"interruption-level":"critical"}}""").priority)
        assertTrue(refused("""{"priority":"urgent"}""").contains("urgent"))
    }

    @Test
    fun soundFollowsPriorityUnlessNamed() {
        assertEquals(Sound.NONE, post(data = """{"priority":"low"}""").sound)
        assertEquals(Sound.CHIME, post(data = """{"priority":"high"}""").sound)
        assertEquals(Sound.ALERT, post(data = """{"priority":"critical"}""").sound)
        assertEquals(Sound.NONE, post(data = """{"priority":"critical","sound":"none"}""").sound)
        assertTrue(refused("""{"sound":"klaxon"}""").contains("chime"))
    }

    @Test
    fun aCameraEntityBecomesItsProxy() {
        assertEquals("$ha/api/camera_proxy/camera.porch", post(data = """{"entity_id":"camera.porch"}""").image)
        assertEquals("$ha/local/a.jpg", post(data = """{"image":"/local/a.jpg","entity_id":"camera.porch"}""").image)
        assertTrue(refused("""{"entity_id":"light.porch"}""").contains("camera"))
    }

    @Test
    fun linksOffHomeAssistantAreRefused() {
        for (key in listOf("url", "image")) {
            assertTrue(refused("""{"$key":"https://example.com/x"}""").contains("path on this panel's Home Assistant"))
            refused("""{"$key":"//example.com/x"}""")
            refused("""{"$key":"http://homeassistant.local:8123@example.com/"}""")
            refused("""{"$key":"javascript:alert(1)"}""")
        }
        refused("""{"actions":[{"action":"a","title":"A","uri":"https://example.com"}]}""")
        // Without a known Home Assistant, no link is accepted at all.
        assertTrue(refused("""{"url":"/lovelace/0"}""", base = null).contains("address"))
        // A plain notification still works then.
        assertEquals("m", (NotifyRequest.parse("m", "", "", null) as NotifyCommand.Post).notification.message)
    }

    @Test
    fun actionsAreCheckedAndCapped() {
        val four = (1..4).joinToString(",") { """{"action":"a$it","title":"A$it"}""" }
        assertTrue(refused("""{"actions":[$four]}""").contains("at most 3"))
        refused("""{"actions":[{"action":"a"}]}""")
        refused("""{"actions":[{"title":"A"}]}""")
        refused("""{"actions":[{"action":"a","title":"A"},{"action":"a","title":"B"}]}""")
        refused("""{"actions":[{"action":"REPLY","title":"Reply"}]}""")
        refused("""{"actions":"open_gate"}""")
    }

    @Test
    fun timeoutIsSeconds() {
        assertEquals(30, post(data = """{"timeout":30}""").timeoutS)
        assertEquals(30, post(data = """{"timeout":"30"}""").timeoutS)
        assertEquals(2, post(data = """{"timeout":1.5}""").timeoutS)
        refused("""{"timeout":0}""")
        refused("""{"timeout":-5}""")
        refused("""{"timeout":"soon"}""")
        refused("""{"timeout":100000}""")
    }

    @Test
    fun mistakesInDataAreExplained() {
        assertTrue(refused("""tag: doorbell""").contains("JSON object"))
        assertTrue(refused("""["doorbell"]""").contains("JSON object"))
        assertTrue(assertThrows(IllegalArgumentException::class.java) { NotifyRequest.parse("", " ", "", ha) }.message!!.contains("title or a message"))
    }

    @Test
    fun longTextIsClipped() {
        val n = post(message = "x".repeat(5000), title = "y".repeat(500))
        assertEquals(NotifyRequest.MAX_MESSAGE, n.message.length)
        assertEquals(NotifyRequest.MAX_TITLE, n.title.length)
        assertTrue(n.message.endsWith("…"))
    }

    @Test
    fun sizeIsFullOrHalf() {
        assertEquals(ViewSize.HALF, post(data = """{"url":"/dashboard-door/0","size":"half"}""").size)
        assertEquals(ViewSize.HALF, post(data = """{"url":"/dashboard-door/0","size":" Half "}""").size)
        assertEquals(ViewSize.FULL, post(data = """{"url":"/dashboard-door/0","size":"full"}""").size)
        assertTrue(refused("""{"url":"/dashboard-door/0","size":"quarter"}""").contains("use full, half or card"))
        assertEquals(ViewSize.CARD, post(data = """{"url":"/panel-cards/washer","size":"card"}""").size)
        assertEquals("a null size is no size", ViewSize.FULL, post(data = """{"url":"/dashboard-door/0","size":null}""").size)
    }

    /** #230 adds `size` and nothing else: every call without it reads exactly as before, full screen. */
    @Test
    fun withoutSizeACallReadsAsBefore() {
        val calls = listOf(
            "",
            """{"tag":"doorbell","priority":"high","sound":"doorbell","url":"/dashboard-door/0","timeout":90}""",
            """{"actions":[{"action":"look","title":"Look","uri":"/lovelace/garage"}],"sticky":true}""",
            """{"image":"/api/camera_proxy/camera.porch","push":{"interruption-level":"critical"}}""",
        )
        for (data in calls) {
            val n = post(data = data)
            assertEquals(data, ViewSize.FULL, n.size)
            assertEquals(data, n, post(data = if (data.isEmpty()) """{"size":"full"}""" else data.dropLast(1) + ""","size":"full"}"""))
        }
    }

    @Test
    fun aHalfViewIsStillOnlyOnThisHomeAssistant() {
        assertTrue(refused("""{"url":"https://example.com/door","size":"half"}""").contains("this panel's Home Assistant"))
        assertTrue(refused("""{"url":"//example.com/door","size":"half"}""").contains("this panel's Home Assistant"))
    }

    // Live activities: the Companion app's own keys.

    private val wall = 1_800_000_000_000L

    private fun live(data: String, message: String = "m"): Notification =
        (NotifyRequest.parse(message, "Washer", data, ha, wallMs = wall) as NotifyCommand.Post).notification

    @Test
    fun aLiveActivityNeedsATag() {
        assertTrue(refused("""{"live_update":true}""").contains("needs a tag"))
        assertTrue(refused("""{"live_update":true,"tag":null}""").contains("needs a tag"))
        assertNull("without live_update it is a plain notification", live("""{"tag":"washer"}""").live)
        assertNotNull(live("""{"live_update":true,"tag":"washer"}""").live)
        assertNotNull("a template's \"true\" counts", live("""{"live_update":"true","tag":"washer"}""").live)
        assertNull("a null is no flag", live("""{"live_update":null,"tag":"washer"}""").live)
        assertNull("nor is an empty template", live("""{"live_update":"","tag":"washer"}""").live)
        assertNotNull("Jinja writes it with a capital", live("""{"live_update":"True","tag":"washer"}""").live)
        assertNull(live("""{"live_update":"False","tag":"washer"}""").live)
    }

    @Test
    fun aMisspelledFlagIsRefusedAndNotTakenForFalse() {
        assertTrue(refused("""{"live_update":"treu","tag":"w","priority":"high"}""").contains("live_update must be true or false"))
        assertTrue(refused("""{"live_update":true,"tag":"w","chronometer":"bad","when":5}""").contains("chronometer must be true or false"))
        assertTrue(refused("""{"live_update":true,"tag":"w","chronometer":true,"when":5,"when_relative":1}""").contains("when_relative must be true or false"))
        assertTrue("without a clock too", refused("""{"live_update":true,"tag":"w","when":60,"when_relative":"treu"}""").contains("when_relative must be true or false"))
        assertTrue(refused("""{"live_update":true,"tag":"w","when":"soon"}""").contains("when must be a number"))
    }

    @Test
    fun aLiveActivitysTagAndTextAreText() {
        assertTrue(refused("""{"live_update":true,"tag":{"entity":"washer"}}""").contains("tag must be text"))
        assertTrue(refused("""{"live_update":true,"tag":"w","critical_text":["40%"]}""").contains("critical_text must be text"))
        assertEquals("a number from a template is fine", "7", live("""{"live_update":true,"tag":7}""").tag)
    }

    @Test
    fun aLiveActivityIsSilentAndNeverOpensAViewByItself() {
        val n = live("""{"live_update":true,"tag":"washer","url":"/lovelace/laundry","priority":"high"}""")
        assertEquals(Sound.NONE, n.sound)
        assertEquals("$ha/lovelace/laundry", n.url)
        assertEquals("an explicit sound is kept", Sound.CHIME, live("""{"live_update":true,"tag":"washer","sound":"chime"}""").sound)
    }

    @Test
    fun aCriticalAlertIsNeverReducedToABadge() {
        val n = live("""{"live_update":true,"priority":"critical"}""")
        assertNull(n.live)
        assertEquals(Priority.CRITICAL, n.priority)
        assertEquals(Sound.ALERT, n.sound)
        assertNull("its sensor is no camera, and that must not refuse an alarm",
            live("""{"live_update":true,"tag":"w","priority":"critical","entity_id":"binary_sensor.leak"}""").image)
        assertEquals("nor may a misspelled flag", Priority.CRITICAL, live("""{"live_update":"treu","priority":"critical"}""").priority)
        assertNull("the iOS spelling too", live("""{"live_update":true,"push":{"interruption-level":"critical"}}""").live)
    }

    @Test
    fun progressIsAFractionOfItsMax() {
        assertEquals(0.25f, live("""{"live_update":true,"tag":"w","progress":15,"progress_max":60}""").live!!.progress)
        assertEquals("numeric strings, from a template", 0.5f, live("""{"live_update":true,"tag":"w","progress":"30","progress_max":" 60 "}""").live!!.progress)
        assertEquals(1f, live("""{"live_update":true,"tag":"w","progress":90,"progress_max":60}""").live!!.progress)
        assertEquals(0f, live("""{"live_update":true,"tag":"w","progress":-5,"progress_max":60}""").live!!.progress)
        assertNull(live("""{"live_update":true,"tag":"w"}""").live!!.progress)
        assertNull("an empty template is no number", live("""{"live_update":true,"tag":"w","progress":"","progress_max":""}""").live!!.progress)
    }

    @Test
    fun aBarNeedsBothNumbersAndRealOnes() {
        assertTrue(refused("""{"live_update":true,"tag":"w","progress":3}""").contains("progress and progress_max"))
        assertTrue(refused("""{"live_update":true,"tag":"w","progress_max":3}""").contains("progress and progress_max"))
        assertTrue(refused("""{"live_update":true,"tag":"w","progress":1,"progress_max":0}""").contains("more than 0"))
        assertTrue(refused("""{"live_update":true,"tag":"w","progress":"half","progress_max":10}""").contains("progress must be a number"))
        assertTrue(refused("""{"live_update":true,"tag":"w","progress":1,"progress_max":"NaN"}""").contains("progress_max must be a number"))
    }

    @Test
    fun aFutureTimeCountsDownAndAPastOneCountsUp() {
        val down = live("""{"live_update":true,"tag":"w","chronometer":true,"when":${wall / 1000 + 90}}""").live!!.clock!!
        assertEquals(90_000L, down.zeroAtMs)
        assertTrue(down.countsDown)
        assertEquals("it stops at 0:00", 0L, down.readingMs(200_000))
        assertEquals(60_000L, down.readingMs(30_000))

        val up = live("""{"live_update":true,"tag":"w","chronometer":true,"when":${wall / 1000 - 600}}""").live!!.clock!!
        assertEquals(-600_000L, up.zeroAtMs)
        assertFalse(up.countsDown)
        assertEquals(600_000L, up.readingMs(0))
        assertEquals(615_000L, up.readingMs(15_000))
    }

    @Test
    fun whenCanBeSecondsFromNow() {
        val c = live("""{"live_update":true,"tag":"w","chronometer":true,"when":"5400","when_relative":true}""").live!!.clock!!
        assertEquals(5_400_000L, c.zeroAtMs)
        assertEquals(-60_000L, live("""{"live_update":true,"tag":"w","chronometer":true,"when":-60,"when_relative":true}""").live!!.clock!!.zeroAtMs)
    }

    @Test
    fun aClockNeedsAWhenWithinAYear() {
        assertTrue(refused("""{"live_update":true,"tag":"w","chronometer":true}""").contains("needs when"))
        assertTrue(refused("""{"live_update":true,"tag":"w","chronometer":true,"when":"soon"}""").contains("when must be a number"))
        assertTrue(refused("""{"live_update":true,"tag":"w","chronometer":true,"when":${wall / 1000 + 400 * 86_400}}""").contains("more than a year"))
        assertTrue(refused("""{"live_update":true,"tag":"w","chronometer":true,"when":${wall / 1000 - 400 * 86_400}}""").contains("more than a year"))
        assertTrue(refused("""{"live_update":true,"tag":"w","chronometer":true,"when":-1e300,"when_relative":true}""").contains("more than a year"))
        assertNull("a when without chronometer is no clock", live("""{"live_update":true,"tag":"w","when":${wall / 1000 + 90}}""").live!!.clock)
        assertNull(live("""{"live_update":true,"tag":"w","chronometer":false,"when":${wall / 1000 + 90}}""").live!!.clock)
    }

    @Test
    fun theChipIsShortAndTheEntityIsKept() {
        val l = live("""{"live_update":true,"tag":"w","critical_text":"  Rinse and spin until done  ","entity_id":"sensor.washer_state"}""").live!!
        assertEquals(Live.MAX_TEXT, l.text!!.length)
        assertEquals("Rinse and spin unti…", l.text)
        assertEquals("sensor.washer_state", l.entityId)
        assertNull("no snapshot from a sensor", live("""{"live_update":true,"tag":"w","entity_id":"sensor.washer_state"}""").image)
        assertNull(live("""{"live_update":true,"tag":"w","critical_text":null}""").live!!.text)
        assertNull(live("""{"live_update":true,"tag":"w","entity_id":null}""").live!!.entityId)
    }

    @Test
    fun aLiveCameraStillGivesItsSnapshot() {
        val n = live("""{"live_update":true,"tag":"d","entity_id":"camera.porch"}""")
        assertEquals("$ha/api/camera_proxy/camera.porch", n.image)
        assertEquals("camera.porch", n.live!!.entityId)
        assertEquals("an image wins", "$ha/local/a.png",
            live("""{"live_update":true,"tag":"d","entity_id":"camera.porch","image":"/local/a.png"}""").image)
    }

    @Test
    fun aLiveEntityMustBeAnEntityIdAndAPlainOneStaysCameraOnly() {
        assertTrue(refused("""{"live_update":true,"tag":"w","entity_id":"washer"}""").contains("entity_id must look like"))
        assertTrue(refused("""{"live_update":true,"tag":"w","entity_id":"Sensor.Washer"}""").contains("entity_id must look like"))
        assertTrue(refused("""{"entity_id":"sensor.washer_state"}""").contains("must be a camera"))
    }

    @Test
    fun aLiveActivityEndsLaterWithoutATimeout() {
        assertEquals(Live.IDLE_MS, Live().defaultTimeoutMs)
        assertEquals(Live.IDLE_MS, Live(clock = LiveClock(-5_000)).defaultTimeoutMs)
        assertEquals(90_000L + Live.COUNTDOWN_GRACE_MS, Live(clock = LiveClock(90_000)).defaultTimeoutMs)
        assertNull("the request's own timeout stays as it is", live("""{"live_update":true,"tag":"w"}""").timeoutS)
        assertEquals(30, live("""{"live_update":true,"tag":"w","timeout":30}""").timeoutS)
    }
}
