/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams as LP
import android.widget.TextView
import dev.glassworks.pane.SettingsItem
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.TileGrid
import dev.glassworks.ui.Wrap

internal fun shardGrid(
    g: Glass,
    cards: List<ShardCatalogRows.Card>,
    live: MutableList<() -> Unit>,
    button: (SettingsItem.Action, String) -> TextView,
) = with(g) {
    val grid = TileGrid(context, 2, px(16f), px(280f))
    for (card in cards) grid.addView(LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = surface(20f)
        setPadding(px(9f), px(9f), px(9f), px(15f))
        val artSlot = FrameLayout(context)
        fun showArtwork(bmp: Bitmap) {
            artSlot.removeAllViews()
            artSlot.addView(ImageView(context).apply {
                setImageBitmap(bmp)
                adjustViewBounds = true
                maxHeight = px(180f)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, FrameLayout.LayoutParams(-1, -2))
            artSlot.visibility = View.VISIBLE
        }
        val initialArt = decodeShardArtwork(card)
        if (initialArt != null) {
            showArtwork(initialArt)
        } else {
            artSlot.visibility = View.GONE
            var loaded = false
            live += {
                if (!loaded) {
                    val bmp = decodeShardArtwork(card)
                    if (bmp != null) {
                        loaded = true
                        showArtwork(bmp)
                    }
                }
            }
        }
        addView(artSlot, LP(-1, -2))
        fun inset(top: Float, weight: Float = 0f) = LP(-1, -2, weight).apply {
            setMargins(px(8f), px(top), px(8f), 0)
        }
        addView(Wrap(context, px(10f), px(6f)).apply {
            addView(text(21f, Glass.TX, Inter.MEDIUM).apply { text = card.name })
            val action = card.state as? SettingsItem.Action
            if (action != null) {
                val pill = button(action, card.group.title + "/").apply {
                    contentDescription = action.title
                    textSize = 14f
                    setPadding(px(14f), px(10f), px(14f), px(10f))
                }
                addView(pill)
                end = pill
            }
        }, inset(12f))
        addView(text(14f, Glass.MU).apply {
            text = card.description.text()
            setLineSpacing(0f, 1.18f)
            minLines = 3
        }, inset(8f, 1f))
        val status = text(13f, Glass.TX)
        fun refresh() {
            val line = card.status()
            status.visibility = if (line == null) View.GONE else View.VISIBLE
            if (status.text != line) status.text = line
        }
        refresh()
        live += ::refresh
        addView(status, inset(6f))
        addView(View(context).apply { setBackgroundColor(Glass.BD) }, inset(10f).apply { height = 1 })
        addView(text(13f, Glass.MU).apply { text = card.usesLine }, inset(10f))
    })
    grid
}

private fun decodeShardArtwork(card: ShardCatalogRows.Card): Bitmap? = card.artwork()?.use { stream ->
    val bytes = stream.readBytes()
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || maxDim > 2048) return@use null
    var sample = 1
    while (maxDim / sample > 960) sample *= 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}
