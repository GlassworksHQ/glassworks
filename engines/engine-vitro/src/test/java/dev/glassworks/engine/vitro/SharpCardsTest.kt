/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Looper
import android.text.Spanned
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.ButtonCardPicture
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.CssCorners
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MarkdownRenderer
import dev.glassworks.engine.vitro.cards.MdImageSpan
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.MdImageView
import dev.glassworks.engine.vitro.cards.MdPicture
import dev.glassworks.engine.vitro.cards.MdSheet
import dev.glassworks.engine.vitro.cards.MediaCover
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.PictureHeaderFooterView
import dev.glassworks.engine.vitro.cards.PlantStatusCardView
import dev.glassworks.engine.vitro.cards.RoundedCoverDrawable
import dev.glassworks.engine.vitro.cards.drawPicture
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.CardPictureDrawable
import dev.glassworks.engine.vitro.ui.ImageBody
import dev.glassworks.engine.vitro.ui.ImageLoads
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.PictureColors
import dev.glassworks.engine.vitro.ui.SharpPictures
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Remaining card image surfaces (#4153 part 2): picture header/footer, Markdown block/inline images, More Info
 * media cover, mini-media-player full covers, and plant-status banner decode sharp at their drawn size within
 * [BigPictures], preserve fullColor where it is full color today, bound area/intermediate memory, keep small
 * pictures unchanged, and guard recycled bitmaps.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SharpCardsTest {
    @get:Rule val pictureLoads = PictureLoads(awaitPictures = true)
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var server: HttpServer? = null

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
        VitroImageCache.clear()
    }

    private fun photoJpeg(w: Int, h: Int, top: Int = 0xFF183058.toInt(), bot: Int = 0xFF88C0F0.toInt()): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), top, bot, Shader.TileMode.CLAMP)
        }
        Canvas(bmp).drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    private fun translucentPng(w: Int, h: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.argb(128, 30, 120, 200)) }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun makeCtx(port: Int, store: EntityStore = EntityStore(), budget: Long = 16L * 1024 * 1024): VitroCardContext {
        val session = VitroSession(
            haBase = "http://127.0.0.1:$port",
            store = store,
            accessToken = { "tok" },
            callService = { _, _, _, _ -> },
            callWs = { _, done -> done(false, null, null) },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
        ).apply {
            big = BigPictures(budget)
        }
        return testContext(activity, store, session = session)
    }

    private fun attach(view: View, width: Int, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) {
        val host = FrameLayout(activity).apply {
            addView(view, FrameLayout.LayoutParams(width, height))
        }
        activity.setContentView(host)
        val wSpec = View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
        host.measure(wSpec, hSpec)
        host.layout(0, 0, 1280, 800)
    }

    private fun drainMain(advanceClock: Boolean = false, until: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        val main = shadowOf(Looper.getMainLooper())
        while (!until() && System.nanoTime() < deadline) {
            // Color upgrades after another reservation ends run on BigPictures' delayed scroll check.
            if (advanceClock) main.idleFor(40, TimeUnit.MILLISECONDS) else main.idle()
            if (!until()) Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    @Test
    fun pictureHeaderFooterDecodesSharpInFullColorRespectsAreaCapAndGuardsRecycled() {
        val wide = photoJpeg(1920, 1080)
        val tiny = photoJpeg(300, 200)
        val tallPng = translucentPng(2560, 3840)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/header.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide.size.toLong())
                ex.responseBody.use { it.write(wide) }
            }
            createContext("/local/tiny.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, tiny.size.toLong())
                ex.responseBody.use { it.write(tiny) }
            }
            createContext("/local/tall.png") { ex ->
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, tallPng.size.toLong())
                ex.responseBody.use { it.write(tallPng) }
            }
            start()
        }
        server = srv
        val prevLimit = ImageBody.largestRead
        try {
            ImageBody.largestRead = 12L * 1024 * 1024
            val ctx = makeCtx(srv.address.port)

            // 1. Wide photo header decodes sharp at 1280x720 in ARGB_8888 (fullColor preserved) and counts in BigPictures.
            val header = PictureHeaderFooterView(ctx, JSONObject("""{"type":"picture","image":"/local/header.jpg"}"""))
            attach(header, 1280)
            drainMain { header.shownBitmapForTests?.width == 1280 }
            val bmp = header.shownBitmapForTests!!
            assertEquals(1280, bmp.width)
            assertEquals(720, bmp.height)
            assertEquals("header stays full color ARGB_8888", Bitmap.Config.ARGB_8888, bmp.config)
            assertTrue("counted in BigPictures", ctx.session.bigPictures(activity).used > 0L)

            // Recycled-bitmap guard on measure and draw.
            bmp.recycle()
            header.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            header.draw(Canvas(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)))

            // 2. Small picture stays 300x200 and does not hold BigPictures budget.
            val ctxSmall = makeCtx(srv.address.port)
            val smallHeader = PictureHeaderFooterView(ctxSmall, JSONObject("""{"type":"picture","image":"/local/tiny.jpg"}"""))
            attach(smallHeader, 1280)
            drainMain { smallHeader.shownBitmapForTests != null }
            assertEquals(300, smallHeader.shownBitmapForTests!!.width)
            assertEquals(0L, ctxSmall.session.bigPictures(activity).used)

            // 3. Tall 2560x3840 transparent PNG stays bounded by MAX_CARD_PIXELS (<= 6.0 MiB, 1024x1536 ARGB_8888).
            val ctxTall = makeCtx(srv.address.port)
            val tallHeader = PictureHeaderFooterView(ctxTall, JSONObject("""{"type":"picture","image":"/local/tall.png"}"""))
            attach(tallHeader, 1280)
            drainMain { tallHeader.shownBitmapForTests != null }
            val tallBmp = tallHeader.shownBitmapForTests!!
            assertTrue("tall result bounded to <= 6 MiB (${tallBmp.allocationByteCount})", tallBmp.allocationByteCount <= VitroImageCache.MAX_BACKDROP_BYTES / 2)
            assertEquals(Bitmap.Config.ARGB_8888, tallBmp.config)
        } finally {
            ImageBody.largestRead = prevLimit
        }
    }

    @Test
    fun markdownBlockAndInlineImagesDecodeSharpWithinPageLimitAndGuardRecycled() {
        val wide = photoJpeg(1920, 1080)
        val tiny = photoJpeg(24, 24)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/md-block.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide.size.toLong())
                ex.responseBody.use { it.write(wide) }
            }
            createContext("/local/md-inline.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide.size.toLong())
                ex.responseBody.use { it.write(wide) }
            }
            createContext("/local/md-tiny.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, tiny.size.toLong())
                ex.responseBody.use { it.write(tiny) }
            }
            start()
        }
        server = srv

        // 1. Block <img> decodes sharp at card width (1280 px).
        val ctxBlock = makeCtx(srv.address.port)
        val blockHost = LinearLayout(activity)
        MarkdownRenderer(ctxBlock).render(
            "![block](/local/md-block.jpg)",
            blockHost,
            sheet = MdSheet.parse("ha-markdown-element img { display: block; width: 100% }"),
        )
        attach(blockHost, 1280)
        val blockImg = allViews(blockHost).filterIsInstance<MdImageView>().single()
        drainMain { (blockImg.shownBitmapForTests?.width ?: 0) >= 1200 }
        assertTrue("block img decoded sharp (${blockImg.shownBitmapForTests!!.width})", blockImg.shownBitmapForTests!!.width >= 1200)
        assertTrue("counted in BigPictures", ctxBlock.session.bigPictures(activity).used > 0L)

        // 2. Inline natural <img> decodes sharp at available width, while tiny 24x24 stays small.
        val ctxInline = makeCtx(srv.address.port)
        val inlineCard = MarkdownCardView(
            ctxInline,
            LovelaceParser.parseCard(JSONObject("""{"type":"markdown","content":"![wide](/local/md-inline.jpg)\n\n![tiny](/local/md-tiny.jpg)"}""")),
        )
        attach(inlineCard, 1280)
        val spans = allViews(inlineCard).filterIsInstance<TextView>().flatMap { tv ->
            (tv.text as? Spanned)?.getSpans(0, tv.text.length, MdImageSpan::class.java)?.toList().orEmpty()
        }
        val wideSpan = spans.single { it.src == "/local/md-inline.jpg" }
        val tinySpan = spans.single { it.src == "/local/md-tiny.jpg" }
        drainMain { (wideSpan.picture.bitmap?.width ?: 0) >= 1200 && tinySpan.picture.bitmap != null }
        assertTrue("inline img decoded sharp (${wideSpan.picture.bitmap!!.width})", wideSpan.picture.bitmap!!.width >= 1200)
        assertEquals(24, tinySpan.picture.bitmap!!.width)
        assertTrue("counted in BigPictures", ctxInline.session.bigPictures(activity).used > 0L)

        // To-do descriptions use the same loader and grow the row once the natural dimensions arrive.
        val items = EntityStore().apply { putLocal(EntityState("todo.chores", "1", mapOf("supported_features" to 4))) }
        val ctx = makeCtx(srv.address.port, items)
        val todo = TodoListCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"todo-list","entity":"todo.chores"}""")))
        todo.setItemsForTest(listOf(TodoItem("a", "Logo", false, description = "![brand](/local/md-inline.jpg)")))
        attach(todo, 324)
        val image = allViews(todo).filterIsInstance<TextView>().flatMap { tv ->
            (tv.text as? Spanned)?.getSpans(0, tv.text.length, MdImageSpan::class.java)?.toList().orEmpty()
        }.single()
        drainMain(advanceClock = true) { image.h > 0 && todo.measuredHeight > image.h + 80 }
        assertTrue("natural image loaded", image.picture.bitmap != null && image.h > 0)
        assertTrue("image fits the column", image.w in 100 until 324)
        assertTrue("to-do shares the page budget", ctx.session.bigPictures(activity).used > 0L)
        assertTrue("row grows for the image", todo.measuredHeight > image.h + 80)

        // 3. Recycled-bitmap guards on MdPicture, MdImageView, and MdImageSpan.
        val dead = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { recycle() }
        val pic = MdPicture(null).apply { bitmap = dead }
        pic.draw(Canvas(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)), activity, 0f, 0f, 16f, 16f, 4f)
        val span = MdImageSpan("/x", 0, 0, 0f, false, pic, activity).apply { natural = true }
        assertEquals(false, span.applyNaturalSize(1f, 200))
    }

    @Test
    fun moreInfoMediaCoverDecodesSharpInFullColorAndGuardsRecycledDrawable() {
        val wide = photoJpeg(1920, 1080)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/album.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide.size.toLong())
                ex.responseBody.use { it.write(wide) }
            }
            start()
        }
        server = srv
        val dm = activity.resources.displayMetrics
        val oldD = dm.density
        val oldW = dm.widthPixels
        val oldH = dm.heightPixels
        dm.density = 2f
        dm.widthPixels = 1600
        dm.heightPixels = 1600
        try {
            val ctx = makeCtx(srv.address.port)
            val cover = MediaCover(ctx)
            cover.bind(EntityState("media_player.hi_fi", "playing", mapOf("entity_picture" to "/local/album.jpg")))
            attach(cover, 1280, cover.boxHeight)
            // 320 dp * 2 = 640 px square covering 16:9 -> 640 * 16/9 = 1138 -> 1152x648 ARGB_8888.
            drainMain { (cover.shownBitmapForTests?.width ?: 0) >= 1152 }
            val bmp = cover.shownBitmapForTests!!
            assertEquals(1152, bmp.width)
            assertEquals(648, bmp.height)
            assertEquals("More Info cover stays full color ARGB_8888", Bitmap.Config.ARGB_8888, bmp.config)
            assertTrue("counted in BigPictures", ctx.session.bigPictures(activity).used > 0L)

            cover.clear()
            assertEquals(0L, ctx.session.bigPictures(activity).used)

            // RoundedCoverDrawable guards recycled bitmaps across construction, bounds, draw, and intrinsic size.
            val dead = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { recycle() }
            val d = RoundedCoverDrawable(dead, 2f) { CssCorners.of(4f) }
            d.bounds = Rect(0, 0, 32, 32)
            d.draw(Canvas(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)))
            assertEquals(-1, d.intrinsicWidth)
            assertEquals(-1, d.intrinsicHeight)
        } finally {
            dm.density = oldD
            dm.widthPixels = oldW
            dm.heightPixels = oldH
        }
    }

    @Test
    fun miniMediaPlayerFullCoverDecodesSharpWhileDefaultThumbStaysSmall() {
        val wide = photoJpeg(1920, 1080)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/cover.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide.size.toLong())
                ex.responseBody.use { it.write(wide) }
            }
            start()
        }
        server = srv
        val playing = EntityState("media_player.lr", "playing", mapOf("entity_picture" to "/local/cover.jpg", "media_title" to "Track"))

        // 1. artwork: full-cover decodes sharp at card width (1280x720) within BigPictures.
        val storeFull = EntityStore().apply { putLocal(playing) }
        val ctxFull = makeCtx(srv.address.port, storeFull)
        val fullCard = MiniMediaPlayerCardView(
            ctxFull,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:mini-media-player","entity":"media_player.lr","artwork":"full-cover"}""")),
        )
        attach(fullCard, 1280)
        drainMain { (fullCard.shownArt?.width ?: 0) >= 1280 }
        assertEquals(1280, fullCard.shownArt!!.width)
        assertTrue("counted in BigPictures", ctxFull.session.bigPictures(activity).used > 0L)

        // 2. artwork: "" (untinted background) preserves fullColor = true (ARGB_8888).
        val storeUntinted = EntityStore().apply { putLocal(playing) }
        val ctxUntinted = makeCtx(srv.address.port, storeUntinted)
        val untintedCard = MiniMediaPlayerCardView(
            ctxUntinted,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:mini-media-player","entity":"media_player.lr","artwork":""}""")),
        )
        attach(untintedCard, 1280)
        drainMain { (untintedCard.shownArt?.width ?: 0) >= 1280 }
        assertEquals("untinted artwork stays full color ARGB_8888", Bitmap.Config.ARGB_8888, untintedCard.shownArt!!.config)

        // 3. artwork: default stays compact thumbnail (<= 720) and does not hold BigPictures budget.
        val storeDefault = EntityStore().apply { putLocal(playing) }
        val ctxDefault = makeCtx(srv.address.port, storeDefault)
        val defaultCard = MiniMediaPlayerCardView(
            ctxDefault,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:mini-media-player","entity":"media_player.lr","artwork":"default"}""")),
        )
        attach(defaultCard, 1280)
        drainMain { defaultCard.shownArt != null }
        assertTrue("default thumb stays small (${defaultCard.shownArt!!.width})", defaultCard.shownArt!!.width <= 720)
        assertEquals(0L, ctxDefault.session.bigPictures(activity).used)

        // 4. Canvas.drawPicture guards recycled bitmaps.
        val dead = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { recycle() }
        Canvas(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)).drawPicture(dead, Matrix(), RectF(0f, 0f, 16f, 16f), 4f, Paint())
    }

    @Test
    fun plantStatusBannerDecodesSharpPublicAndClearsOnRebuild() {
        val wide1 = photoJpeg(1920, 1080, 0xFF184828.toInt(), 0xFF88D090.toInt())
        val wide2 = photoJpeg(1920, 1080, 0xFF283858.toInt(), 0xFF90B8E8.toInt())
        val authHeaders = CopyOnWriteArrayList<String?>()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/fern1.jpg") { ex ->
                authHeaders += ex.requestHeaders.getFirst("Authorization")
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide1.size.toLong())
                ex.responseBody.use { it.write(wide1) }
            }
            createContext("/local/fern2.jpg") { ex ->
                authHeaders += ex.requestHeaders.getFirst("Authorization")
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide2.size.toLong())
                ex.responseBody.use { it.write(wide2) }
            }
            start()
        }
        server = srv
        val store = EntityStore().apply {
            putLocal(EntityState("plant.fern", "ok", mapOf("entity_picture" to "/local/fern1.jpg", "moisture" to 50)))
        }
        val ctx = makeCtx(srv.address.port, store)
        val card = PlantStatusCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"plant-status","entity":"plant.fern"}""")))
        attach(card, 1280)
        drainMain { (card.shownPictureForTests?.width ?: 0) >= 1280 }
        val bmp1 = card.shownPictureForTests!!
        assertEquals(1280, bmp1.width)
        assertTrue("public fetch sends no Authorization header", authHeaders.isNotEmpty() && authHeaders.all { it == null })
        val heldFirst = ctx.session.bigPictures(activity).used
        assertTrue("counted in BigPictures", heldFirst > 0L)

        // Rebuilding on picture change clears the previous SizedPicture instead of leaking its BigPictures hold.
        store.putLocal(EntityState("plant.fern", "ok", mapOf("entity_picture" to "/local/fern2.jpg", "moisture" to 50)))
        drainMain { card.shownPictureForTests != null && card.shownPictureForTests !== bmp1 && card.shownPictureForTests!!.width >= 1280 }
        assertEquals(1280, card.shownPictureForTests!!.width)
        assertEquals("rebuild must not double-count previous banner", heldFirst, ctx.session.bigPictures(activity).used)

        // Recycled bitmap does not throw on draw.
        card.shownPictureForTests!!.recycle()
        card.draw(Canvas(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)))
    }

    @Test
    fun twentyTranslucent704MarkdownPicturesStayWithinBigPicturesBudgetWhenScrolling() {
        val pngs = List(20) { i ->
            val bmp = Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.argb(180, (20 + i * 10) and 0xFF, 90, 180))
            }
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            for (i in pngs.indices) {
                createContext("/local/t$i.png") { ex ->
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, pngs[i].size.toLong())
                    ex.responseBody.use { it.write(pngs[i]) }
                }
            }
            start()
        }
        server = srv
        val budget = 8L * 1024 * 1024
        val ctx = makeCtx(srv.address.port, budget = budget)
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val hosts = List(20) { i ->
            LinearLayout(activity).also { host ->
                MarkdownRenderer(ctx).render(
                    "![t$i](/local/t$i.png)",
                    host,
                    sheet = MdSheet.parse("ha-markdown-element img { display: block; width: 100% }"),
                )
                column.addView(host, LinearLayout.LayoutParams(700, 700))
            }
        }
        val scroll = android.widget.ScrollView(activity).apply { addView(column) }
        activity.setContentView(scroll)
        scroll.rootView.run {
            measure(View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layout(0, 0, 700, 800)
        }
        val views = hosts.map { allViews(it).filterIsInstance<MdImageView>().single() }
        val pictures = ctx.session.bigPictures(activity)
        drainMain { views.all { it.shownBitmapForTests != null } && !pictures.releasing }
        assertTrue("704x704 translucent PNGs above 512x512 small copy must count in BigPictures", pictures.used > 0L)
        assertTrue("budget respected (${pictures.used} > $budget)", pictures.used <= budget)
        assertTrue("at most 2 sharp 704x704 fit in 8 MiB (${views.count { (it.shownBitmapForTests?.width ?: 0) > 512 }})", views.count { (it.shownBitmapForTests?.width ?: 0) > 512 } <= 2)

        // Scroll through the list under pressure: budget stays bounded, drawing never hits recycled bitmaps, and visible cards sharpen.
        val canvasBmp = Bitmap.createBitmap(700, 800, Bitmap.Config.ARGB_8888)
        for (idx in listOf(5, 12, 19, 0)) {
            scroll.scrollTo(0, idx * 700)
            ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
            val end = System.currentTimeMillis() + 20_000
            while (((views[idx].shownBitmapForTests?.width ?: 0) < 704 || pictures.releasing) && System.currentTimeMillis() < end) {
                shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
                Thread.sleep(5)
            }
            assertEquals("visible card $idx sharpens to 704 (used=${pictures.used}, releasing=${pictures.releasing})", 704, views[idx].shownBitmapForTests?.width)
            assertTrue("budget bounded after scroll to $idx (${pictures.used})", pictures.used <= budget)
            assertFalse("no recycled bitmap drawn", views.any { it.shownBitmapForTests?.isRecycled == true })
            scroll.draw(Canvas(canvasBmp))
        }
    }

    @Test
    fun replacedTodoRowsDropTheirLoadsButReattachingKeepsThePicture() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val jpeg = photoJpeg(240, 120)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/row.jpg") { ex ->
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, jpeg.size.toLong())
                ex.responseBody.use { it.write(jpeg) }
            }
            start()
        }
        server = srv
        val store = EntityStore().apply { putLocal(EntityState("todo.chores", "1", mapOf("supported_features" to 4))) }
        val ctx = makeCtx(srv.address.port, store)
        val todo = TodoListCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"todo-list","entity":"todo.chores"}""")))
        fun picture() = allViews(todo).filterIsInstance<TextView>().flatMap { tv ->
            (tv.text as? Spanned)?.getSpans(0, tv.text.length, MdImageSpan::class.java)?.toList().orEmpty()
        }.single().picture
        val description = "![brand](/local/row.jpg)"
        todo.setItemsForTest(listOf(TodoItem("a", "First", false, description = description)))
        attach(todo, 324)
        val old = picture()
        drainMain(advanceClock = true) { started.count == 0L }
        todo.setItemsForTest(listOf(TodoItem("b", "Second", false, description = description)))
        val current = picture()
        val host = todo.parent as ViewGroup
        host.removeView(todo)
        host.addView(todo)
        release.countDown()
        drainMain(advanceClock = true) { current.bitmap != null }
        assertTrue("reattached row loads", current.bitmap != null)
        assertTrue("discarded row ignores the late response", old.bitmap == null)
    }

    @Test
    fun slowLoadCompletingAfterDetachDoesNotLeakIntoBigPictures() {
        val wide = photoJpeg(1920, 1080)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/slow.jpg") { ex ->
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide.size.toLong())
                ex.responseBody.use { it.write(wide) }
            }
            start()
        }
        server = srv
        val ctx = makeCtx(srv.address.port)
        val host = FrameLayout(activity)
        val header = PictureHeaderFooterView(ctx, JSONObject("""{"type":"picture","image":"/local/slow.jpg"}"""))
        host.addView(header, FrameLayout.LayoutParams(1280, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(host)
        host.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, 1280, 800)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("request started", started.await(5, TimeUnit.SECONDS))

        // Detach before the slow response completes.
        host.removeView(header)
        assertFalse(header.isAttachedToWindow)
        release.countDown()
        drainMain { header.shownBitmapForTests != null }
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)

        val pictures = ctx.session.bigPictures(activity)
        val waiting = ReflectionHelpers.getField<Set<*>>(pictures, "waiting")
        val holds = ReflectionHelpers.getField<Map<*, *>>(pictures, "holds")
        assertEquals("detached owner must not leak into waiting", 0, waiting.size)
        assertEquals("detached owner must not leak into holds", 0, holds.size)
        assertEquals(0L, pictures.used)
    }

    @Test
    fun cardPicturesDrawSharpEdgesAndSmoothFullColorGradientsAndDimWhenTight() {
        // Smooth dark blue gradient (16-bit RGB_565 quantizes blue in steps of 8 and adds Bayer noise).
        val gradBmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val gradPx = IntArray(1920 * 1080)
        for (y in 0 until 1080) {
            for (x in 0 until 1920) {
                val t = x / 1919f
                gradPx[y * 1920 + x] = Color.rgb((8 + 16 * t).toInt(), (18 + 22 * t).toInt(), (36 + 36 * t).toInt())
            }
        }
        gradBmp.setPixels(gradPx, 0, 1920, 0, 0, 1920, 1080)
        val gradPng = ByteArrayOutputStream().also { gradBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

        // High-contrast vertical bars (sharp 1-pixel edge at 1280 px, smeared if downsampled to 480 px).
        val edgeBmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val edgePx = IntArray(1920 * 1080) { i ->
            val x = i % 1920
            if ((x / 3) % 2 == 0) Color.WHITE else Color.BLACK
        }
        edgeBmp.setPixels(edgePx, 0, 1920, 0, 0, 1920, 1080)
        val edgePng = ByteArrayOutputStream().also { edgeBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/grad.png") { ex ->
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, gradPng.size.toLong())
                ex.responseBody.use { it.write(gradPng) }
            }
            createContext("/local/edge.png") { ex ->
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, edgePng.size.toLong())
                ex.responseBody.use { it.write(edgePng) }
            }
            start()
        }
        server = srv

        // 1. Markdown, plant-status, and mini-media-player full-cover all decode full-color ARGB_8888 when budget allows.
        val ctxMd = makeCtx(srv.address.port, budget = 16L * 1024 * 1024)
        val mdHost = LinearLayout(activity)
        MarkdownRenderer(ctxMd).render(
            "![g](/local/grad.png)",
            mdHost,
            sheet = MdSheet.parse("ha-markdown-element img { display: block; width: 100% }"),
        )
        attach(mdHost, 1280)
        val mdView = allViews(mdHost).filterIsInstance<MdImageView>().single()
        drainMain { (mdView.shownBitmapForTests?.width ?: 0) >= 1280 }
        assertEquals("Markdown gets full color while budget allows", Bitmap.Config.ARGB_8888, mdView.shownBitmapForTests!!.config)

        // Check drawn gradient pixels have no 16-bit Bayer checkerboard or 8-level banding.
        val drawnGrad = Bitmap.createBitmap(1280, mdView.height.coerceAtLeast(100), Bitmap.Config.ARGB_8888)
        mdView.draw(Canvas(drawnGrad))
        var maxStep = 0
        val yRow = drawnGrad.height / 2
        for (x in 20 until 1260) {
            val a = drawnGrad.getPixel(x, yRow)
            val b = drawnGrad.getPixel(x + 1, yRow)
            maxStep = maxOf(maxStep, abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b)))
        }
        assertTrue("drawn gradient must be smooth without 16-bit Bayer steps (maxStep=$maxStep)", maxStep <= 2)

        // Plant-status banner gets full color when budget allows.
        val storePlant = EntityStore().apply {
            putLocal(EntityState("plant.fern", "ok", mapOf("entity_picture" to "/local/grad.png", "moisture" to 50)))
        }
        val ctxPlant = makeCtx(srv.address.port, storePlant, budget = 16L * 1024 * 1024)
        val plantCard = PlantStatusCardView(ctxPlant, LovelaceParser.parseCard(JSONObject("""{"type":"plant-status","entity":"plant.fern"}""")))
        attach(plantCard, 1280)
        drainMain { (plantCard.shownPictureForTests?.width ?: 0) >= 1280 }
        assertEquals("plant banner gets full color while budget allows", Bitmap.Config.ARGB_8888, plantCard.shownPictureForTests!!.config)

        // mini-media-player full-cover gets full color when budget allows.
        val storeMmp = EntityStore().apply {
            putLocal(EntityState("media_player.lr", "playing", mapOf("entity_picture" to "/local/grad.png", "media_title" to "Track")))
        }
        val ctxMmp = makeCtx(srv.address.port, storeMmp, budget = 16L * 1024 * 1024)
        val mmpCard = MiniMediaPlayerCardView(
            ctxMmp,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:mini-media-player","entity":"media_player.lr","artwork":"full-cover"}""")),
        )
        attach(mmpCard, 1280)
        drainMain { (mmpCard.shownArt?.width ?: 0) >= 1280 }
        assertEquals("full-cover gets full color while budget allows", Bitmap.Config.ARGB_8888, mmpCard.shownArt!!.config)

        // 2. Sharp edge pixels: drawn 1280 px bars preserve strong contrast between adjacent white/black stripes.
        val ctxEdge = makeCtx(srv.address.port, budget = 16L * 1024 * 1024)
        val edgeHost = LinearLayout(activity)
        MarkdownRenderer(ctxEdge).render(
            "![e](/local/edge.png)",
            edgeHost,
            sheet = MdSheet.parse("ha-markdown-element img { display: block; width: 100% }"),
        )
        attach(edgeHost, 1280)
        val edgeView = allViews(edgeHost).filterIsInstance<MdImageView>().single()
        drainMain { (edgeView.shownBitmapForTests?.width ?: 0) >= 1280 }
        val drawnEdge = Bitmap.createBitmap(1280, edgeView.height.coerceAtLeast(100), Bitmap.Config.ARGB_8888)
        edgeView.draw(Canvas(drawnEdge))
        var maxEdgeStep = 0
        for (x in 100 until 200) {
            val a = Color.red(drawnEdge.getPixel(x, drawnEdge.height / 2))
            val b = Color.red(drawnEdge.getPixel(x + 2, drawnEdge.height / 2))
            maxEdgeStep = maxOf(maxEdgeStep, abs(a - b))
        }
        assertTrue("drawn stripes preserve sharp high-contrast edges (maxEdgeStep=$maxEdgeStep)", maxEdgeStep >= 150)

        // 3. Tight 1 GB budget (8 MiB): two 1280x720 full-color headers cannot both stay ARGB_8888 (14 MiB > 8 MiB),
        // so BigPictures dims them to 16-bit RGB_565 rather than dropping sharpness.
        VitroImageCache.clear()
        val ctxTight = makeCtx(srv.address.port, budget = 8L * 1024 * 1024)
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val h1 = PictureHeaderFooterView(ctxTight, JSONObject("""{"type":"picture","image":"/local/grad.png"}"""))
        val h2 = PictureHeaderFooterView(ctxTight, JSONObject("""{"type":"picture","image":"/local/edge.png"}"""))
        col.addView(h1, LinearLayout.LayoutParams(1280, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(h2, LinearLayout.LayoutParams(1280, ViewGroup.LayoutParams.WRAP_CONTENT))
        attach(col, 1280)
        drainMain {
            h1.shownBitmapForTests?.width == 1280 && h2.shownBitmapForTests?.width == 1280 &&
                h1.shownBitmapForTests?.config == Bitmap.Config.RGB_565 && !ctxTight.session.bigPictures(activity).releasing
        }
        assertEquals(1280, h1.shownBitmapForTests!!.width)
        assertEquals(1280, h2.shownBitmapForTests!!.width)
        assertEquals("tight budget dims to 16-bit instead of dropping sharpness", Bitmap.Config.RGB_565, h1.shownBitmapForTests!!.config)
        assertTrue("budget respected (${ctxTight.session.bigPictures(activity).used})", ctxTight.session.bigPictures(activity).used <= 8L * 1024 * 1024)
    }

    @Test
    fun publicAndSignedInLoadsDoNotShareCacheEntries() {
        val secret = photoJpeg(300, 200)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/private.jpg") { ex ->
                if (ex.requestHeaders.getFirst("Authorization") == "Bearer tok") {
                    ex.responseHeaders.add("Content-Type", "image/jpeg")
                    ex.sendResponseHeaders(200, secret.size.toLong())
                    ex.responseBody.use { it.write(secret) }
                } else {
                    ex.sendResponseHeaders(403, -1)
                    ex.close()
                }
            }
            start()
        }
        server = srv
        val ctx = makeCtx(srv.address.port)
        var authed: Bitmap? = null
        var authedDone = false
        ctx.loadImage("/local/private.jpg", public = false) { bmp -> authed = bmp; authedDone = true }
        drainMain { authedDone }
        assertNotNull("signed-in load succeeds", authed)

        var pub: Bitmap? = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        var pubDone = false
        ctx.loadImage("/local/private.jpg", public = true) { bmp -> pub = bmp; pubDone = true }
        drainMain { pubDone }
        assertNull("public load must not reuse signed-in cache entry", pub)
        authedDone = false
        ctx.loadImage("/local/private.jpg#public", public = false) { authed = it; authedDone = true }
        drainMain { authedDone }
        assertNotNull(authed)
        pubDone = false
        ctx.loadImage("/local/private.jpg", public = true) { pub = it; pubDone = true }
        drainMain { pubDone }
        assertTrue(pubDone)
        assertNull("a URL fragment cannot change the access mode", pub)
    }

    @Test
    fun miniMediaPlayerReleasesBudgetAndSharpEntryWhenArtClearedOrReplacementFails() {
        val wide = photoJpeg(1920, 1080)
        val missingGate = CountDownLatch(1)
        val missingStarted = CountDownLatch(1)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/mmp1.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide.size.toLong())
                ex.responseBody.use { it.write(wide) }
            }
            createContext("/local/mmp-missing.jpg") { ex ->
                missingStarted.countDown()
                missingGate.await(10, TimeUnit.SECONDS)
                ex.sendResponseHeaders(404, -1)
                ex.close()
            }
            start()
        }
        server = srv
        val playing1 = EntityState("media_player.lr", "playing", mapOf("entity_picture" to "/local/mmp1.jpg", "media_title" to "Track 1"))
        val store = EntityStore().apply { putLocal(playing1) }
        val ctx = makeCtx(srv.address.port, store)
        val card = MiniMediaPlayerCardView(
            ctx,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:mini-media-player","entity":"media_player.lr","artwork":"full-cover"}""")),
        )
        attach(card, 1280)
        drainMain { (card.shownArt?.width ?: 0) >= 1280 }
        val bmp1 = card.shownArt!!
        assertTrue(ctx.session.bigPictures(activity).used > 0L)

        // 1. Player turns off / artwork disappears: bitmap, BigPictures hold, and SharpPictures entry are released.
        store.putLocal(EntityState("media_player.lr", "off", emptyMap()))
        drainMain { card.shownArt == null }
        shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
        assertNull("art cleared when player off", card.shownArt)
        assertEquals("BigPictures hold released when art gone", 0L, ctx.session.bigPictures(activity).used)
        assertFalse("SharpPictures entry released when art gone", SharpPictures.isShown(bmp1))

        // 2. Reload, then switch to a missing replacement: old art stays while loading, then releases on failure.
        VitroImageCache.clear()
        store.putLocal(playing1)
        drainMain { (card.shownArt?.width ?: 0) >= 1280 }
        val bmp2 = card.shownArt!!
        assertTrue(ctx.session.bigPictures(activity).used > 0L)

        store.putLocal(EntityState("media_player.lr", "playing", mapOf("entity_picture" to "/local/mmp-missing.jpg", "media_title" to "Track 2")))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("replacement request started", missingStarted.await(5, TimeUnit.SECONDS))
        assertTrue("old art stays while replacement loads", card.shownArt === bmp2 && !bmp2.isRecycled)

        assertEquals("old art is charged until the replacement arrives", 2L * bmp2.allocationByteCount, ctx.session.bigPictures(activity).used)
        missingGate.countDown()
        drainMain { card.shownArt == null }
        shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
        assertNull("art dropped when replacement fails", card.shownArt)
        assertEquals("BigPictures hold released on replacement failure", 0L, ctx.session.bigPictures(activity).used)
        assertFalse("SharpPictures entry released on replacement failure", SharpPictures.isShown(bmp2))
    }

    @Test
    fun resizeDuringFirstLoadTriggersSharperDecodeOnArrival() {
        val wide = photoJpeg(1920, 1080)
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        var calls = 0
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/grow.jpg") { ex ->
                if (++calls == 1) {
                    firstStarted.countDown()
                    releaseFirst.await(10, TimeUnit.SECONDS)
                }
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide.size.toLong())
                ex.responseBody.use { it.write(wide) }
            }
            start()
        }
        server = srv
        val dm = activity.resources.displayMetrics
        val oldD = dm.density
        val oldW = dm.widthPixels
        val oldH = dm.heightPixels
        dm.density = 2f
        dm.widthPixels = 1600
        dm.heightPixels = 1600
        try {
            val ctx = makeCtx(srv.address.port)
            val cover = MediaCover(ctx)
            // Start paused: 240 dp * 2 = 480 px square -> 16:9 covers at 896x504 (> 720 px).
            cover.bind(EntityState("media_player.hi_fi", "paused", mapOf("entity_picture" to "/local/grow.jpg")))
            attach(cover, 1280, cover.boxHeight)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("first load started", firstStarted.await(5, TimeUnit.SECONDS))

            // Switch to playing while first load is in flight: tile grows to 320 dp * 2 = 640 px -> needs 1152x648.
            cover.bind(EntityState("media_player.hi_fi", "playing", mapOf("entity_picture" to "/local/grow.jpg")))
            cover.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(cover.boxHeight, View.MeasureSpec.EXACTLY))
            cover.layout(0, 0, 1280, cover.boxHeight)
            shadowOf(Looper.getMainLooper()).idle()

            releaseFirst.countDown()
            drainMain { (cover.shownBitmapForTests?.width ?: 0) >= 1152 }
            assertEquals("arriving smaller copy upgrades to playing box size", 1152, cover.shownBitmapForTests!!.width)
            assertEquals(648, cover.shownBitmapForTests!!.height)
        } finally {
            dm.density = oldD
            dm.widthPixels = oldW
            dm.heightPixels = oldH
        }
    }

    private fun button(ctx: VitroCardContext, size: String? = null, icon: String? = null): CustomButtonCardView {
        val json = JSONObject("""{"type":"custom:button-card","entity":"light.one","show_name":false,
            "styles":{"card":[{"border":"none"},{"padding":"0px"},{"height":"360px"}]}}""")
        if (size != null) json.getJSONObject("styles").getJSONArray("card")
            .put(JSONObject().put("background-image", "url(/wide)")).put(JSONObject().put("background-size", size))
        if (icon != null) json.put("show_entity_picture", true).put("entity_picture", "/wide").put("size", icon)
        return CustomButtonCardView(ctx, LovelaceParser.parseCard(json))
    }

    private fun backgroundOf(button: CustomButtonCardView): Bitmap? {
        val bg = button.getChildAt(0).background
        return (((bg as? LayerDrawable)?.getDrawable(0) ?: bg) as? CardPictureDrawable)?.bitmap
    }

    private fun entityOf(button: CustomButtonCardView): Bitmap? =
        allViews(button).filterIsInstance<ImageView>().mapNotNull { (it.drawable as? BitmapDrawable)?.bitmap }.firstOrNull()

    @Test fun buttonBackgroundColorAtOneX() = checkButtonColor(1f)

    @Test @Config(qualifiers = "w854dp-h534dp-hdpi")
    fun buttonBackgroundColorAtOneAndAHalfX() = checkButtonColor(1.5f)

    private fun checkButtonColor(density: Float) {
        // Larger than FEW_PX so the decoder could reduce an opaque image to 16 bits.
        val sky = photoJpeg(1320, 744, Color.rgb(6, 10, 19), Color.rgb(52, 74, 109))
        val glass = translucentPng(1320, 744)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val opaque = ex.requestURI.path == "/sky"
                val bytes = if (opaque) sky else glass
                ex.responseHeaders.add("Content-Type", if (opaque) "image/jpeg" else "image/png")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            start()
        }
        server = srv
        val ctx = makeCtx(srv.address.port)
        assertEquals(density, ctx.dp, 0.001f)
        // At 1.5x, test both a 330 physical pixel tile and the 495 px box for 330 CSS px.
        for (width in setOf(330, (330 * ctx.dp).toInt())) for (source in listOf("sky", "glass")) {
            val json = JSONObject("""{"type":"custom:button-card","show_name":false,"show_icon":false,
                "styles":{"card":[{"border":"none"},{"border-radius":"0px"},{"height":"100px"},
                {"background":"url(/$source)"},{"background-size":"100% auto"}]}}""")
            val card = CustomButtonCardView(ctx, LovelaceParser.parseCard(json))
            attach(card, width)
            drainMain(true) { backgroundOf(card) != null }
            val bmp = requireNotNull(backgroundOf(card))
            assertEquals("$source at $width px", Bitmap.Config.ARGB_8888, bmp.config)
            assertEquals(if (source == "sky") 255 else 128, Color.alpha(bmp.getPixel(bmp.width / 2, bmp.height / 2)))
        }
    }

    @Test fun defaultButtonBackgroundKeepsItsColorOnATightPage() {
        val ctx = photoServer(budget = 1024)
        val card = CustomButtonCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:button-card",
            "styles":{"card":[{"background":"url(/square)"},{"height":"100px"}]}}""")))
        attach(card, 330)
        drainMain(true) { backgroundOf(card) != null }
        val bitmap = requireNotNull(backgroundOf(card))
        assertEquals(512, bitmap.width)
        assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)
        assertEquals(0L, ctx.session.bigPictures(activity).used)
    }

    @Test fun smallButtonRecoversColorAfterAReadBeforeLayout() {
        val ctx = photoServer()
        val card = CustomButtonCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:button-card",
            "styles":{"card":[{"background":"url(/square)"},{"height":"100px"},{"background-size":"100% auto"}]}}""")))
        drainMain(true) { backgroundOf(card) != null }
        val before = requireNotNull(backgroundOf(card))
        assertEquals(0, card.width)
        assertEquals(512, before.width)
        attach(card, 330)
        drainMain(true) { backgroundOf(card)?.config == Bitmap.Config.ARGB_8888 }
        val after = requireNotNull(backgroundOf(card))
        assertEquals(before.width, after.width)
        assertEquals(Bitmap.Config.ARGB_8888, after.config)
    }

    private fun borderedButton(ctx: VitroCardContext) = CustomButtonCardView(ctx, LovelaceParser.parseCard(
        JSONObject("""{"type":"custom:button-card","entity":"light.one","show_name":false,
            "styles":{"card":[{"border":"1px solid red"},{"border-width":"4px 32px 8px 96px"},
            {"height":"360px"},{"background":"url(/wide)"},{"background-size":"cover"}]},
            "state":[{"value":"on","styles":{"card":[{"border-width":"0px"}]}}]}"""),
    ))

    @Test fun buttonBackgroundGrowsWhenOnlyTheBorderChanges() {
        val ctx = photoServer()
        ctx.store.putLocal(EntityState("light.one", "off", emptyMap()))
        val card = borderedButton(ctx)
        attach(card, 1152)
        drainMain(true) { backgroundOf(card) != null }
        assertEquals(1024, backgroundOf(card)?.width)
        ctx.store.putLocal(EntityState("light.one", "on", emptyMap()))
        drainMain(true) { backgroundOf(card)?.width == 1152 }
        assertEquals(1152, backgroundOf(card)?.width)
    }

    @Test fun buttonBackgroundsUseThePaddingBoxAndShareOnePageCharge() {
        val ctx = photoServer()
        val host = FrameLayout(activity)
        val a = borderedButton(ctx)
        val b = button(ctx, "100% auto")
        host.addView(a)
        host.addView(b, 1024, ViewGroup.LayoutParams.WRAP_CONTENT)
        attach(host, 1152)
        drainMain(true) { backgroundOf(a) != null && backgroundOf(b) != null }
        val first = requireNotNull(backgroundOf(a))
        assertEquals("1152 minus 96 left and 32 right", 1024, first.width)
        assertTrue(first === backgroundOf(b))
        assertEquals("one bitmap plus its GPU copy", 2L * first.allocationByteCount, ctx.session.bigPictures(activity).used)
        for ((size, expected) in listOf("contain" to 640, "75%" to 896, "auto 150%" to 960, "25% 150%" to 960)) {
            val v = button(ctx, size)
            attach(v, 1152)
            drainMain(true) { backgroundOf(v) != null }
            assertEquals(size, expected, backgroundOf(v)?.width)
        }
    }

    @Test fun picturePaddingSurroundsTheImageAndSizesTheRow() {
        val ctx = photoServer()
        for ((url, height) in listOf("/square" to 200, "/panorama" to 100)) {
            val json = JSONObject("""{"type":"custom:button-card","show_name":false,"show_entity_picture":true,
                "entity_picture":"$url","size":"200px","styles":{"card":[{"border":"none"},{"padding":"0px"}],
                "entity_picture":[{"padding":"20px"}]}}""")
            val card = CustomButtonCardView(ctx, LovelaceParser.parseCard(json))
            attach(card, 400)
            drainMain(true) { entityOf(card) != null }
            assertNotNull(entityOf(card))
            val picture = allViews(card).filterIsInstance<ImageView>().single { it.isShown }
            assertEquals(200, picture.width - picture.paddingLeft - picture.paddingRight)
            assertEquals(height, picture.height - picture.paddingTop - picture.paddingBottom)
            assertEquals(240, picture.width)
            assertEquals(80, picture.left)
            assertEquals(height + 40, picture.height)
            assertEquals(height + 40, card.height)
            assertEquals(height + 40f, card.exactHeightPx, 0.001f)
        }
    }

    @Test @Config(qualifiers = "w854dp-h534dp-hdpi")
    fun fixedButtonCentersThePaddedPictureInTheCell() {
        val ctx = photoServer()
        val json = JSONObject("""{"type":"custom:button-card","show_name":false,"show_entity_picture":true,
            "entity_picture":"/square","styles":{"card":[{"height":"160px"},{"border":"none"},{"padding":"0px"}],
            "img_cell":[{"padding":"0px 20px"}],"entity_picture":[{"width":"200px"},{"padding":"10px 5% 30px 10%"}]}}""")
        val card = CustomButtonCardView(ctx, LovelaceParser.parseCard(json))
        attach(card, 600)
        drainMain(true) { entityOf(card) != null }
        assertNotNull(entityOf(card))
        val picture = allViews(card).filterIsInstance<ImageView>().single { it.isShown }
        // Checked in a browser: the cell is as wide as the card plus its own padding (440 CSS px), and the picture is
        // absolute in a card with a height, so its padding in % is of all 440. The 240 CSS px tall picture overflows symmetrically.
        assertEquals(66, picture.paddingLeft)
        assertEquals(33, picture.paddingRight)
        assertEquals(399, picture.width)
        assertEquals(360, picture.height)
        assertEquals(131, picture.left)
        assertEquals(-60, picture.top)
        assertEquals(240, card.height)
    }

    @Test fun entityPictureStaysUntilTheNewStateAnswersAndClearsWithTheUrl() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val ctx = photoServer { path ->
            if (path == "/tall") {
                started.countDown()
                release.await(30, TimeUnit.SECONDS)
            }
        }
        fun picture(url: String?) = ctx.store.putLocal(EntityState("light.one", "on",
            if (url == null) emptyMap() else mapOf("entity_picture" to url)))
        picture("/wide")
        val json = JSONObject("""{"type":"custom:button-card","entity":"light.one","show_entity_picture":true,
            "show_name":false,"size":"100%","styles":{"card":[{"border":"none"},{"padding":"0px"},{"height":"360px"}]}}""")
        val card = CustomButtonCardView(ctx, LovelaceParser.parseCard(json))
        attach(card, 896)
        drainMain(true) { entityOf(card) != null }
        val first = requireNotNull(entityOf(card))
        try {
            picture("/tall")
            drainMain { started.count == 0L }
            assertEquals("replacement requested", 0L, started.count)
            assertTrue("last picture while the new URL loads", first === entityOf(card))
        } finally {
            release.countDown()
        }
        drainMain(true) { entityOf(card)?.let { it.height > it.width } == true }
        assertTrue(requireNotNull(entityOf(card)).height > first.height)
        picture(null)
        drainMain(true) { entityOf(card) == null }
        assertNull(entityOf(card))
        assertEquals(0L, ctx.session.bigPictures(activity).used)
    }

    @Test fun aHiddenButtonOnlyFetchesTheLatestPictureAtItsIconSizeOnReturn() {
        val asked = CopyOnWriteArrayList<String>()
        val ctx = photoServer { asked += it }
        fun picture(path: String) {
            ctx.store.putLocal(EntityState("light.one", "on", mapOf("entity_picture" to path)))
            shadowOf(Looper.getMainLooper()).idle()
        }
        picture("/wide")
        val card = CustomButtonCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:button-card",
            "entity":"light.one","show_entity_picture":true,"show_name":false,"size":"48px"}""")))
        attach(card, 320, 160)
        drainMain(true) { entityOf(card) != null }
        val previous = checkNotNull(entityOf(card))
        asked.clear()
        val tab = card.parent as View
        tab.visibility = View.GONE
        repeat(8) { picture("/old$it") }
        picture("/square")
        assertTrue(asked.isEmpty())
        tab.visibility = View.VISIBLE
        tab.viewTreeObserver.dispatchOnPreDraw()
        assertTrue(entityOf(card) === previous)
        drainMain(true) { entityOf(card) !== previous && VitroCardContext.pendingImageLoads.get() == 0 }
        assertEquals(listOf("/square"), asked.toList())
        assertEquals("512 px read for a 48 px icon", 64, entityOf(card)?.width)
        assertEquals(0L, ctx.session.bigPictures(activity).used)
    }

    /** Its shape is known before the card is laid out again: that alone must not read it a second time, with a height of its own or not. */
    @Test fun aButtonPictureIsReadOnceAsItsShapeArrives() {
        for (path in listOf("/wide", "/tall")) for ((size, style) in listOf("300px" to "", "100px" to ""","styles":{"entity_picture":[{"height":"100px"}]}""")) {
            val asked = CopyOnWriteArrayList<String>()
            val ctx = photoServer { asked += it }
            ctx.store.putLocal(EntityState("light.one", "on", mapOf("entity_picture" to path)))
            val card = CustomButtonCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:button-card",
                "entity":"light.one","show_entity_picture":true,"show_name":false,"size":"$size"$style}""")))
            attach(card, 640)
            drainMain(true) { entityOf(card) != null }
            // The new shape, and no layout yet.
            allViews(card).filterIsInstance<ButtonCardPicture.Entity>().single().run { layout(left, top, right, bottom) }
            drainMain(true) { VitroCardContext.pendingImageLoads.get() == 0 }
            attach(card.also { (it.parent as ViewGroup).removeView(it) }, 640)
            repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS); Thread.sleep(20) }
            assertEquals("$path $style", listOf(path), asked.toList())
        }
    }

    @Test fun buttonEntityPicturesUseTheirOwnWidthAndSmallOnesStaySmall() {
        val ctx = photoServer()
        val large = button(ctx, icon = "100%")
        attach(large, 1152)
        drainMain(true) { entityOf(large) != null }
        assertEquals(1152, entityOf(large)?.width)
        assertTrue(ctx.session.bigPictures(activity).used > 0L)
        val tiny = button(ctx, icon = "48px")
        attach(tiny, 1152)
        drainMain(true) { entityOf(tiny) != null }
        assertTrue(requireNotNull(entityOf(tiny)).width in 48..96)
        assertEquals(0L, ctx.session.bigPictures(activity).used)
    }

    private fun photoServer(budget: Long = 16L * 1024 * 1024, onRequest: (String) -> Unit = {}): VitroCardContext {
        val wide = photoJpeg(1920, 1080)
        val tall = photoJpeg(1080, 1920)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                onRequest(ex.requestURI.path)
                val bytes = when (ex.requestURI.path) {
                    "/square" -> photoJpeg(512, 512)
                    "/panorama" -> photoJpeg(512, 256)
                    "/tall" -> tall
                    else -> wide
                }
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            start()
        }
        server = srv
        return makeCtx(srv.address.port, budget = budget)
    }

    @Test fun inlineNaturalPictureSharpensWhenOnlyTheWidthChanges() {
        val host = LinearLayout(activity)
        MarkdownRenderer(photoServer()).render("photo ![wide](/wide)", host)
        attach(host, 640, 780)
        val tv = allViews(host).filterIsInstance<TextView>().single()
        val span = (tv.text as Spanned).getSpans(0, tv.text.length, MdImageSpan::class.java).single()
        drainMain { span.picture.bitmap != null }
        assertEquals(640, span.picture.bitmap!!.width)
        fun resize(width: Int) {
            tv.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY))
            tv.layout(0, 0, width, 780)
        }
        resize(640)
        val before = System.nanoTime()
        resize(1152)
        assertTrue("width alone starts a sharper read", ImageLoads.startedSince(before) > 0)
        drainMain { (span.picture.bitmap?.width ?: 0) >= 1152 }
        assertEquals(1152, span.picture.bitmap!!.width)
    }

    @Test fun aHeaderReservesTheLandscapePixelsBeforeDecode() {
        val ctx = photoServer(16L * 1024 * 1024)
        val view = View(activity)
        attach(view, 700, 200)
        val box = PictureBox(700, 0, false, 1280, maxPixels = BigPictures.MAX_CARD_PIXELS)
        val owner = SizedPicture(ctx, view) { box }
        val other = SizedPicture(ctx, view) { box }
        owner.load("/wide") {}
        val pictures = owner.picturesForTests
        assertFalse("no worst-case charge before bounds", pictures.isReserved(owner))
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!pictures.isReserved(owner) && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).runOneTask()
            Thread.sleep(1)
        }
        assertTrue(pictures.isReserved(owner))
        val spare = (8L shl 20) - 704 * 396 * 4
        assertTrue("charge matches the landscape bitmap", pictures.canTakeFull(other, null, spare))
        assertFalse("one more byte will not fit", pictures.canTakeFull(other, null, spare + 1))
        drainMain { !pictures.isReserved(owner) }
    }

    @Test fun resizeWaitsForTheRunningBrighten() {
        val ctx = photoServer()
        val view = View(activity)
        attach(view, 704, 396)
        var box = PictureBox(704, 396, true, 1280)
        val owner = SizedPicture(ctx, view) { box }
        var shown: Bitmap? = null
        owner.load("/wide") { shown = it }
        drainMain { shown != null }
        var done = false
        assertTrue(owner.readAgain { _, _ -> done = true })
        box = PictureBox(1280, 720, true, 1280)
        assertFalse("can't start another read", owner.due())
        owner.sharpen()
        assertTrue(owner.picturesForTests.isReserved(owner))
        drainMain { done }
        assertTrue(done)
        assertTrue("resize is due once the previous answer arrives", owner.due())
    }

    @Test fun aFullColorReadReservesItsReplacementUntilDelivery() {
        val ctx = photoServer()
        val view = View(activity)
        attach(view, 896, 504)
        val owner = SizedPicture(ctx, view) { PictureBox(896, 504, true, 1280) }
        var shown: Bitmap? = null
        owner.load("/wide") { shown = it }
        drainMain { shown != null }
        val pictures = owner.picturesForTests
        var done = false
        assertTrue(owner.readAgain { _, _ -> done = true })
        assertTrue("replacement in flight", pictures.isReserved(owner))
        drainMain { done }
        assertTrue(done)
        assertFalse(pictures.isReserved(owner))
    }

    @Test fun lateAnswerDoesNotClaimTheLargerBox() {
        val ctx = photoServer(16L * 1024 * 1024)
        val view = View(activity)
        attach(view, 704, 396)
        var box = PictureBox(704, 396, true, 1280)
        val owner = SizedPicture(ctx, view) { box }
        val other = SizedPicture(ctx, view) { box }
        var allowed: Boolean? = null
        owner.load("/wide") {
            if (allowed == null) {
                val key = VitroImageCache.accessKey(ctx.absoluteUrl("/wide")!!, false) + "|" + box
                assertEquals(Bitmap.Config.ARGB_8888, it?.config)
                allowed = owner.picturesForTests.canTakeFull(other, key, 8L * 1024 * 1024)
            }
        }
        box = PictureBox(1280, 720, true, 1280)
        drainMain { allowed != null }
        assertEquals(false, allowed)
    }

    @Test fun offscreenPhotoCopiesUseTheSameDepthAsThumbnails() {
        val wide = photoJpeg(1408, 792)
        val full = ImageBody.decodeBytes(wide, fullColor = true, maxDim = 704)!!
        val copy = SizedPicture.shrink(full, 352, 198)
        assertTrue("source is still displayed", !full.isRecycled)
        assertEquals(Bitmap.Config.RGB_565, copy.config)
        assertEquals(352 * 198 * 2, copy.allocationByteCount)
        val transparent = Bitmap.createBitmap(704, 396, Bitmap.Config.ARGB_8888)
        assertEquals(Bitmap.Config.ARGB_8888, SizedPicture.shrink(transparent, 352, 198).config)
    }

    @Test fun lateSmallCopyKeepsItsOwnNaturalDimensions() {
        val ctx = photoServer()
        val view = View(activity)
        attach(view, 896, 504)
        val owner = SizedPicture(ctx, view) { PictureBox(896, 504, true, 1280) }
        var shown: Bitmap? = null
        owner.load("/wide") { shown = it }
        drainMain { shown != null }
        val gate = CountDownLatch(1)
        val shrink = SizedPicture.shrink
        var copy: Bitmap? = null
        SizedPicture.shrink = { bmp, w, h ->
            gate.await(10, TimeUnit.SECONDS)
            shrink(bmp, w, h).also { copy = it }
        }
        try {
            ReflectionHelpers.callInstanceMethod<Unit>(owner, "small", ReflectionHelpers.ClassParameter.from(Bitmap::class.java, shown!!))
            owner.load("/tall") { shown = it }
            drainMain { shown?.let { it.width < it.height } == true }
            gate.countDown()
            drainMain { !owner.picturesForTests.releasing }
            assertEquals(1920 to 1080, VitroImageCache.naturalSize(copy!!))
        } finally {
            gate.countDown()
            SizedPicture.shrink = shrink
        }
    }

    @Test
    fun markdownPictureClearsPaintShaderWhenBitmapChanges() {
        val pic = MdPicture(null)
        val bmp1 = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val bmp2 = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        pic.bitmap = bmp1
        pic.draw(Canvas(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)), activity, 0f, 0f, 16f, 16f, 0f)
        val paint = ReflectionHelpers.getField<Paint>(pic, "paint")
        assertNotNull("shader populated after draw", paint.shader)

        pic.bitmap = bmp2
        assertNull("paint.shader must clear when bitmap swaps", paint.shader)

        pic.draw(Canvas(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)), activity, 0f, 0f, 16f, 16f, 0f)
        assertNotNull(paint.shader)
        pic.bitmap = null
        assertNull("paint.shader must clear when bitmap cleared", paint.shader)
    }

    @Test
    fun firstLayoutReservesFullColorBudgetAcrossConcurrentLoads() {
        val wide = photoJpeg(1920, 1080)
        // ImagePool.LARGE = 2 workers run concurrently while all 4 cards call begin() synchronously on first layout.
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = java.util.concurrent.Executors.newCachedThreadPool()
            for (i in 0 until 4) {
                createContext("/local/conc$i.jpg") { ex ->
                    requests.incrementAndGet()
                    started.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    ex.responseHeaders.add("Content-Type", "image/jpeg")
                    ex.sendResponseHeaders(200, wide.size.toLong())
                    ex.responseBody.use { it.write(wide) }
                }
            }
            start()
        }
        server = srv
        // 8 MiB budget (1 GB panel): each 704x396 full-color picture costs 2.13 MiB, so at most 3 fit in full color.
        val budget = 8L * 1024 * 1024
        val ctx = makeCtx(srv.address.port, budget = budget)
        val origDimmer = SizedPicture.dimmer
        var dims = 0
        SizedPicture.dimmer = { bmp -> dims++; origDimmer(bmp) }
        try {
            val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val headers = List(4) { i ->
                PictureHeaderFooterView(ctx, JSONObject("""{"type":"picture","image":"/local/conc$i.jpg"}""")).also {
                    col.addView(it, LinearLayout.LayoutParams(700, 150))
                }
            }
            attach(col, 700, 800)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("concurrent loads started", started.await(5, TimeUnit.SECONDS))
            release.countDown()
            val reservations = ReflectionHelpers.getField<Map<SizedPicture, *>>(ctx.session.bigPictures(activity), "reserved")
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (reservations.isEmpty() && requests.get() <= 4 && System.nanoTime() < end) {
                shadowOf(Looper.getMainLooper()).runOneTask()
                Thread.sleep(1)
            }
            assertTrue("the header reserved before the first answer", reservations.isNotEmpty())
            drainMain(advanceClock = true) {
                headers.all { it.shownBitmapForTests?.width == 704 } &&
                    headers.count { it.shownBitmapForTests?.config == Bitmap.Config.ARGB_8888 } == 3 &&
                    !ctx.session.bigPictures(activity).releasing
            }
            assertTrue(headers.all { it.shownBitmapForTests?.width == 704 })

            assertEquals("one body per card", 4, requests.get())
            assertEquals("in-flight reservation avoids decoding 4th in full color only to dim it", 0, dims)
            assertEquals("3 stay full color ARGB_8888", 3, headers.count { it.shownBitmapForTests?.config == Bitmap.Config.ARGB_8888 })
            assertEquals("4th decodes directly in 16-bit RGB_565", 1, headers.count { it.shownBitmapForTests?.config == Bitmap.Config.RGB_565 })
            assertTrue("budget respected (${ctx.session.bigPictures(activity).used})", ctx.session.bigPictures(activity).used <= budget)
        } finally {
            SizedPicture.dimmer = origDimmer
        }
    }

    @Test
    fun usualSizeCoversRecoverFullColorAfterScrollAndBudgetReliefAndSettle() {
        // 640x640 opaque gradient PNGs: usual size IS 640x640 (1.56 MiB ARGB_8888 -> 3.12 MiB cost -> at most 2 fit in 8 MiB).
        val pngs = List(5) { idx ->
            val bmp = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
            val px = IntArray(640 * 640) { i ->
                val x = i % 640
                Color.rgb((10 + idx * 12 + x / 10).coerceAtMost(255), (20 + x / 8).coerceAtMost(255), (40 + x / 5).coerceAtMost(255))
            }
            bmp.setPixels(px, 0, 640, 0, 0, 640, 640)
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        val fetches = IntArray(pngs.size)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            for (i in pngs.indices) {
                createContext("/local/u$i.png") { ex ->
                    synchronized(fetches) { fetches[i]++ }
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, pngs[i].size.toLong())
                    ex.responseBody.use { it.write(pngs[i]) }
                }
            }
            start()
        }
        server = srv
        val since = System.nanoTime()
        val budget = 8L * 1024 * 1024
        val ctx = makeCtx(srv.address.port, budget = budget)
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val slots = List(5) { FrameLayout(activity) }
        val views = List(5) { i ->
            PictureHeaderFooterView(ctx, JSONObject("""{"type":"picture","image":"/local/u$i.png"}""")).also {
                slots[i].addView(it, FrameLayout.LayoutParams(640, 640))
                col.addView(slots[i], LinearLayout.LayoutParams(640, 640))
            }
        }
        val scroll = android.widget.ScrollView(activity).apply { addView(col) }
        activity.setContentView(scroll)
        scroll.rootView.run {
            measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layout(0, 0, 640, 800)
        }
        val pictures = ctx.session.bigPictures(activity)
        drainMain { views.all { it.shownBitmapForTests != null } && ImageLoads.startedSince(since) == 0 && !pictures.releasing }
        // Let any initial BigPictures.soon() settle before checking for steady-state oscillation.
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
        drainMain(advanceClock = true) {
            views.count { it.shownBitmapForTests?.config == Bitmap.Config.ARGB_8888 } == 2 &&
                ImageLoads.startedSince(since) == 0 &&
                !pictures.releasing
        }
        assertEquals("first 2 fit in full color", 2, views.count { it.shownBitmapForTests?.config == Bitmap.Config.ARGB_8888 })
        assertTrue("budget respected", pictures.used <= budget)

        // Settled page over budget must not upgrade and dim in circles.
        val beforeFetches = synchronized(fetches) { fetches.toList() }
        assertEquals("initial load fetches each cover once", listOf(1, 1, 1, 1, 1), beforeFetches)
        repeat(10) {
            ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
            shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
        }
        val afterFetches = synchronized(fetches) { fetches.toList() }
        assertEquals("settled over-budget covers must not loop decodes", beforeFetches, afterFetches)

        // Scroll card 0 far off screen (> 1.5 screens = 1200 px) so small() drops it to 16-bit, then scroll back.
        scroll.scrollTo(0, 3 * 640)
        ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
        val endAway = System.currentTimeMillis() + 10_000
        while ((views[0].shownBitmapForTests?.config != Bitmap.Config.RGB_565 || pictures.releasing) && System.currentTimeMillis() < endAway) {
            shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertEquals("scrolled-away usual-size cover drops to 16-bit", Bitmap.Config.RGB_565, views[0].shownBitmapForTests?.config)

        // Scroll back to top: card 0 must recover full color ARGB_8888 once back on screen.
        scroll.scrollTo(0, 0)
        ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
        val endBack = System.currentTimeMillis() + 10_000
        while ((views[0].shownBitmapForTests?.config != Bitmap.Config.ARGB_8888 || pictures.releasing) && System.currentTimeMillis() < endBack) {
            shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertEquals("usual-size cover recovers full color on scroll back", Bitmap.Config.ARGB_8888, views[0].shownBitmapForTests?.config)

        // Removing the first 2 full-color cards frees budget so card 2 (which loaded 16-bit while full) upgrades to ARGB_8888.
        col.removeView(slots[0])
        col.removeView(slots[1])
        val endFree = System.currentTimeMillis() + 10_000
        while (views[2].shownBitmapForTests?.config != Bitmap.Config.ARGB_8888 && System.currentTimeMillis() < endFree) {
            shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertEquals("cover loaded 16-bit while budget full upgrades once room opens", Bitmap.Config.ARGB_8888, views[2].shownBitmapForTests?.config)
    }

    @Test
    fun offScreenPrefetchNeverStealsFullColorFromVisibleCover() {
        val pngs = List(5) { idx ->
            val bmp = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
            val px = IntArray(640 * 640) { i ->
                val x = i % 640
                Color.rgb((10 + idx * 12 + x / 10).coerceAtMost(255), (20 + x / 8).coerceAtMost(255), (40 + x / 5).coerceAtMost(255))
            }
            bmp.setPixels(px, 0, 640, 0, 0, 640, 640)
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        // 1. Tight 8 MiB budget (fits 2 of 5 covers): hold visible card 0's first response until card 1 (visible) and
        //    any already-started concurrent loads finish. Off-screen card 2 must wait for card 0's budget decision so
        //    card 0 gets full color on its first fetch without a second download or dimming card 2.
        val tightFetches = IntArray(pngs.size)
        val u0Started = CountDownLatch(1)
        val releaseU0 = CountDownLatch(1)
        val tightPool = java.util.concurrent.Executors.newCachedThreadPool()
        val tightSrv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = tightPool
            for (i in pngs.indices) {
                createContext("/local/race$i.png") { ex ->
                    val count = synchronized(tightFetches) { ++tightFetches[i] }
                    if (i == 0 && count == 1) {
                        u0Started.countDown()
                        releaseU0.await(10, TimeUnit.SECONDS)
                    }
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, pngs[i].size.toLong())
                    ex.responseBody.use { it.write(pngs[i]) }
                }
            }
            start()
        }
        server = tightSrv
        val origDimmer = SizedPicture.dimmer
        var dims = 0
        SizedPicture.dimmer = { bmp -> dims++; origDimmer(bmp) }
        val roomyPool = java.util.concurrent.Executors.newCachedThreadPool()
        try {
            val sinceTight = System.nanoTime()
            val tightBudget = 8L * 1024 * 1024
            val tightCtx = makeCtx(tightSrv.address.port, budget = tightBudget)
            val tightCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val tightSlots = List(5) { FrameLayout(activity) }
            val tightViews = List(5) { i ->
                PictureHeaderFooterView(tightCtx, JSONObject("""{"type":"picture","image":"/local/race$i.png"}""")).also {
                    tightSlots[i].addView(it, FrameLayout.LayoutParams(640, 640))
                    tightCol.addView(tightSlots[i], LinearLayout.LayoutParams(640, 640))
                }
            }
            val tightScroll = android.widget.ScrollView(activity).apply { addView(tightCol) }
            activity.setContentView(tightScroll)
            tightScroll.rootView.run {
                measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                layout(0, 0, 640, 800)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("visible cover 0 started fetching", u0Started.await(5, TimeUnit.SECONDS))
            // Wait deterministically until every other started load finishes (leaving only held card 0 in flight;
            // a cold sized load holds both its ShapeFirst and PictureDelivery entries in ImageLoads).
            // Without visible-first deferral, off-screen card 2 races ahead here and steals the second full-color slot.
            drainMain {
                tightViews[1].shownBitmapForTests != null &&
                    tightViews[3].shownBitmapForTests != null &&
                    tightViews[4].shownBitmapForTests != null &&
                    ImageLoads.startedSince(sinceTight) == 2
            }
            assertTrue(
                "other covers settled while cover 0 waited: bitmaps=${tightViews.map { it.shownBitmapForTests?.config }} fetches=${synchronized(tightFetches) { tightFetches.toList() }} loads=${ImageLoads.describe()}",
                tightViews[1].shownBitmapForTests != null &&
                    tightViews[3].shownBitmapForTests != null &&
                    tightViews[4].shownBitmapForTests != null &&
                    ImageLoads.startedSince(sinceTight) == 2,
            )
            releaseU0.countDown()
            val tightPictures = tightCtx.session.bigPictures(activity)
            drainMain(advanceClock = true) {
                tightViews.all { it.shownBitmapForTests != null } &&
                    ImageLoads.startedSince(sinceTight) == 0 &&
                    !tightPictures.releasing
            }
            shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
            drainMain(advanceClock = true) { ImageLoads.startedSince(sinceTight) == 0 && !tightPictures.releasing }
            assertEquals("visible covers keep full color without a second fetch", listOf(1, 1, 1, 1, 1), synchronized(tightFetches) { tightFetches.toList() })
            assertEquals("off-screen prefetch never decodes full color only to be dimmed", 0, dims)
            assertEquals(Bitmap.Config.ARGB_8888, tightViews[0].shownBitmapForTests?.config)
            assertEquals(Bitmap.Config.ARGB_8888, tightViews[1].shownBitmapForTests?.config)
            assertEquals(Bitmap.Config.RGB_565, tightViews[2].shownBitmapForTests?.config)

            // 2. Roomy 16 MiB budget (fits all 3 near covers): off-screen card 2 still prefetches in full color in one fetch
            //    once visible covers finish their budget decision.
            tightSrv.stop(0)
            VitroImageCache.clear()
            val roomyFetches = IntArray(pngs.size)
            val r0Started = CountDownLatch(1)
            val releaseR0 = CountDownLatch(1)
            val roomySrv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                executor = roomyPool
                for (i in pngs.indices) {
                    createContext("/local/roomy$i.png") { ex ->
                        val count = synchronized(roomyFetches) { ++roomyFetches[i] }
                        if (i == 0 && count == 1) {
                            r0Started.countDown()
                            releaseR0.await(10, TimeUnit.SECONDS)
                        }
                        ex.responseHeaders.add("Content-Type", "image/png")
                        ex.sendResponseHeaders(200, pngs[i].size.toLong())
                        ex.responseBody.use { it.write(pngs[i]) }
                    }
                }
                start()
            }
            server = roomySrv
            val sinceRoomy = System.nanoTime()
            val roomyCtx = makeCtx(roomySrv.address.port, budget = 16L * 1024 * 1024)
            val roomyCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val roomySlots = List(5) { FrameLayout(activity) }
            val roomyViews = List(5) { i ->
                PictureHeaderFooterView(roomyCtx, JSONObject("""{"type":"picture","image":"/local/roomy$i.png"}""")).also {
                    roomySlots[i].addView(it, FrameLayout.LayoutParams(640, 640))
                    roomyCol.addView(roomySlots[i], LinearLayout.LayoutParams(640, 640))
                }
            }
            val roomyScroll = android.widget.ScrollView(activity).apply { addView(roomyCol) }
            activity.setContentView(roomyScroll)
            roomyScroll.rootView.run {
                measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                layout(0, 0, 640, 800)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("roomy cover 0 started fetching", r0Started.await(5, TimeUnit.SECONDS))
            drainMain {
                roomyViews[1].shownBitmapForTests != null &&
                    roomyViews[3].shownBitmapForTests != null &&
                    roomyViews[4].shownBitmapForTests != null &&
                    ImageLoads.startedSince(sinceRoomy) == 2
            }
            assertTrue(
                "roomy other covers settled while cover 0 waited: bitmaps=${roomyViews.map { it.shownBitmapForTests?.config }} fetches=${synchronized(roomyFetches) { roomyFetches.toList() }} loads=${ImageLoads.describe()}",
                roomyViews[1].shownBitmapForTests != null &&
                    roomyViews[3].shownBitmapForTests != null &&
                    roomyViews[4].shownBitmapForTests != null &&
                    ImageLoads.startedSince(sinceRoomy) == 2,
            )
            releaseR0.countDown()
            val roomyPictures = roomyCtx.session.bigPictures(activity)
            drainMain(advanceClock = true) {
                roomyViews.all { it.shownBitmapForTests != null } &&
                    ImageLoads.startedSince(sinceRoomy) == 0 &&
                    !roomyPictures.releasing
            }
            assertEquals("roomy budget prefetches card 2 in full color with one fetch each", listOf(1, 1, 1, 1, 1), synchronized(roomyFetches) { roomyFetches.toList() })
            assertEquals(Bitmap.Config.ARGB_8888, roomyViews[0].shownBitmapForTests?.config)
            assertEquals(Bitmap.Config.ARGB_8888, roomyViews[1].shownBitmapForTests?.config)
            assertEquals(Bitmap.Config.ARGB_8888, roomyViews[2].shownBitmapForTests?.config)
        } finally {
            SizedPicture.dimmer = origDimmer
            tightPool.shutdownNow()
            roomyPool.shutdownNow()
        }
    }

    @Test
    fun failedDisconnectedOrStalledVisibleCoverNeverBlocksCoversBelowFold() {
        val pngs = List(5) { idx ->
            val bmp = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
            val px = IntArray(640 * 640) { i ->
                val x = i % 640
                Color.rgb((15 + idx * 12 + x / 10).coerceAtMost(255), (25 + x / 8).coerceAtMost(255), (45 + x / 5).coerceAtMost(255))
            }
            bmp.setPixels(px, 0, 640, 0, 0, 640, 640)
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        // (a) 404 refused & (b) 503 connection lost (PictureAsk waits for reconnect): off-screen cover 2 loads without scrolling.
        for ((tag, status) in listOf("refused" to 404, "offline" to 503)) {
            VitroImageCache.clear()
            val fetches = IntArray(pngs.size)
            val pool = java.util.concurrent.Executors.newCachedThreadPool()
            val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                executor = pool
                for (i in pngs.indices) {
                    createContext("/local/$tag$i.png") { ex ->
                        synchronized(fetches) { fetches[i]++ }
                        if (i == 0) {
                            ex.sendResponseHeaders(status, -1)
                            ex.close()
                        } else {
                            ex.responseHeaders.add("Content-Type", "image/png")
                            ex.sendResponseHeaders(200, pngs[i].size.toLong())
                            ex.responseBody.use { it.write(pngs[i]) }
                        }
                    }
                }
                start()
            }
            server = srv
            try {
                val since = System.nanoTime()
                val ctx = makeCtx(srv.address.port, budget = 8L * 1024 * 1024)
                val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                val slots = List(5) { FrameLayout(activity) }
                val views = List(5) { i ->
                    PictureHeaderFooterView(ctx, JSONObject("""{"type":"picture","image":"/local/$tag$i.png"}""")).also {
                        slots[i].addView(it, FrameLayout.LayoutParams(640, 640))
                        col.addView(slots[i], LinearLayout.LayoutParams(640, 640))
                    }
                }
                val scroll = android.widget.ScrollView(activity).apply { addView(col) }
                activity.setContentView(scroll)
                scroll.rootView.run {
                    measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                    layout(0, 0, 640, 800)
                }
                shadowOf(Looper.getMainLooper()).idle()
                drainMain {
                    views.drop(1).all { it.shownBitmapForTests != null } && ImageLoads.startedSince(since) == 0
                }
                assertEquals("$tag: cover 0 has no bitmap", null, views[0].shownBitmapForTests)
                assertEquals("$tag: cover 2 below fold loaded in full color without scrolling", Bitmap.Config.ARGB_8888, views[2].shownBitmapForTests?.config)
                assertEquals("$tag: each cover fetched once", listOf(1, 1, 1, 1, 1), synchronized(fetches) { fetches.toList() })
                if (status == 503) {
                    val waiting = ReflectionHelpers.getField<Set<*>>(ctx.session.picturesAgain, "waiting")
                    assertTrue("offline cover 0 stays queued in PicturesAgain for reconnect while cover 2 loaded", waiting.isNotEmpty())
                }
            } finally {
                srv.stop(0)
                pool.shutdownNow()
            }
        }

        // (c) Stalled visible cover (never answers yet): off-screen cover 2 wakes after DECIDE_MS without scrolling.
        VitroImageCache.clear()
        val stalledFetches = IntArray(pngs.size)
        val stallStarted = CountDownLatch(1)
        val releaseStall = CountDownLatch(1)
        val stallPool = java.util.concurrent.Executors.newCachedThreadPool()
        val stallSrv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = stallPool
            for (i in pngs.indices) {
                createContext("/local/stall$i.png") { ex ->
                    synchronized(stalledFetches) { stalledFetches[i]++ }
                    if (i == 0) {
                        stallStarted.countDown()
                        releaseStall.await(10, TimeUnit.SECONDS)
                    }
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, pngs[i].size.toLong())
                    ex.responseBody.use { it.write(pngs[i]) }
                }
            }
            start()
        }
        server = stallSrv
        val sinceStall = System.nanoTime()
        val stallCtx = makeCtx(stallSrv.address.port, budget = 8L * 1024 * 1024)
        try {
            val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val slots = List(5) { FrameLayout(activity) }
            val views = List(5) { i ->
                PictureHeaderFooterView(stallCtx, JSONObject("""{"type":"picture","image":"/local/stall$i.png"}""")).also {
                    slots[i].addView(it, FrameLayout.LayoutParams(640, 640))
                    col.addView(slots[i], LinearLayout.LayoutParams(640, 640))
                }
            }
            val scroll = android.widget.ScrollView(activity).apply { addView(col) }
            activity.setContentView(scroll)
            scroll.rootView.run {
                measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                layout(0, 0, 640, 800)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("stalled cover 0 started fetching", stallStarted.await(5, TimeUnit.SECONDS))
            drainMain {
                views[1].shownBitmapForTests != null &&
                    views[3].shownBitmapForTests != null &&
                    views[4].shownBitmapForTests != null &&
                    ImageLoads.startedSince(sinceStall) == 2
            }
            assertEquals("cover 2 waits while cover 0 is within DECIDE_MS", 0, synchronized(stalledFetches) { stalledFetches[2] })

            // Advance main clock past DECIDE_MS without scrolling: cover 2 must wake and load while cover 0 is still stalled.
            shadowOf(Looper.getMainLooper()).idleFor(BigPictures.DECIDE_MS + 50, TimeUnit.MILLISECONDS)
            drainMain { views[2].shownBitmapForTests != null && ImageLoads.startedSince(sinceStall) == 2 }
            assertEquals("cover 2 loaded after DECIDE_MS cap without scrolling", Bitmap.Config.ARGB_8888, views[2].shownBitmapForTests?.config)
            assertEquals("cover 0 still waiting on server", null, views[0].shownBitmapForTests)
        } finally {
            releaseStall.countDown()
            val stallPictures = stallCtx.session.bigPictures(activity)
            drainMain(advanceClock = true) { ImageLoads.startedSince(sinceStall) == 0 && !stallPictures.releasing }
            stallSrv.stop(0)
            stallPool.shutdownNow()
        }
    }

    @Test
    fun reboundOrDetachedVisibleCoverNeverBlocksCoversBelowFold() {
        val pngs = List(5) { idx ->
            val bmp = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
            val px = IntArray(640 * 640) { i ->
                val x = i % 640
                Color.rgb((20 + idx * 12 + x / 10).coerceAtMost(255), (30 + x / 8).coerceAtMost(255), (50 + x / 5).coerceAtMost(255))
            }
            bmp.setPixels(px, 0, 640, 0, 0, 640, 640)
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        // (a) Visible cover detached/removed mid-load: off-screen cover 2 wakes immediately without scrolling or waiting for DECIDE_MS.
        val detachFetches = IntArray(pngs.size)
        val detachStarted = CountDownLatch(1)
        val releaseDetach = CountDownLatch(1)
        val detachPool = java.util.concurrent.Executors.newCachedThreadPool()
        val detachSrv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = detachPool
            for (i in pngs.indices) {
                createContext("/local/detach$i.png") { ex ->
                    synchronized(detachFetches) { detachFetches[i]++ }
                    if (i == 0) {
                        detachStarted.countDown()
                        releaseDetach.await(10, TimeUnit.SECONDS)
                    }
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, pngs[i].size.toLong())
                    ex.responseBody.use { it.write(pngs[i]) }
                }
            }
            start()
        }
        server = detachSrv
        val sinceDetach = System.nanoTime()
        try {
            val ctx = makeCtx(detachSrv.address.port, budget = 8L * 1024 * 1024)
            val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val slots = List(5) { FrameLayout(activity) }
            val views = List(5) { i ->
                PictureHeaderFooterView(ctx, JSONObject("""{"type":"picture","image":"/local/detach$i.png"}""")).also {
                    slots[i].addView(it, FrameLayout.LayoutParams(640, 640))
                    col.addView(slots[i], LinearLayout.LayoutParams(640, 640))
                }
            }
            val scroll = android.widget.ScrollView(activity).apply { addView(col) }
            activity.setContentView(scroll)
            scroll.rootView.run {
                measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                layout(0, 0, 640, 800)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("cover 0 started fetching", detachStarted.await(5, TimeUnit.SECONDS))
            drainMain {
                views[1].shownBitmapForTests != null &&
                    views[3].shownBitmapForTests != null &&
                    views[4].shownBitmapForTests != null &&
                    ImageLoads.startedSince(sinceDetach) == 2
            }
            assertEquals("cover 2 deferred while cover 0 is attached and deciding", 0, synchronized(detachFetches) { detachFetches[2] })

            col.removeView(slots[0])
            drainMain { views[2].shownBitmapForTests != null }
            assertEquals("detaching cover 0 immediately wakes cover 2 in full color", Bitmap.Config.ARGB_8888, views[2].shownBitmapForTests?.config)
        } finally {
            releaseDetach.countDown()
            drainMain(advanceClock = true) { ImageLoads.startedSince(sinceDetach) == 0 }
            detachSrv.stop(0)
            detachPool.shutdownNow()
        }

        // (b) Visible cover URL changes mid-load: old stuck URL drops from deciding, new URL gets priority, and cover 2 loads without scrolling.
        VitroImageCache.clear()
        val rebindFetches = IntArray(pngs.size + 1) // index 5 = replacement URL for cover 0
        val oldStarted = CountDownLatch(1)
        val releaseOld = CountDownLatch(1)
        val rebindPool = java.util.concurrent.Executors.newCachedThreadPool()
        val rebindSrv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = rebindPool
            for (i in pngs.indices) {
                createContext("/local/rebind$i.png") { ex ->
                    synchronized(rebindFetches) { rebindFetches[i]++ }
                    if (i == 0) {
                        oldStarted.countDown()
                        releaseOld.await(10, TimeUnit.SECONDS)
                    }
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, pngs[i].size.toLong())
                    ex.responseBody.use { it.write(pngs[i]) }
                }
            }
            createContext("/local/rebind-new.png") { ex ->
                synchronized(rebindFetches) { rebindFetches[5]++ }
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, pngs[0].size.toLong())
                ex.responseBody.use { it.write(pngs[0]) }
            }
            start()
        }
        server = rebindSrv
        val sinceRebind = System.nanoTime()
        try {
            val ctx = makeCtx(rebindSrv.address.port, budget = 8L * 1024 * 1024)
            val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val slots = List(5) { FrameLayout(activity) }
            val views = List(5) { i ->
                PictureHeaderFooterView(ctx, JSONObject("""{"type":"picture","image":"/local/rebind$i.png"}""")).also {
                    slots[i].addView(it, FrameLayout.LayoutParams(640, 640))
                    col.addView(slots[i], LinearLayout.LayoutParams(640, 640))
                }
            }
            val scroll = android.widget.ScrollView(activity).apply { addView(col) }
            activity.setContentView(scroll)
            scroll.rootView.run {
                measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                layout(0, 0, 640, 800)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("old cover 0 URL started fetching", oldStarted.await(5, TimeUnit.SECONDS))
            drainMain {
                views[1].shownBitmapForTests != null &&
                    views[3].shownBitmapForTests != null &&
                    views[4].shownBitmapForTests != null &&
                    ImageLoads.startedSince(sinceRebind) == 2
            }
            assertEquals("cover 2 deferred while old cover 0 URL is deciding", 0, synchronized(rebindFetches) { rebindFetches[2] })

            var reboundBitmap: Bitmap? = null
            ReflectionHelpers.getField<SizedPicture>(views[0], "sized").load("/local/rebind-new.png") { reboundBitmap = it }
            drainMain { reboundBitmap != null && views[2].shownBitmapForTests != null }
            assertEquals("replacement visible cover gets full color", Bitmap.Config.ARGB_8888, reboundBitmap?.config)
            assertEquals("cover 2 below fold loads once replacement cover decides (no scroll, no wait for old URL)", Bitmap.Config.RGB_565, views[2].shownBitmapForTests?.config)
            assertEquals("cover 2 fetched once", 1, synchronized(rebindFetches) { rebindFetches[2] })
        } finally {
            releaseOld.countDown()
            drainMain(advanceClock = true) { ImageLoads.startedSince(sinceRebind) == 0 }
            rebindSrv.stop(0)
            rebindPool.shutdownNow()
        }
    }

    @Test
    fun deferredOffScreenCoverLoadsOnceAfterDetachAndReattachAndStartedCoverDoesNotRefetch() {
        val pngs = List(5) { idx ->
            val bmp = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
            val px = IntArray(640 * 640) { i ->
                val x = i % 640
                Color.rgb((30 + idx * 14 + x / 10).coerceAtMost(255), (25 + x / 8).coerceAtMost(255), (55 + x / 5).coerceAtMost(255))
            }
            bmp.setPixels(px, 0, 640, 0, 0, 640, 640)
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        val fetches = IntArray(pngs.size)
        val u0Started = CountDownLatch(1)
        val releaseU0 = CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newCachedThreadPool()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = pool
            for (i in pngs.indices) {
                createContext("/local/defer-detach$i.png") { ex ->
                    synchronized(fetches) { fetches[i]++ }
                    if (i == 0) {
                        u0Started.countDown()
                        releaseU0.await(10, TimeUnit.SECONDS)
                    }
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, pngs[i].size.toLong())
                    ex.responseBody.use { it.write(pngs[i]) }
                }
            }
            start()
        }
        server = srv
        val since = System.nanoTime()
        try {
            val ctx = makeCtx(srv.address.port, budget = 8L * 1024 * 1024)
            val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val slots = List(5) { FrameLayout(activity) }
            val views = List(5) { i ->
                PictureHeaderFooterView(ctx, JSONObject("""{"type":"picture","image":"/local/defer-detach$i.png"}""")).also {
                    slots[i].addView(it, FrameLayout.LayoutParams(640, 640))
                    col.addView(slots[i], LinearLayout.LayoutParams(640, 640))
                }
            }
            val scroll = android.widget.ScrollView(activity).apply { addView(col) }
            activity.setContentView(scroll)
            scroll.rootView.run {
                measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                layout(0, 0, 640, 800)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("cover 0 started fetching", u0Started.await(5, TimeUnit.SECONDS))
            drainMain {
                views[1].shownBitmapForTests != null &&
                    views[3].shownBitmapForTests != null &&
                    views[4].shownBitmapForTests != null &&
                    ImageLoads.startedSince(since) == 2
            }
            assertEquals("cover 2 deferred while cover 0 is deciding", 0, synchronized(fetches) { fetches[2] })

            // Detach deferred cover 2, let cover 0 finish deciding while cover 2 is detached, then re-attach cover 2.
            col.removeView(slots[2])
            releaseU0.countDown()
            drainMain { views[0].shownBitmapForTests != null && ImageLoads.startedSince(since) == 0 }
            assertEquals("detached cover 2 did not fetch while detached", 0, synchronized(fetches) { fetches[2] })

            col.addView(slots[2], 2, LinearLayout.LayoutParams(640, 640))
            scroll.rootView.run {
                measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                layout(0, 0, 640, 800)
            }
            drainMain { views[2].shownBitmapForTests != null && ImageLoads.startedSince(since) == 0 }
            assertNotNull("re-attached deferred cover 2 loads and shows", views[2].shownBitmapForTests)
            assertEquals("re-attached deferred cover 2 fetched exactly once", 1, synchronized(fetches) { fetches[2] })

            // Detach and re-attach cover 1 (which already started and loaded): must not fetch a second time.
            val beforeFetches = synchronized(fetches) { fetches[1] }
            col.removeView(slots[1])
            col.addView(slots[1], 1, LinearLayout.LayoutParams(640, 640))
            scroll.rootView.run {
                measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                layout(0, 0, 640, 800)
            }
            drainMain(advanceClock = true) { ImageLoads.startedSince(since) == 0 }
            assertEquals("already-started cover does not fetch again on detach/attach", beforeFetches, synchronized(fetches) { fetches[1] })
        } finally {
            releaseU0.countDown()
            drainMain(advanceClock = true) { ImageLoads.startedSince(since) == 0 }
            srv.stop(0)
            pool.shutdownNow()
        }
    }

    @Test
    fun pruningVisibleDecidingInCanTakeFullStillWakesDeferredOffScreenCoverAndUnlistensOnDecided() {
        val pngs = List(5) { idx ->
            val bmp = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
            val px = IntArray(640 * 640) { i ->
                val x = i % 640
                Color.rgb((40 + idx * 12 + x / 10).coerceAtMost(255), (35 + x / 8).coerceAtMost(255), (60 + x / 5).coerceAtMost(255))
            }
            bmp.setPixels(px, 0, 640, 0, 0, 640, 640)
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        // (a) Visible cover hidden, then canTakeFull() prunes deciding before decideCap runs: deferred cover 2 still wakes without a scroll.
        val hideFetches = IntArray(pngs.size)
        val hideStarted = CountDownLatch(1)
        val releaseHide = CountDownLatch(1)
        val hidePool = java.util.concurrent.Executors.newCachedThreadPool()
        val hideSrv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = hidePool
            for (i in pngs.indices) {
                createContext("/local/prune-hide$i.png") { ex ->
                    synchronized(hideFetches) { hideFetches[i]++ }
                    if (i == 0) {
                        hideStarted.countDown()
                        releaseHide.await(10, TimeUnit.SECONDS)
                    }
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, pngs[i].size.toLong())
                    ex.responseBody.use { it.write(pngs[i]) }
                }
            }
            start()
        }
        server = hideSrv
        val sinceHide = System.nanoTime()
        try {
            val ctx = makeCtx(hideSrv.address.port, budget = 8L * 1024 * 1024)
            val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val slots = List(5) { FrameLayout(activity) }
            val views = List(5) { i ->
                PictureHeaderFooterView(ctx, JSONObject("""{"type":"picture","image":"/local/prune-hide$i.png"}""")).also {
                    slots[i].addView(it, FrameLayout.LayoutParams(640, 640))
                    col.addView(slots[i], LinearLayout.LayoutParams(640, 640))
                }
            }
            val scroll = android.widget.ScrollView(activity).apply { addView(col) }
            activity.setContentView(scroll)
            scroll.rootView.run {
                measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                layout(0, 0, 640, 800)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("cover 0 started fetching", hideStarted.await(5, TimeUnit.SECONDS))
            drainMain {
                views[1].shownBitmapForTests != null &&
                    views[3].shownBitmapForTests != null &&
                    views[4].shownBitmapForTests != null &&
                    ImageLoads.startedSince(sinceHide) == 2
            }
            assertEquals("cover 2 deferred while cover 0 is visible and deciding", 0, synchronized(hideFetches) { hideFetches[2] })

            slots[0].visibility = View.GONE
            val big = ctx.session.bigPictures(activity)
            val s2 = ReflectionHelpers.getField<SizedPicture>(views[2], "sized")
            big.canTakeFull(s2, "probe-hide", 640L * 640 * 4)
            // Must post flushDeferred, not run it inline inside canTakeFull().
            assertEquals("flushDeferred was posted, not run inline", 0, synchronized(hideFetches) { hideFetches[2] })
            drainMain { views[2].shownBitmapForTests != null }
            assertEquals("cover 2 woke and fetched once without scrolling", 1, synchronized(hideFetches) { hideFetches[2] })
        } finally {
            releaseHide.countDown()
            drainMain(advanceClock = true) { ImageLoads.startedSince(sinceHide) == 0 }
            hideSrv.stop(0)
            hidePool.shutdownNow()
        }

        // (b) Visible cover passes DECIDE_MS, canTakeFull() is called before decideCap runs: deferred cover 2 still wakes without a scroll.
        VitroImageCache.clear()
        val capFetches = IntArray(pngs.size)
        val capStarted = CountDownLatch(1)
        val releaseCap = CountDownLatch(1)
        val capPool = java.util.concurrent.Executors.newCachedThreadPool()
        val capSrv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = capPool
            for (i in pngs.indices) {
                createContext("/local/prune-cap$i.png") { ex ->
                    synchronized(capFetches) { capFetches[i]++ }
                    if (i == 0) {
                        capStarted.countDown()
                        releaseCap.await(10, TimeUnit.SECONDS)
                    }
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, pngs[i].size.toLong())
                    ex.responseBody.use { it.write(pngs[i]) }
                }
            }
            start()
        }
        server = capSrv
        val sinceCap = System.nanoTime()
        try {
            val ctx = makeCtx(capSrv.address.port, budget = 8L * 1024 * 1024)
            val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val slots = List(5) { FrameLayout(activity) }
            val views = List(5) { i ->
                PictureHeaderFooterView(ctx, JSONObject("""{"type":"picture","image":"/local/prune-cap$i.png"}""")).also {
                    slots[i].addView(it, FrameLayout.LayoutParams(640, 640))
                    col.addView(slots[i], LinearLayout.LayoutParams(640, 640))
                }
            }
            val scroll = android.widget.ScrollView(activity).apply { addView(col) }
            activity.setContentView(scroll)
            scroll.rootView.run {
                measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                layout(0, 0, 640, 800)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("cover 0 started fetching", capStarted.await(5, TimeUnit.SECONDS))
            drainMain {
                views[1].shownBitmapForTests != null &&
                    views[3].shownBitmapForTests != null &&
                    views[4].shownBitmapForTests != null &&
                    ImageLoads.startedSince(sinceCap) == 2
            }
            assertEquals("cover 2 deferred while cover 0 is stalled", 0, synchronized(capFetches) { capFetches[2] })

            // Advance uptime past DECIDE_MS without running decideCap yet, then prune via canTakeFull().
            org.robolectric.shadows.ShadowSystemClock.advanceBy(BigPictures.DECIDE_MS + 100L, TimeUnit.MILLISECONDS)
            val big = ctx.session.bigPictures(activity)
            val s2 = ReflectionHelpers.getField<SizedPicture>(views[2], "sized")
            big.canTakeFull(s2, "probe-cap", 640L * 640 * 4)
            assertEquals("flushDeferred was posted, not run inline", 0, synchronized(capFetches) { capFetches[2] })
            drainMain { views[2].shownBitmapForTests != null }
            assertEquals("cover 2 woke and fetched once without scrolling", 1, synchronized(capFetches) { capFetches[2] })
        } finally {
            releaseCap.countDown()
            drainMain(advanceClock = true) { ImageLoads.startedSince(sinceCap) == 0 }
            capSrv.stop(0)
            capPool.shutdownNow()
        }

        // (c) decided() detaches BigPictures' ViewTreeObserver listener when nothing else is tracked.
        val soleBig = BigPictures(8L * 1024 * 1024)
        val soleView = View(activity)
        val soleHost = FrameLayout(activity).apply { addView(soleView, FrameLayout.LayoutParams(640, 640)) }
        activity.setContentView(soleHost)
        soleHost.rootView.run {
            measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layout(0, 0, 640, 800)
        }
        val soleCtx = makeCtx(1, budget = 8L * 1024 * 1024)
        val soleSized = SizedPicture(soleCtx, soleView) { PictureBox(640, 640, fills = true, most = 800) }
        soleBig.starting(soleSized)
        assertNotNull("listener attached while deciding", ReflectionHelpers.getField<Any?>(soleBig, "observer"))
        soleBig.decided(soleSized)
        assertNull("decided() detaches listener when nothing remains tracked", ReflectionHelpers.getField<Any?>(soleBig, "observer"))
    }

    @Test
    fun miniMediaPlayerRetriesArtAfterTransientFailure() {
        val wide1 = photoJpeg(1920, 1080, 0xFF183058.toInt(), 0xFF88C0F0.toInt())
        val wide2 = photoJpeg(1920, 1080, 0xFF482028.toInt(), 0xFFE09878.toInt())
        val flakyUp = java.util.concurrent.atomic.AtomicBoolean(false)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/mmp-ok.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide1.size.toLong())
                ex.responseBody.use { it.write(wide1) }
            }
            createContext("/local/mmp-flaky.jpg") { ex ->
                if (!flakyUp.get()) {
                    // Close without headers on all retries while down (answered = false -> PicturesAgain retries).
                    ex.close()
                } else {
                    ex.responseHeaders.add("Content-Type", "image/jpeg")
                    ex.sendResponseHeaders(200, wide2.size.toLong())
                    ex.responseBody.use { it.write(wide2) }
                }
            }
            start()
        }
        server = srv
        val store = EntityStore().apply {
            putLocal(EntityState("media_player.lr", "playing", mapOf("entity_picture" to "/local/mmp-ok.jpg", "media_title" to "Track 1")))
        }
        var onConn: ((Boolean) -> Unit)? = null
        var connected = true
        var epoch = 1L
        val session = VitroSession(
            haBase = "http://127.0.0.1:${srv.address.port}",
            store = store,
            accessToken = { "tok" },
            callService = { _, _, _, _ -> },
            callWs = { _, done -> done(false, null, null) },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
            haConnectionEpoch = { epoch },
            haConnected = { connected },
            watchConnection = { cb -> onConn = cb; {} },
        ).apply { big = BigPictures(16L * 1024 * 1024) }
        val ctx = testContext(activity, store, session = session)
        val card = MiniMediaPlayerCardView(
            ctx,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:mini-media-player","entity":"media_player.lr","artwork":"full-cover"}""")),
        )
        attach(card, 1280)
        drainMain { (card.shownArt?.width ?: 0) >= 1280 }
        val bmp1 = card.shownArt!!

        // Switch to flaky track while server drops connection: old art clears & SharpPictures releases it, retry stays armed.
        store.putLocal(EntityState("media_player.lr", "playing", mapOf("entity_picture" to "/local/mmp-flaky.jpg", "media_title" to "Track 2")))
        drainMain { card.shownArt == null }
        assertNull("transient failure clears previous art", card.shownArt)
        assertFalse("old sharp entry released on failure", SharpPictures.isShown(bmp1))

        // Reconnect triggers PicturesAgain retry: card receives the new sharp art without needing a track change.
        flakyUp.set(true)
        connected = false
        onConn?.invoke(false)
        shadowOf(Looper.getMainLooper()).idle()
        connected = true
        epoch++
        onConn?.invoke(true)
        drainMain { (card.shownArt?.width ?: 0) >= 1280 }
        assertNotNull("retry after transient failure delivers art", card.shownArt)
        assertEquals(1280, card.shownArt!!.width)
    }

    @Test
    fun unattachedPreLayoutLoadDoesNotOwnOrRecycleSharedLruBitmap() {
        val cover = photoJpeg(600, 600)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/shared-lru.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, cover.size.toLong())
                ex.responseBody.use { it.write(cover) }
            }
            start()
        }
        server = srv
        val ctx = makeCtx(srv.address.port)
        var mediaControlBmp: Bitmap? = null
        ctx.loadImage("/local/shared-lru.jpg", fullColor = true) { mediaControlBmp = it }
        drainMain { mediaControlBmp != null }
        val shared = mediaControlBmp!!
        assertEquals(Bitmap.Config.ARGB_8888, shared.config)

        // Unattached, unlaid-out view (box == null) must NOT request fullColor into the shared LRU key or track it in SharpPictures.
        val unattached = PictureHeaderFooterView(ctx, JSONObject("""{"type":"picture","image":"/local/shared-lru.jpg"}"""))
        drainMain { unattached.shownBitmapForTests != null }
        assertFalse("shared LRU bitmap must never be owned by SharpPictures", SharpPictures.isShown(shared))
        assertFalse("shared LRU bitmap must stay unrecycled", shared.isRecycled)
    }

    @Test
    fun largeOpaqueRgbaPngPropagatesLookThroughAcrossScaleAndFinish() {
        val softSrc = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { bmp ->
            val paint = Paint().apply {
                shader = LinearGradient(0f, 0f, 1920f, 1080f, 0xFF183058.toInt(), 0xFF88C0F0.toInt(), Shader.TileMode.CLAMP)
            }
            Canvas(bmp).drawRect(0f, 0f, 1920f, 1080f, paint)
        }
        val softPng = ByteArrayOutputStream().also { softSrc.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertEquals("soft PNG is RGBA color type 6", 6, softPng[25].toInt())

        val flatSrc = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(30, 36, 44)) }
        val flatPng = ByteArrayOutputStream().also { flatSrc.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertEquals("flat PNG is RGBA color type 6", 6, flatPng[25].toInt())

        // Downsampled via smoothly() + half() -> upright -> lookThrough -> read.finish (box = null).
        for (maxDim in listOf(VitroCardContext.MAX_IMAGE_DIM, 480)) {
            val softFull = ImageBody.decodeBytes(softPng, fullColor = true, maxDim = maxDim)!!
            assertTrue("scaled down for maxDim=$maxDim", softFull.width <= maxDim)
            assertEquals(Bitmap.Config.ARGB_8888, softFull.config)
            assertFalse("full-color scaled RGBA PNG drops unused alpha", softFull.hasAlpha())
            assertTrue("full-color scaled RGBA PNG canDim", PictureColors.canDim(softFull))

            val soft16 = ImageBody.decodeBytes(softPng, fullColor = false, maxDim = maxDim)!!
            assertTrue("scaled down for maxDim=$maxDim", soft16.width <= maxDim)
            assertEquals("16-bit scaled soft RGBA PNG dithers to RGB_565", Bitmap.Config.RGB_565, soft16.config)
            assertFalse(soft16.hasAlpha())

            val flat16 = ImageBody.decodeBytes(flatPng, fullColor = false, maxDim = maxDim)!!
            assertEquals("flat drawing stays ARGB_8888", Bitmap.Config.ARGB_8888, flat16.config)
            assertTrue("flat drawing keeps canDim after finish", PictureColors.canDim(flat16))
        }

        // Scaled down via decodeFitting() for a sized box.
        val box = PictureBox(1280, 0, fills = false, most = 1280, maxPixels = BigPictures.MAX_CARD_PIXELS)
        val boxFull = ImageBody.decodeBytes(softPng, fullColor = true, box = box)!!
        assertEquals(1280, boxFull.width)
        assertEquals(Bitmap.Config.ARGB_8888, boxFull.config)
        assertFalse(boxFull.hasAlpha())
        assertTrue("box full-color RGBA PNG canDim", PictureColors.canDim(boxFull))

        val box16 = ImageBody.decodeBytes(softPng, fullColor = false, box = box)!!
        assertEquals(1280, box16.width)
        assertEquals("box 16-bit soft RGBA PNG dithers to RGB_565", Bitmap.Config.RGB_565, box16.config)
        assertFalse(box16.hasAlpha())

        val boxFlat = ImageBody.decodeBytes(flatPng, fullColor = false, box = box)!!
        assertEquals(1280, boxFlat.width)
        assertEquals(Bitmap.Config.ARGB_8888, boxFlat.config)
        assertTrue("box flat RGBA PNG canDim", PictureColors.canDim(boxFlat))
    }

    @Test
    fun cardClippedAboveScrollViewportDoesNotStealBudgetFromVisibleCardWhenAnswersReorder() {
        val started = System.nanoTime()
        val pngs = List(16) { translucentPng(1024, 1024) }
        val fetches12 = java.util.concurrent.atomic.AtomicInteger(0)
        val sharpen12Entered = CountDownLatch(1)
        val release12 = CountDownLatch(1)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = java.util.concurrent.Executors.newCachedThreadPool()
            for (i in pngs.indices) {
                createContext("/local/r$i.png") { ex ->
                    if (i == 12 && fetches12.incrementAndGet() >= 2) {
                        sharpen12Entered.countDown()
                        release12.await(10, TimeUnit.SECONDS)
                    }
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, pngs[i].size.toLong())
                    ex.responseBody.use { it.write(pngs[i]) }
                }
            }
            start()
        }
        server = srv
        val budget = 8L * 1024 * 1024
        val ctx = makeCtx(srv.address.port, budget = budget)
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val hosts = List(16) { i ->
            LinearLayout(activity).also { host ->
                MarkdownRenderer(ctx).render(
                    "![r$i](/local/r$i.png)",
                    host,
                    sheet = MdSheet.parse("ha-markdown-element img { display: block; width: 100% }"),
                )
                column.addView(host, LinearLayout.LayoutParams(700, 700))
            }
        }
        // Top header bar above ScrollView (mirrors VitroView header + ScrollView): root height 860 guarantees card 11
        // is 100% clipped above ScrollView while still inside rootView, card 12 fills ScrollView, and card 13 peeks at bottom.
        val frame = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val header = View(activity)
        val scroll = android.widget.ScrollView(activity).apply { addView(column) }
        frame.addView(header, LinearLayout.LayoutParams(700, 40))
        frame.addView(scroll, LinearLayout.LayoutParams(700, ViewGroup.LayoutParams.MATCH_PARENT))
        activity.setContentView(frame)
        frame.rootView.run {
            measure(View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(860, View.MeasureSpec.EXACTLY))
            layout(0, 0, 700, 860)
        }
        val views = hosts.map { allViews(it).filterIsInstance<MdImageView>().single() }
        val pictures = ctx.session.bigPictures(activity)
        drainMain { views.all { it.shownBitmapForTests != null } && !pictures.releasing }
        // Re-layout now that every MdImageView has its 1:1 intrinsic aspect ratio (700x700 instead of pre-load 700x150),
        // so card 11 sits immediately above ScrollView (bottom == scrollTop) and card 12 fills the viewport.
        frame.rootView.run {
            measure(View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(860, View.MeasureSpec.EXACTLY))
            layout(0, 0, 700, 860)
        }
        drainMain { !pictures.releasing && ImageLoads.startedSince(started) == 0 }

        // Scroll to card 12: card 11 is completely clipped above ScrollView (behind header), card 12 fills 0..700, card 13 peeks below.
        scroll.scrollTo(0, 12 * 700)
        ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
        val waitStart = System.currentTimeMillis() + 10_000
        while (sharpen12Entered.count > 0 && System.currentTimeMillis() < waitStart) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        try {
            assertTrue("card 12 started sharpen", sharpen12Entered.await(5, TimeUnit.SECONDS))
            // Trigger another scroll pass while card 12's sharpen is in flight to verify no duplicate sharpen fetch starts,
            // and wait until clipped card 11 and any other triggered sharpen loads finish, leaving only card 12 in flight
            // (a first boxed load holds 2 ImageLoads entries: ShapeFirst + fetchImage).
            ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
            val waitOthers = System.currentTimeMillis() + 5_000
            while (((views[11].shownBitmapForTests?.width ?: 0) < 704 || ImageLoads.startedSince(started) > 2 || pictures.releasing) && System.currentTimeMillis() < waitOthers) {
                shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
                Thread.sleep(5)
            }
            assertTrue(
                "other sharpen loads finished while card 12 waited (w11=${views[11].shownBitmapForTests?.width} h11=${views[11].height} w13=${views[13].shownBitmapForTests?.width} own=${ImageLoads.startedSince(started)} rel=${pictures.releasing} used=${pictures.used} f12=${fetches12.get()} open=${ImageLoads.describe()})",
                System.currentTimeMillis() < waitOthers,
            )
        } finally {
            // Release card 12 now that every other sharpen load has already completed.
            release12.countDown()
        }
        val wait12 = System.currentTimeMillis() + 10_000
        while (((views[12].shownBitmapForTests?.width ?: 0) < 704 || pictures.releasing) && System.currentTimeMillis() < wait12) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertEquals(
            "visible card 12 must sharpen to 704 (used=${pictures.used}, releasing=${pictures.releasing}, fetches12=${fetches12.get()})",
            704,
            views[12].shownBitmapForTests?.width,
        )
        assertEquals("in-flight sharpen must not launch duplicate fetches", 2, fetches12.get())
        assertTrue("budget respected", pictures.used <= budget)
    }

    @Test
    fun failedSharpenAttemptRequeuesCardForNextScroll() {
        val started = System.nanoTime()
        val png = translucentPng(1024, 1024)
        val fetches = java.util.concurrent.atomic.AtomicInteger(0)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/flaky.png") { ex ->
                // First fetch (initial small 512) succeeds; second fetch (first sharpen attempt) fails 500; third succeeds.
                if (fetches.incrementAndGet() == 2) {
                    ex.sendResponseHeaders(500, -1)
                    ex.close()
                } else {
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, png.size.toLong())
                    ex.responseBody.use { it.write(png) }
                }
            }
            start()
        }
        server = srv
        val ctx = makeCtx(srv.address.port, budget = 8L * 1024 * 1024)
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        column.addView(View(activity), LinearLayout.LayoutParams(700, 4 * 700))
        val host = LinearLayout(activity).also { h ->
            MarkdownRenderer(ctx).render(
                "![flaky](/local/flaky.png)",
                h,
                sheet = MdSheet.parse("ha-markdown-element img { display: block; width: 100% }"),
            )
            column.addView(h, LinearLayout.LayoutParams(700, 700))
        }
        val scroll = android.widget.ScrollView(activity).apply { addView(column) }
        activity.setContentView(scroll)
        scroll.rootView.run {
            measure(View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layout(0, 0, 700, 800)
        }
        val view = allViews(host).filterIsInstance<MdImageView>().single()
        drainMain { view.shownBitmapForTests != null }
        // Let the post-load resize debounce settle before scrolling down.
        shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
        assertEquals(512, view.shownBitmapForTests?.width)

        // Scroll to the card: first sharpen hits 500 and must stay queued in BigPictures.waiting.
        scroll.scrollTo(0, 4 * 700)
        ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
        val failEnd = System.currentTimeMillis() + 5_000
        while ((fetches.get() < 2 || ImageLoads.startedSince(started) > 0) && System.currentTimeMillis() < failEnd) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertEquals("failed sharpen left small copy on screen", 512, view.shownBitmapForTests?.width)

        // Next scroll retries and sharpens to 704 instead of staying permanently soft.
        ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
        val okEnd = System.currentTimeMillis() + 10_000
        while ((view.shownBitmapForTests?.width ?: 0) < 704 && System.currentTimeMillis() < okEnd) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertEquals("card sharpens on next scroll after transient sharpen failure", 704, view.shownBitmapForTests?.width)
        assertEquals(3, fetches.get())
    }

    @Test
    fun persistentSharpenFailureAndSameSizeFallbackBackOffAndStopOverSixtySeconds() {
        val started = System.nanoTime()
        val png = translucentPng(1024, 1024)
        val png512 = translucentPng(512, 512)
        val failFetches = java.util.concurrent.atomic.AtomicInteger(0)
        val sameFetches = java.util.concurrent.atomic.AtomicInteger(0)
        var failSharpen = true
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/always-fail.png") { ex ->
                val n = failFetches.incrementAndGet()
                if (n == 1 || !failSharpen) {
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, png.size.toLong())
                    ex.responseBody.use { it.write(png) }
                } else {
                    ex.sendResponseHeaders(500, -1)
                    ex.close()
                }
            }
            createContext("/local/same-size.png") { ex ->
                val body = if (sameFetches.incrementAndGet() == 1) png else png512
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            start()
        }
        server = srv
        var connEpoch = 0L
        val store = EntityStore()
        val session = VitroSession(
            haBase = "http://127.0.0.1:${srv.address.port}",
            store = store,
            accessToken = { "tok" },
            callService = { _, _, _, _ -> },
            callWs = { _, done -> done(false, null, null) },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
            haConnectionEpoch = { connEpoch },
        ).apply {
            big = BigPictures(8L * 1024 * 1024)
        }
        val ctx = testContext(activity, store, session = session)

        // 1. Always-failing sharpen (HTTP 500): over 60 s of global layouts (every 500 ms), backs off and stops after ~3 retries.
        val col1 = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        col1.addView(View(activity), LinearLayout.LayoutParams(700, 4 * 700))
        val host1 = LinearLayout(activity).also { h ->
            MarkdownRenderer(ctx).render(
                "![fail](/local/always-fail.png)",
                h,
                sheet = MdSheet.parse("ha-markdown-element img { display: block; width: 100% }"),
            )
            col1.addView(h, LinearLayout.LayoutParams(700, 700))
        }
        val scroll1 = android.widget.ScrollView(activity).apply { addView(col1) }
        activity.setContentView(scroll1)
        scroll1.rootView.run {
            measure(View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layout(0, 0, 700, 800)
        }
        val view1 = allViews(host1).filterIsInstance<MdImageView>().single()
        drainMain { view1.shownBitmapForTests != null && ImageLoads.startedSince(started) == 0 }
        assertEquals(1, failFetches.get())

        scroll1.scrollTo(0, 4 * 700)
        repeat(120) {
            ReflectionHelpers.callInstanceMethod<Unit>(scroll1.viewTreeObserver, "dispatchOnGlobalLayout")
            shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
            val wait = System.currentTimeMillis() + 2_000
            while (ImageLoads.startedSince(started) > 0 && System.currentTimeMillis() < wait) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(2)
            }
        }
        val failAfter60s = failFetches.get()
        assertTrue("always-failing sharpen must back off and stop within 5 fetches over 60 s (got $failAfter60s)", failAfter60s in 2..5)
        // Further layouts after stopping trigger zero additional fetches until connection/box/URL changes.
        repeat(20) {
            ReflectionHelpers.callInstanceMethod<Unit>(scroll1.viewTreeObserver, "dispatchOnGlobalLayout")
            shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        }
        assertEquals("stopped after max retries while layouts continue", failAfter60s, failFetches.get())
        // Connection change resets the stop and sharpens once the server recovers.
        failSharpen = false
        connEpoch++
        ReflectionHelpers.callInstanceMethod<Unit>(scroll1.viewTreeObserver, "dispatchOnGlobalLayout")
        val recEnd = System.currentTimeMillis() + 5_000
        while ((view1.shownBitmapForTests?.width ?: 0) < 704 && System.currentTimeMillis() < recEnd) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertEquals("connection change clears sharpen stop and sharpens to 704", 704, view1.shownBitmapForTests?.width)

        // 2. Always-same-size answer (server caps response at 512x512 when card wants 704): backs off and stops over 60 s.
        val col2 = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        col2.addView(View(activity), LinearLayout.LayoutParams(700, 4 * 700))
        val host2 = LinearLayout(activity).also { h ->
            MarkdownRenderer(ctx).render(
                "![same](/local/same-size.png)",
                h,
                sheet = MdSheet.parse("ha-markdown-element img { display: block; width: 100% }"),
            )
            col2.addView(h, LinearLayout.LayoutParams(700, 700))
        }
        val scroll2 = android.widget.ScrollView(activity).apply { addView(col2) }
        activity.setContentView(scroll2)
        scroll2.rootView.run {
            measure(View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layout(0, 0, 700, 800)
        }
        val view2 = allViews(host2).filterIsInstance<MdImageView>().single()
        drainMain { view2.shownBitmapForTests != null && ImageLoads.startedSince(started) == 0 }
        assertEquals(1, sameFetches.get())

        scroll2.scrollTo(0, 4 * 700)
        repeat(120) {
            VitroImageCache.clear()
            ReflectionHelpers.callInstanceMethod<Unit>(scroll2.viewTreeObserver, "dispatchOnGlobalLayout")
            shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
            val wait = System.currentTimeMillis() + 2_000
            while (ImageLoads.startedSince(started) > 0 && System.currentTimeMillis() < wait) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(2)
            }
        }
        val sameAfter60s = sameFetches.get()
        assertTrue("always-same-size sharpen must back off and stop within 5 fetches over 60 s (got $sameAfter60s)", sameAfter60s in 2..5)
        repeat(20) {
            VitroImageCache.clear()
            ReflectionHelpers.callInstanceMethod<Unit>(scroll2.viewTreeObserver, "dispatchOnGlobalLayout")
            shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        }
        assertEquals("same-size sharpen stays stopped while layouts continue", sameAfter60s, sameFetches.get())
    }
}
