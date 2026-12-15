/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.hello

import android.content.Context
import android.graphics.Bitmap
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.ShardTheme
import dev.glassworks.shard.Words

/** Keep the action in reach even if the owner writes a long greeting. [wave] is the shard's own picture, beside the title. */
internal fun showGreetingCard(
    context: Context, theme: ShardTheme, words: Words, host: OverlayHost, greeting: String, wave: Bitmap? = null,
): Overlay {
    val gap = (8 * context.resources.displayMetrics.density).toInt()
    val done = theme.button(context, words("hello.done"), ButtonKind.PRIMARY)
    val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val heading = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (wave != null) {
                val size = 5 * gap
                addView(ImageView(context).apply { setImageBitmap(wave) }, LinearLayout.LayoutParams(size, size).apply { marginEnd = 2 * gap })
            }
            addView(theme.title(context, words("hello.greeting.title")))
        }
        addView(heading)
        val message = ScrollView(context).apply { addView(theme.body(context, greeting)) }
        addView(message, LinearLayout.LayoutParams(-1, -2, 1f).apply { setMargins(0, gap, 0, 2 * gap) })
        addView(done, -1, -2)
    }
    val overlay = host.show(card, OverlayOptions(timeoutMs = 5_000, wakeScreen = true, ownDismiss = true))
    done.setOnClickListener { overlay.dismiss() }
    return overlay
}
