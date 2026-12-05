package dev.glassworks.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import dev.glassworks.theme.Themes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Now playing card both the video and music panes draw: where it sits, what it draws, and which touches it takes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real pixels: the card draws on its glass and nowhere else
class NowPlayingCardTest {
    private val app = RuntimeEnvironment.getApplication()
    private val d = app.resources.displayMetrics.density
    private val w = 1440f
    private val h = 720f
    private val look = PlayerLook(Themes.DEFAULT.palette)
    private val content = NowPlayingCard.Content("Harbour Lights", "The Example Trio · Night Ferry", progress = 0.3f, buffered = 0.6f)

    private fun drawn(card: NowPlayingCard, c: NowPlayingCard.Content = content): Bitmap {
        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bmp), w, h, look, c)
        return bmp
    }

    @Test fun itSitsInTheCornerAndTakesOnlyItsOwnTouches() {
        val card = NowPlayingCard(app)
        val bmp = drawn(card, content.copy(button = NowPlayingCard.Button.PAUSE))
        val r = card.rect(NowPlayingCard.Part.CARD)!!
        assertEquals("448 dp wide", 448 * d, r.width(), 0.5f)
        assertEquals("104 dp tall", 104 * d, r.height(), 0.5f)
        assertEquals("24 dp from the right", w - 24 * d, r.right, 0.5f)
        assertEquals("and from the bottom", h - 24 * d, r.bottom, 0.5f)
        assertFalse("the dashboard takes a touch above the card", card.contains(50f, 50f))
        assertEquals(null, card.hit(50f, 50f))
        val close = card.rect(NowPlayingCard.Part.CLOSE)!!
        val play = card.rect(NowPlayingCard.Part.PLAY)!!
        assertEquals(NowPlayingCard.Part.CLOSE, card.hit(close.centerX(), close.centerY()))
        assertEquals(NowPlayingCard.Part.PLAY, card.hit(play.centerX(), play.centerY()))
        assertTrue("Play sits left of Close", play.right <= close.left)
        assertEquals(NowPlayingCard.Part.CARD, card.hit(r.left + 4 * d, r.centerY()))
        // Something is drawn on the card, and nothing outside it.
        assertTrue(bmp.getPixel(r.centerX().toInt(), r.top.toInt() + 2) != 0)
        assertEquals(0, bmp.getPixel(10, 10))
        card.clear()
        assertFalse("nothing drawn: no touch lands", card.contains(r.centerX(), r.centerY()))
    }

    @Test fun noButtonWhenTheSourceCantBeControlled() {
        val card = NowPlayingCard(app)
        drawn(card)
        assertNull(card.rect(NowPlayingCard.Part.PLAY))
        assertTrue("Close still shows", card.rect(NowPlayingCard.Part.CLOSE) != null)
    }

    @Test fun theMirrorsCardSpansTheWidthWithNoButtons() {
        val card = NowPlayingCard(app).apply { touch = false }
        drawn(card, content.copy(button = NowPlayingCard.Button.PAUSE))
        val r = card.rect(NowPlayingCard.Part.CARD)!!
        assertEquals(w - 64 * d, r.width(), 0.5f)
        assertNull(card.rect(NowPlayingCard.Part.CLOSE))
        assertNull(card.rect(NowPlayingCard.Part.PLAY))
    }

    @Test fun everyStateDraws() {
        val card = NowPlayingCard(app)
        val cover = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
        for (c in listOf(
            content, content.copy(cover = cover), content.copy(button = NowPlayingCard.Button.LOADING),
            content.copy(button = NowPlayingCard.Button.PLAY, progress = null), content.copy(live = true, subtitle = ""),
            NowPlayingCard.Content("x".repeat(400), "y".repeat(400)),
        )) drawn(card, c)
        for (pick in listOf("glassworks/light", "dune/light", "glassworks/dark")) {
            NowPlayingCard(app).draw(Canvas(Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)), w, h, PlayerLook(Themes.pick(pick).palette), content)
        }
    }
}
