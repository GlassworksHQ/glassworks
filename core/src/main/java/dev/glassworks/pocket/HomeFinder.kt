/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.text.TextUtils
import android.view.FocusFinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
import android.widget.ScrollView
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.HaUrls
import dev.glassworks.engine.TypingField
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.PaneTitle
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

private val T = Catalog("pocket")

/** What each of [this] is called on screen, by id: its title, numbered where another one has the same title and address. */
internal fun List<Home>.names(): Map<String, String> = groupBy { it.title to it.host }.values
    .flatMap { same -> same.mapIndexed { i, h -> h.id to if (i == 0) h.title else "${h.title} (${i + 1})" } }.toMap()

/** TalkBack says that it's a button. */
internal fun View.saysButton() {
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Button"
        }
    }
}

/**
 * Where to go when the page can't say it, over the whole screen: to another home, or to a new one. A new one comes from a
 * Home Assistant that answers on this network, or an address typed in. Either has to answer as Home Assistant first.
 *
 * The app's one way to add a home, and as short as it can be until Pocket's own setup takes its place.
 */
@SuppressLint("ViewConstructor")
internal class HomeFinder(context: Context, look: OverlayLook, val why: Why, private val open: Home?, private val homes: List<Home>, private val actions: Actions) : LinearLayout(context) {
    enum class Why {
        /** Someone wants to add a home. */
        ADD,
        /** The open home can't be reached. */
        OTHERS,
        /** Back from the open home's login page. */
        LOGIN,
        /**
         * Whoever answers at the open home's address refused its sign-in (`HaAuth.homeRefused`). Only a person can tell
         * another house from a sign-in that's over.
         */
        REFUSED,
    }

    interface Actions {
        /** Home Assistant answers at [address], learnt from [source] (`HaDiscovery.SOURCE_*`), and calls itself [name] if it said. */
        fun add(address: String, source: String, name: String?, plain: Boolean)
        fun open(id: String)
        /** This is the house whose sign-in was refused: that sign-in is over. */
        fun signInAgain()
        /** Back to what's behind it. */
        fun close()
        /** The sign at the top, which does what Android's Back does. */
        fun back()
    }

    private val ui = Glass(context, look.colors)
    private val c = ui.colors
    private val rose = look.glassRose
    private fun px(v: Int) = ui.px(v.toFloat())
    private val body = LinearLayout(context).apply { orientation = VERTICAL; setPadding(px(20), px(8), px(20), px(24)) }
    private var discovery: HaDiscovery? = null
    private val found = LinkedHashSet<HaDiscovery.Found>()
    private val names = homes.names()

    /** Takes a Home Assistant that answered, while [look] shows. Above init, which opens the first screen. */
    private var heard: (HaDiscovery.Found) -> Unit = {}
    private val others = homes.filter { it.id != open?.id }

    /** The screens someone came through, the one that shows last. */
    private val steps = ArrayDeque<() -> Unit>()

    /** It shows the question, and nobody has gone on from it. */
    val asking get() = why == Why.REFUSED && steps.size == 1

    init {
        orientation = VERTICAL
        setBackgroundColor(c.bg)
        addView(PocketSettings.Sign(context, PocketSettings.Sign.BACK, c.tx).apply {
            contentDescription = T("pocket.homes.close")
            isFocusable = true
            isClickable = true
            saysButton()
            setOnClickListener { actions.back() }
        }, LayoutParams(px(48), px(48)).apply { setMargins(px(6), px(6), 0, 0) })
        addView(ScrollView(context).apply { isVerticalScrollBarEnabled = false; isFocusable = false; addView(body) }, LayoutParams(MATCH_PARENT, 0, 1f))
        go(when {
            why == Why.REFUSED && open != null -> { { ask(open) } }
            why == Why.LOGIN && open != null || why == Why.OTHERS && others.isNotEmpty() -> ::list
            else -> ::look
        })
    }

    /** One screen back. False on the first one. */
    fun back(): Boolean {
        if (steps.size < 2) return false
        steps.removeLast()
        show()
        return true
    }

    private fun go(step: () -> Unit) { steps += step; show() }

    private fun show() {
        body.removeAllViews()
        heard = {}
        steps.last()()
        if (isAttachedToWindow) arrive()
    }

    /** TalkBack starts at the title, and a keyboard at the first thing to pick. */
    private fun arrive() = post {
        if (!isAttachedToWindow) return@post
        if (!isInTouchMode) body.requestFocus()
        body.getChildAt(0)?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        arrive()
    }

