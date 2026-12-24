package dev.glassworks.avtransport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XmlAndDidlTest {
    private val didl = """
        <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/"
            xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
          <item id="0" parentID="-1" restricted="false">
            <dc:title>Fish &amp; Chips</dc:title>
            <dc:creator>Someone Else</dc:creator>
            <upnp:artist>The Example Band</upnp:artist>
            <upnp:album>Songs</upnp:album>
            <upnp:albumArtURI>http://192.0.2.10/art.jpg</upnp:albumArtURI>
            <upnp:class>object.item.audioItem.musicTrack</upnp:class>
            <res protocolInfo="http-get:*:image/jpeg:*">http://192.0.2.10/cover.jpg</res>
            <res protocolInfo="http-get:*:audio/flac:DLNA.ORG_OP=01" duration="0:03:12.500">http://192.0.2.10/song.flac</res>
          </item>
        </DIDL-Lite>
    """.trimIndent()

    @Test fun readsTheItemAndTheResourceThatMatchesTheUri() {
        val md = Didl.parse(didl, "http://192.0.2.10/song.flac")!!
        assertEquals("Fish & Chips", md.title)
        assertEquals("The Example Band", md.artist)
        assertEquals("Songs", md.album)
        assertEquals("http://192.0.2.10/art.jpg", md.albumArtUri)
        assertEquals("object.item.audioItem.musicTrack", md.upnpClass)
        assertEquals("audio/flac", md.mimeType)
        assertEquals(192_500L, md.durationMs)
        assertEquals(didl, md.didl)
        assertTrue(md.isAudio)
        assertFalse(md.isVideo)
    }

    @Test fun withoutAMatchingResourceTheFirstOneCounts() {
        assertEquals("image/jpeg", Didl.parse(didl, "http://192.0.2.10/other")!!.mimeType)
    }

    @Test fun creatorStandsInForAMissingArtist() {
        val md = Didl.parse("""<DIDL-Lite><item><dc:title>T</dc:title><dc:creator>C</dc:creator></item></DIDL-Lite>""", null)!!
        assertEquals("C", md.artist)
    }

    @Test fun prefixesNobodyDeclaredStillRead() {
        // Some control points send dc: and upnp: without declaring them.
        val md = Didl.parse("""<DIDL-Lite><item><dc:title>Clip</dc:title><upnp:class>object.item.videoItem</upnp:class></item></DIDL-Lite>""", null)
        assertEquals("Clip", md?.title)
        assertTrue(md!!.isVideo)
    }

    @Test fun blankBrokenOrForeignMetadataIsNull() {
        assertNull(Didl.parse("", "http://192.0.2.10/a"))
        assertNull(Didl.parse("   ", null))
        assertNull(Didl.parse("<DIDL-Lite><item>", null))
        assertNull(Didl.parse("<html><body/></html>", null))
        assertNull(Didl.parse("not xml at all", null))
    }

    @Test fun emptyDidlHasOnlyTheDocument() {
        val md = Didl.parse("<DIDL-Lite/>", null)!!
        assertNull(md.title)
        assertEquals("<DIDL-Lite/>", md.didl)
    }

    @Test fun refusesDtdsAndEntities() {
        val xxe = """<?xml version="1.0"?><!DOCTYPE d [<!ENTITY x SYSTEM "file:///etc/passwd">]><DIDL-Lite><item><dc:title>&x;</dc:title></item></DIDL-Lite>"""
        assertNull(Xml.parse(xxe))
        assertNull(Didl.parse(xxe, null))
        val laughs = """<?xml version="1.0"?><!DOCTYPE l [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;">]><r>&b;</r>"""
        assertNull(Xml.parse(laughs))
        assertNull(Xml.parse("<!doctype html><r/>"))
    }

    @Test fun refusesDocumentsOverTheLimit() {
        assertNull(Xml.parse("<r>" + "x".repeat(Xml.MAX_CHARS) + "</r>"))
        assertNotNull(Xml.parse("\uFEFF  <r/>"))
    }

    @Test fun escapesEverythingSpecial() {
        assertEquals("a &amp; b &lt;c&gt; &quot;d&quot; &apos;e&apos;", Xml.escape("a & b <c> \"d\" 'e'"))
        assertEquals("x y", Xml.escape("x\u0001y"))
    }

    @Test fun readsAndWritesTimes() {
        assertEquals(0L, Times.parse("0:00:00"))
        assertEquals(42_000L, Times.parse("00:00:42"))
        assertEquals(3_723_250L, Times.parse("1:02:03.25"))
        assertEquals(1_500L, Times.parse("0:00:01.1/2"))
        assertEquals(360_000_000L, Times.parse("100:00:00"))
        assertNull(Times.parse("0:60:00"))
        assertNull(Times.parse("1:2"))
        assertNull(Times.parse("0:00:01.1/0"))
        assertNull(Times.parse("NOT_IMPLEMENTED"))
        assertNull(Times.parse("-0:00:01"))
        assertEquals("0:00:00", Times.format(0))
        assertEquals("0:03:12", Times.format(192_999))
        assertEquals("1:02:03", Times.format(3_723_250))
        assertEquals("0:00:00", Times.format(-5))
    }
}
