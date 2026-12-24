/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.vitro.ui.CardScope.Opens

/**
 * Tells whoever placed a view people use ([ViewBlock.use]) what its cards open on the [page] under it. A card says what it
 * asks for ([opens]), whether by touch, a key or TalkBack, and this looks what came of it: some answers take a moment (a
 * script's More Info reads its fields first), and some open nothing. What the page opens for others isn't told. Main thread.
 */
internal class BlockOpens(
    private val page: VitroView,
    private val use: ViewBlock.Use,
    /** Whether Home Assistant's own page is in front, or its Assist dialog is up. */
    private val inFrontend: (Opens) -> Boolean,
) : AutoCloseable, ViewGroup.OnHierarchyChangeListener {
    private var asked: Opens? = null
    private var until = 0L

    /** [ViewBlock.Use.onSheet] said true last. */
    private var told = use.aside
    private val look = Runnable { look() }

    init {
        // Every sheet is a layer of the page. It leaves before the page knows it closed, so this looks a turn later.
        page.setOnHierarchyChangeListener(this)
        if (told) soon(0) // it may be gone already
    }

    fun opens(what: Opens) = opens(what, 0)

    private fun opens(what: Opens, lookIn: Long) {
        asked = what
        until = SystemClock.uptimeMillis() + WAIT_MS
        soon(lookIn)
    }

    override fun onChildViewAdded(parent: View?, child: View?) = soon(0)
    override fun onChildViewRemoved(parent: View?, child: View?) = soon(0)

    private fun soon(ms: Long) {
        page.mainHandler.removeCallbacks(look)
        page.mainHandler.postDelayed(look, ms)
    }

    private fun look() {
        val what = asked
        val sheet = page.sheetOpen
        when {
            what == null -> Unit
            sheet && what != Opens.ASSIST -> {
                asked = null
                if (!told) use.onSheet(true)
                told = true
            }
            what != Opens.ADDRESS && inFrontend(what) -> return dialog()
            what == Opens.MORE_INFO && page.moreInfoComing -> opens(what, LOOK_MS)
            SystemClock.uptimeMillis() >= until -> asked = null
            else -> soon(LOOK_MS)
        }
        if (!told || sheet) return
        // The sheet handed over to Home Assistant's own dialog: an Activity entry's detail.
        if (inFrontend(Opens.MORE_INFO)) return dialog()
        told = false
        use.onSheet(false)
    }

    private fun dialog() {
        asked = null
        told = false
        use.onDialog()
    }

    override fun close() {
        page.setOnHierarchyChangeListener(null)
        page.mainHandler.removeCallbacks(look)
    }

    private companion object {
        /** How long what a card asked for may take to open, once the page has read what it needs for it. */
        const val WAIT_MS = 3_000L
        const val LOOK_MS = 100L
    }
}
