/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** baresip's config and account line from the settings. */
class SipConfigTest {
    private fun lines(sdk: Int) = SipConfig.config(sdk).lines()

    @Test fun `AAudio from Android 9, OpenSL ES below, never both`() {
        val pie = lines(28)
        assertTrue("audio_player\taaudio," in pie)
        assertTrue("audio_source\taaudio," in pie)
        assertTrue("module\taaudio.so" in pie)
        assertFalse(pie.any { "opensles" in it })
        val oreo = lines(27)
        assertTrue("audio_player\topensles," in oreo)
        assertTrue("module\topensles.so" in oreo)
        // The weak AAudio calls must never run below 28: the module isn't even loaded.
        assertFalse(oreo.any { "aaudio" in it })
        assertFalse(lines(26).any { "aaudio" in it })
    }

    @Test fun `baresip accepts an incoming call itself, one at a time`() {
        // Without baresip's menu module, nothing else accepts the call: it would ring the panel's socket and get no answer.
        for (sdk in listOf(26, 34)) {
            assertTrue("call_accept	yes" in lines(sdk))
            assertTrue("Calls keeps one call; baresip leaves room for one closing", "call_max_calls	2" in lines(sdk))
            assertTrue("the range the README tells a firewall to allow", "rtp_ports	10000-10100" in lines(sdk))
            assertTrue("an unanswered call rings for two minutes", "call_local_timeout	120" in lines(sdk))
        }
    }

    @Test fun `Opus is mono, the players and recorders too`() {
        for (sdk in listOf(26, 34)) {
            val l = lines(sdk)
            for (want in listOf("opus_stereo\tno", "opus_sprop_stereo\tno", "auplay_channels\t1", "ausrc_channels\t1", "module\topus.so", "module\tg711.so")) {
                assertTrue("$sdk: $want", want in l)
            }
        }
    }

    @Test fun `the account line has no password and needs a server and a user`() {
        assertEquals(
            "\"Hall panel\" <sip:panel@192.0.2.10>;regint=60;answermode=manual",
            SipConfig.aor(SipConfig.Account("192.0.2.10", "panel", "Hall panel")),
        )
        assertEquals("<sip:panel@pbx.example.com:5062>;regint=60;answermode=manual", SipConfig.aor(SipConfig.Account(" sip:pbx.example.com:5062 ", " panel ", "")))
        assertNull(SipConfig.aor(SipConfig.Account("", "panel", "")))
        assertNull(SipConfig.aor(SipConfig.Account("192.0.2.10", "", "")))
        // Nothing that would end the URI or add a parameter.
        assertNull(SipConfig.aor(SipConfig.Account("192.0.2.10;transport=tcp", "panel", "")))
        assertNull(SipConfig.aor(SipConfig.Account("192.0.2.10", "pa nel", "")))
        assertNull(SipConfig.aor(SipConfig.Account("192.0.2.10", "panel>;x", "")))
        // A display name can't break out of its quotes.
        assertEquals("\"Hall panel\" <sip:panel@192.0.2.10>;regint=60;answermode=manual", SipConfig.aor(SipConfig.Account("192.0.2.10", "panel", "Hall \"panel\"\\")))
    }

    @Test fun `the panel-to-panel account has no registrar, requires encrypted media, and a name can't break out`() {
        assertEquals("\"Kitchen\" <sip:gw-panel@panel.invalid>;regint=0;mediaenc=dtls_srtp;answermode=manual", SipConfig.panelAor(" Kitchen "))
        assertEquals("\"Hall panel\" <sip:gw-panel@panel.invalid>;regint=0;mediaenc=dtls_srtp;answermode=manual", SipConfig.panelAor("Hall \"panel\"\\\n"))
        assertEquals("<sip:gw-panel@panel.invalid>;regint=0;mediaenc=dtls_srtp;answermode=manual", SipConfig.panelAor(""))
    }

    @Test fun `a target is a SIP URI, or an extension on the account's server`() {
        assertEquals("sip:101@192.0.2.10", SipConfig.target("101", "192.0.2.10"))
        assertEquals("sip:door@192.0.2.20", SipConfig.target(" sip:door@192.0.2.20 ", "192.0.2.10"))
        assertNull(SipConfig.target("101", ""))
        assertNull(SipConfig.target("sip:door@192.0.2.20;transport=tcp", "192.0.2.10"))
        assertNull(SipConfig.target("door station", "192.0.2.10"))
    }

    @Test fun `the call button matches the exact SIP user, regardless of SIP host and transport`() {
        assertTrue(SipConfig.matchesCaller("sip:8001@VDP", "8001"))
        assertTrue(SipConfig.matchesCaller("sip:gate@192.0.2.10:5060;transport=udp", "gate"))
        for (address in listOf("sip:80010@VDP", "8001", "sip:phone@8001", "sip:8001@", "sip:8001@door@VDP")) {
            assertFalse(address, SipConfig.matchesCaller(address, "8001"))
        }
        assertFalse(SipConfig.matchesCaller("sip:door@VDP", ""))
        assertFalse(SipConfig.matchesCaller("sip:door@VDP", "*"))
    }
}