    /** Nothing under it gets a touch. Not clickable: that would make it a stop for the keyboard and TalkBack, with no name. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = true

    override fun focusSearch(focused: View?, direction: Int): View? = FocusFinder.getInstance().findNextFocus(this, focused, direction) ?: focused

    private fun title(words: String) {
        PaneTitle.set(this, words)
        body.addView(ui.heading(28f).apply { text = words; PaneTitle.heading(this) }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(20) })
    }

    private fun says(words: String) = body.addView(ui.text(15f, c.mu).apply { text = words; setLineSpacing(px(3).toFloat(), 1f) },
        LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(20) })

    private fun home(h: Home) = body.addView(row(names.getValue(h.id), h.host) { actions.open(h.id) })
    private fun more(words: String = T("pocket.homes.add")) = body.addView(row(words, "") { go(::look) })

    /** The other homes and a new one. From its login page, the open one too: back to that page. */
    private fun list() {
        title(T("pocket.homes.others"))
        if (why == Why.LOGIN && open != null) body.addView(row(names.getValue(open.id), T("pocket.homes.signIn")) { actions.close() })
        others.forEach(::home)
        more()
    }

    /**
     * Which house is this? The answer can be any home at a plain `http` address: it may be known by another address than the
     * one that answered. One over `https` is reached from anywhere, and says nothing of where someone is.
     */
    private fun ask(refused: Home) {
        val here = others.filter { it.base?.startsWith("http://") == true }
        val name = names.getValue(refused.id)
        title(if (here.isEmpty()) T("pocket.homes.here", "home" to name) else T("pocket.homes.which"))
        says(if (here.isEmpty()) T("pocket.homes.here.body") else T("pocket.homes.which.body", "home" to name))
        here.forEach(::home)
        body.addView(row(name, T("pocket.homes.signInAgain")) { actions.signInAgain() })
        if (here.isEmpty() && others.isNotEmpty()) body.addView(row(T("pocket.homes.others"), "") { go(::list) })
        more(if (here.isEmpty()) T("pocket.homes.add") else T("pocket.homes.none"))
    }

    /** One Home Assistant was picked. A home at that address may be the same one, or another house's: only a person knows. */
    private fun picked(address: String, source: String, name: String?, plain: Boolean = false) {
        val same = homes.filter { FrontendUrls.sameOrigin(it.base, address) }
        if (same.isEmpty()) return actions.add(address, source, name, plain)
        go {
            title(T("pocket.homes.already"))
            says(T("pocket.homes.already.body"))
            same.forEach(::home)
            body.addView(row(T("pocket.homes.already.add"), "") { actions.add(address, source, name, plain) })
        }
    }

    /** Home Assistants on this network, as they answer, and an address to type. */
    private fun look() {
        title(T("pocket.homes.add"))
        val list = LinearLayout(context).apply { orientation = VERTICAL; accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
        val looking = ui.text(14f, c.mu).apply { text = T("pocket.homes.looking") }
        body.addView(looking, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(14) })
        body.addView(list)

        body.addView(ui.text(14f, c.mu).apply { text = T("pocket.homes.type") }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(18); bottomMargin = px(10) })
        val address = TypingField(context).apply {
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
                    if (!address.isAttachedToWindow) return@post // gone back meanwhile
                    if (url == null) say(T("pocket.homes.noAnswer")) else {
                        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
                        picked(url, HaDiscovery.SOURCE_MANUAL, null, plain = typed.trim().startsWith("http://", ignoreCase = true))
                    }
                }
            }
        }
        go.setOnClickListener { check() }
        address.setOnEditorActionListener { _, _, _ -> check(); true }
        body.addView(address, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        body.addView(wrong, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8) })
        body.addView(go, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(14) })

        fun shows(one: HaDiscovery.Found) {
            looking.text = T("pocket.homes.found")
            list.addView(row(one.name.ifEmpty { host(one.url) }, host(one.url)) { picked(one.url, HaDiscovery.SOURCE_MDNS, one.name.ifEmpty { null }) })
        }
        found.forEach(::shows)
        heard = { if (found.add(it)) shows(it) }
        looking.postDelayed({ if (found.isEmpty()) looking.text = T("pocket.homes.nothing") }, HaDiscovery.BROWSE_MS)
        finder().start()
    }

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
        saysButton()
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
