package @@PACKAGE@@

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import dev.glassworks.shard.HomeAssistantMedia
import dev.glassworks.shard.Screensaver
import dev.glassworks.shard.Setting
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** A clock on a dark screen. The owner picks it under Screen; the panel decides when it shows and when it goes. */
class @@CLASS@@ : Shard {
    private lateinit var shard: ShardContext

    override fun start(context: ShardContext) {
        shard = context
        context.screensaver.register(object : Screensaver {
            override fun create(context: Context, media: HomeAssistantMedia): View = ClockView(context)
        })
        showSettings()
    }

    override fun stop() {}

    override fun onEvent(event: ShardEvent) {
        when (event) {
            is ShardEvent.LanguageChanged -> showSettings()
            else -> {} // Later SDKs add events: ignore the ones you don't know.
        }
    }

    private fun showSettings() {
        shard.settings.show(listOf(Setting.Color(COLOR, shard.words("clock.color"), "", DEFAULT_COLOR)))
    }

    private inner class ClockView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = shard.theme.regular }
        private val tick = object : Runnable {
            override fun run() {
                invalidate()
                // Only on the minute: a screensaver that draws more than it needs keeps the panel awake and warm.
                postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000)
            }
        }

        override fun onAttachedToWindow() { super.onAttachedToWindow(); tick.run() }
        override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(BLACK)
            paint.color = BLACK or shard.prefs.getInt(COLOR, DEFAULT_COLOR)
            paint.textSize = minOf(width * 0.28f, height * 0.5f)
            // A little to the side each minute, so no pixel stays lit for good.
            val drift = (LocalTime.now().minute % 5 - 2) * width * 0.01f
            canvas.drawText(LocalTime.now().format(TIME), width / 2f + drift, height / 2f - (paint.ascent() + paint.descent()) / 2, paint)
        }
    }

    private companion object {
        const val COLOR = "color"
        const val DEFAULT_COLOR = 0xf4f4f5
        const val BLACK = 0xff000000.toInt()
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm")
    }
}
