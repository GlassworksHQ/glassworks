/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
import android.widget.ScrollView
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.HaUrls
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

private val T = Catalog("pocket")

/**
 * Where a home comes from, over the whole screen: one Home Assistant answers from on this network, or an address typed in.
 * Either has to answer as Home Assistant first. With [known] it starts with those homes instead, for when the open one
 * can't be reached, and a row to add another. With [refused], the open home, it asks which house this is: that home's
 * sign-in was refused at an address one of [known] has too, or a removed one had (`HaAuth.homeRefused`), and only a person can tell.
 *
 * The app's one way to add a home, and as short as it can be until Pocket's own setup takes its place.
 */
@SuppressLint("ViewConstructor")
internal class HomeFinder(context: Context, look: OverlayLook, private val known: List<Home>, private val refused: Home?, private val actions: Actions) : LinearLayout(context) {
    interface Actions {
        /** Home Assistant answers at [address], learnt from [source] (`HaDiscovery.SOURCE_*`), and calls itself [name] if it said. */
        fun add(address: String, source: String, name: String?)
        fun open(id: String)
        /** This is the house whose sign-in was refused: that sign-in is over. */
        fun signInAgain()
        fun close()
    }

    private val ui = Glass(context, look.colors)
    private val c = ui.colors
    private val rose = look.glassRose
    private fun px(v: Int) = ui.px(v.toFloat())
    private val body = LinearLayout(context).apply { orientation = VERTICAL; setPadding(px(20), px(8), px(20), px(24)) }
    private var discovery: HaDiscovery? = null
    private val found = LinkedHashSet<HaDiscovery.Found>()

    init {
        orientation = VERTICAL
        setBackgroundColor(c.bg)
        isClickable = true // nothing under it gets a touch
        addView(PocketSettings.Sign(context, PocketSettings.Sign.BACK, c.tx).apply {
            contentDescription = T("pocket.homes.close")
            isFocusable = true
            isClickable = true
            setOnClickListener { actions.close() }
        }, LayoutParams(px(48), px(48)).apply { setMargins(px(6), px(6), 0, 0) })
        addView(ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(body) }, LayoutParams(MATCH_PARENT, 0, 1f))
        if (known.isEmpty() && refused == null) look() else choose()
    }

    private fun title(words: String) = body.addView(ui.heading(28f).apply { text = words }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(20) })

    private fun choose() {
        body.removeAllViews()
        val alone = known.isEmpty() // the other home at this address was removed
        title(if (refused == null) T("pocket.homes.others") else if (alone) T("pocket.homes.here", "home" to refused.title) else T("pocket.homes.which"))
        if (refused != null) body.addView(ui.text(15f, c.mu).apply {
            text = if (alone) T("pocket.homes.here.body") else T("pocket.homes.which.body", "home" to refused.title)
            setLineSpacing(px(3).toFloat(), 1f)
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(20) })
        for (home in known) body.addView(row(home.title, home.host) { actions.open(home.id) })
        body.addView(if (refused == null) row(T("pocket.homes.add"), "") { look() }
            else row(refused.title, T("pocket.homes.signInAgain")) { actions.signInAgain() })
    }

    /** Home Assistants on this network, as they answer, and an address to type. */
    private fun look() {
        body.removeAllViews()
        title(T("pocket.homes.add"))
        val list = LinearLayout(context).apply { orientation = VERTICAL }
        val looking = ui.text(14f, c.mu).apply { text = T("pocket.homes.looking") }
        body.addView(looking, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(14) })
        body.addView(list)

        body.addView(ui.text(14f, c.mu).apply { text = T("pocket.homes.type") }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(18); bottomMargin = px(10) })
        val address = EditText(context).apply {
            hint = EXAMPLE
            contentDescription = T("pocket.homes.type")
            textSize = 16f
            typeface = Inter.typeface(context, Inter.REGULAR, 16f)
            setTextColor(c.tx)
            setHintTextColor(c.fa)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = ui.surface(14f)
            setPadding(px(16), px(15), px(16), px(15))
        }
        val wrong = ui.text(13.5f, rose).apply { visibility = View.GONE; accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
        val go = ui.primary(T("pocket.homes.continue"))
        fun say(words: String?) { wrong.text = words.orEmpty(); wrong.visibility = if (words == null) View.GONE else View.VISIBLE }
        fun check() {
            if (!go.isEnabled) return
            val typed = address.text.toString()
            val urls = candidates(typed)
            if (urls.isEmpty()) return say(T("pocket.homes.notAddress"))
            say(null)
            go.isEnabled = false
            go.text = T("pocket.homes.checking")
            finder().check(urls) { url ->
                post {
                    go.isEnabled = true
                    go.text = T("pocket.homes.continue")
                    if (!isAttachedToWindow) return@post
                    if (url == null) say(T("pocket.homes.noAnswer")) else {
                        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
                        actions.add(url, HaDiscovery.SOURCE_MANUAL, null)
                    }
                }
            }
        }
        go.setOnClickListener { check() }
        address.setOnEditorActionListener { _, _, _ -> check(); true }
        body.addView(address, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        body.addView(wrong, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8) })
        body.addView(go, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(14) })

        heard = { one ->
            if (found.add(one)) {
                looking.text = T("pocket.homes.found")
                list.addView(row(one.name.ifEmpty { host(one.url) }, host(one.url)) { actions.add(one.url, HaDiscovery.SOURCE_MDNS, one.name.ifEmpty { null }) })
            }
        }
        finder().start()
    }

    private var heard: (HaDiscovery.Found) -> Unit = {}

    private fun finder() = discovery ?: HaDiscovery(context, UrlConnectionPoster(timeoutMs = 5_000), found = { post { heard(it) } }) { _, _ -> }.also { discovery = it }

    override fun onDetachedFromWindow() {
        discovery?.stop()
        discovery = null
        super.onDetachedFromWindow()
    }

    private fun row(words: String, under: String, act: () -> Unit) = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(60)
        setPadding(px(16), px(10), px(16), px(10))
        fun line(sp: Float, text: String, ink: Int) = ui.text(sp, ink).apply { this.text = text; setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        addView(line(16f, words, c.tx))
        if (under.isNotEmpty() && under != words) addView(line(12.5f, under, c.mu), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(3) })
        isFocusable = true
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(OverlayLook.withAlpha(c.tx, 0.12f)), ui.surface(16f), ui.surface(16f, Color.WHITE, Color.TRANSPARENT))
        setOnClickListener { act() }
        layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(10) }
    }

    companion object {
        private const val EXAMPLE = "homeassistant.local:8123"

        private fun host(url: String) = Home("", addresses = listOf(HomeAddress(url, ""))).host

        /** Where [typed] may be: as it is, and for a bare name also over https, where a Home Assistant away from home answers. */
        fun candidates(typed: String): List<String> =
            listOfNotNull(HaUrls.normalize(typed), if ("://" in typed || typed.isBlank()) null else HaUrls.normalize("https://${typed.trim()}")).distinct()
    }
}
