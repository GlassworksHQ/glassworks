/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.engine.TypingField
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.Platform
import dev.glassworks.pocket.Home
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.HeadingWidth
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

private val T = Catalog("pocket")

/**
 * One moment of the setup: what's said and asked, at the bottom of the screen where a thumb is, with the plates above it.
 * With large text or a low screen it scrolls. [title] is what TalkBack says as it appears.
 */
@SuppressLint("ViewConstructor")
internal class SetupScene(context: Context, val title: String) : ScrollView(context) {
    val ui = Glass(context)
    val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM; unclipped() }

    /** How far the words keep from the sides. A row to swipe goes all the way. */
    val side = ui.px(22f)

    init {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        unclipped()
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        Platform.paneTitle(this, title)
    }

    /** Where what's said begins, from its top. */
    val contentTop get() = if (column.childCount == 0) height else column.getChildAt(0).top

    fun add(v: View, above: Float = 0f, side: Int = this.side, width: Int = MATCH_PARENT): View {
        column.addView(v, LinearLayout.LayoutParams(width, WRAP_CONTENT).apply { topMargin = ui.px(above); marginStart = side; marginEnd = side })
        return v
    }

    private var headingWidth: HeadingWidth? = null
    private var addressField: EditText? = null
    private val pictures = ArrayList<View>(2)
    private var withPictures = 0f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = MeasureSpec.getSize(widthMeasureSpec) - 2 * side
        headingWidth?.fit(room)
        // Give both choices their illustrations' space before breaking either label.
        for (picture in pictures) picture.visibility = if (room >= withPictures) VISIBLE else GONE
        addressField?.let { field ->
            val space = room - field.compoundPaddingLeft - field.compoundPaddingRight
            val example = when {
                field.paint.measureText(EXAMPLE) <= space -> EXAMPLE
                field.paint.measureText("https://ha.test") <= space -> "https://ha.test"
                else -> "ha.test"
            }
            if (field.hint?.toString() != example) field.hint = example
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun heading(text: String = title) = add(ui.text(HEADING_SP, weight = SEMIBOLD).apply {
        this.text = text
        letterSpacing = -0.028f
        setLineSpacing(0f, 1.06f)
        Platform.heading(this)
        if (resources.configuration.fontScale > 1f) headingWidth = HeadingWidth(this, HEADING_SP)
    })

    fun sub(text: String, above: Float = 8f) = add(ui.text(15f, ui.colors.mu).apply { this.text = text; setLineSpacing(0f, 1.18f) }, above) as TextView

    /** The one white button. */
    fun primary(text: String, above: Float = 22f, tap: () -> Unit) = add(button(text, 16f, Glass.BG, Inter.MEDIUM).apply {
        minHeight = ui.px(52f)
        background = ripple(GradientDrawable().apply { cornerRadius = 26 * ui.dp; setColor(Glass.PRIMARY) }, 26f, OverlayLook.withAlpha(Glass.BG, 0.16f))
        setOnClickListener { tap() }
    }, above) as TextView

    fun other(text: String, above: Float = 4f, tap: () -> Unit) = add(button(text, 14.5f, ui.colors.mu, Inter.REGULAR).apply {
        minHeight = ui.px(48f)
        background = ripple(null, 22f, PRESS)
        setOnClickListener { tap() }
    }, above) as TextView

    private fun button(label: String, sp: Float, color: Int, weight: Int) = ui.text(sp, color, weight).apply {
        text = label
        gravity = Gravity.CENTER
        setPadding(ui.px(16f), ui.px(8f), ui.px(16f), ui.px(8f))
        isFocusable = true
        accessibilityDelegate = AsButton
    }

    /** A choice with its picture: Glassworks Pocket, or a wall panel. */
    fun option(name: String, what: String, picture: View, above: Float = 10f, tap: () -> Unit) = add(card(22f).apply {
        setPadding(ui.px(15f), ui.px(15f), ui.px(15f), ui.px(15f))
        val copy = words(name, 16f, what, 13.5f)
        val gap = ui.px(14f)
        addView(picture, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = gap })
        addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (resources.configuration.fontScale > 1f) {
            pictures.add(picture)
            picture.measure(0, 0)
            val longest = (0 until copy.childCount).maxOf { HeadingWidth.longest(copy.getChildAt(it) as TextView) }
            withPictures = maxOf(withPictures, paddingLeft + paddingRight + picture.measuredWidth + gap + longest)
        }
        press(22f, tap)
    }, above)

    /** A Home Assistant that was found. [tap] null: it's the only one, and the button under it speaks for it. */
    fun home(name: String, address: String, above: Float, tap: (() -> Unit)? = null) = add(card(20f).apply {
        setPadding(ui.px(16f), ui.px(14f), ui.px(16f), ui.px(14f))
        addView(dot(), LinearLayout.LayoutParams(ui.px(19f), ui.px(19f)))
        addView(words(name, 15f, address, 13f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = ui.px(13f) })
        if (tap != null) press(20f, tap)
    }, above)

    /** A green dot and a few words: something works. */
    fun works(text: String) = add(LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(dot(), LinearLayout.LayoutParams(ui.px(19f), ui.px(19f)))
        addView(ui.text(14f, 0xFFD4D4D8.toInt()).apply { this.text = text }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = ui.px(8f) })
    }, 16f)

    fun address(typed: String, go: () -> Unit) = add(TypingField(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Inter.typeface(context, Inter.REGULAR, 16f)
        setTextColor(Glass.TX)
        setHintTextColor(0xFF8B8B95.toInt())
        addressField = this
        setText(typed)
        minHeight = ui.px(52f)
        setPadding(ui.px(16f), ui.px(8f), ui.px(16f), ui.px(8f))
        background = ui.surface(16f, BACKING, OverlayLook.withAlpha(Color.WHITE, 0.16f))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setSingleLine()
        contentDescription = null
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                Platform.hintText(info, T("pocket.setup.address.label"))
            }
        }
        setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_NULL) { go(); true } else false }
    }, 20f) as EditText

    /** What went wrong, said as it appears. */
    fun problem() = add(ui.text(14f, Glass.ROSE).apply {
        visibility = View.GONE
        setLineSpacing(0f, 1.15f)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }, 10f) as TextView

    fun space(dp: Float) = column.addView(View(context), LinearLayout.LayoutParams(1, ui.px(dp)))

    private fun card(radius: Float) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = ui.surface(radius, BACKING, OverlayLook.withAlpha(Color.WHITE, 0.1f))
    }

    private fun LinearLayout.press(radius: Float, tap: () -> Unit) {
        background = ripple(background, radius, PRESS)
        isFocusable = true
        accessibilityDelegate = AsButton
        setOnClickListener { tap() }
    }

    private fun words(first: String, sp: Float, second: String, sp2: Float) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(ui.text(sp, weight = Inter.MEDIUM).apply { text = first })
        if (second.isNotEmpty()) addView(ui.text(sp2, ui.colors.mu).apply { text = second; setLineSpacing(0f, 1.12f) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.px(3f) })
    }

    private fun dot() = View(context).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Glass.GREEN); setStroke(ui.px(5f), OverlayLook.withAlpha(Glass.GREEN, 0.18f)) }
    }

    private fun ripple(content: android.graphics.drawable.Drawable?, radius: Float, press: Int) =
        RippleDrawable(android.content.res.ColorStateList.valueOf(press), content, GradientDrawable().apply { cornerRadius = radius * ui.dp; setColor(Color.WHITE) })

    companion object {
        private const val HEADING_SP = 27f
        private const val SEMIBOLD = 650
        private const val EXAMPLE = "https://home.example.com"
        // Still 6% white over night. Let only 40% of the lamp through behind the hint and the smaller words.
        private val BACKING = OverlayLook.withAlpha(Themes.mix(Glass.BG, Color.WHITE, .1f), .6f)
        private val PRESS = OverlayLook.withAlpha(Color.WHITE, 0.14f)
    }
}

/** What each moment says. Every tap goes to [Taps]. */
internal class SetupScenes(private val context: Context, private val taps: Taps) {
    interface Taps {
        fun pocket()
        fun wallPanel()
        fun wallPanelInstead()
        fun wallPanelAnyway()
        fun typeAddress()
        fun lookAgain()
        fun use(home: HaDiscovery.Found)
        fun tryAddress(typed: String)
        fun askAgain()
        fun openHome(id: String)
        fun addAnyway()
        fun skipPreviews()
        fun open()
    }

    fun choose(phone: Boolean) = SetupScene(context, T("pocket.setup.choose")).apply {
        heading()
        val pocket = { above: Float -> option(T("pocket.name"), T("pocket.setup.choose.pocket"), ModePicture(context, wall = false), above) { taps.pocket() } }
        val wall = { above: Float -> option(T("pocket.setup.choose.wall.name"), T("pocket.setup.choose.wall"), ModePicture(context, wall = true), above) { taps.wallPanel() } }
        if (phone) { pocket(20f); wall(10f) } else { wall(20f); pocket(10f) }
    }

    /** Someone picked Pocket, got somewhere with it ([signedIn], or only an address), and then picked the wall panel. */
    fun leave(signedIn: Boolean) = SetupScene(context, T("pocket.setup.leave")).apply {
        heading()
        sub(if (signedIn) T("pocket.setup.leave.signedIn") else T("pocket.setup.leave.address"))
        primary(T("pocket.wall")) { taps.wallPanelAnyway() }
        other(T("pocket.setup.leave.stay")) { taps.pocket() }
    }

    /** [first]: the app isn't Pocket yet, and may still be a wall panel. */
    fun find(first: Boolean) = SetupScene(context, T("pocket.setup.find")).apply {
        heading()
        sub(T("pocket.setup.find.sub"))
        other(T("pocket.setup.type"), above = 26f) { taps.typeAddress() }
        if (first) other(T("pocket.setup.wall")) { taps.wallPanelInstead() }
    }

    fun found(homes: List<HaDiscovery.Found>): SetupScene {
        val one = homes.singleOrNull()
        if (one == null) return SetupScene(context, T("pocket.setup.several")).apply {
            heading()
            sub(T("pocket.setup.several.sub"))
            homes.forEachIndexed { i, h -> home(nameOf(h), TypedAddress.shown(h.url), if (i == 0) 20f else 10f) { taps.use(h) } }
            other(T("pocket.setup.type"), above = 14f) { taps.typeAddress() }
        }
        return SetupScene(context, T("pocket.setup.found")).apply {
            heading()
            sub(T("pocket.setup.found.sub"))
            home(nameOf(one), TypedAddress.shown(one.url), 20f)
            primary(T("pocket.setup.found.yes")) { taps.use(one) }
            other(T("pocket.setup.found.other")) { taps.typeAddress() }
        }
    }

    /** [why]: what to say of the search that found nothing, or null when someone chose to type. [first] as in [find]. */
    fun lost(why: String?, typed: String, first: Boolean): Lost {
        val scene = SetupScene(context, T("pocket.setup.lost"))
        scene.heading()
        scene.sub(why ?: T("pocket.setup.lost.typing"))
        lateinit var field: EditText
        field = scene.address(typed) { taps.tryAddress(field.text.toString()) }
        val problem = scene.problem()
        val go = scene.primary(T("pocket.setup.continue")) { taps.tryAddress(field.text.toString()) }
        scene.other(T("pocket.setup.lookAgain")) { taps.lookAgain() }
        if (first) scene.other(T("pocket.setup.wall")) { taps.wallPanelInstead() }
        return Lost(scene, field, problem, go)
    }

    class Lost(val scene: SetupScene, val field: EditText, private val problem: TextView, private val go: TextView) {
        fun checking(on: Boolean) {
            go.isEnabled = !on
            go.alpha = if (on) 0.6f else 1f
            go.text = if (on) T("pocket.setup.checking") else T("pocket.setup.continue")
            if (on) problem.visibility = View.GONE
        }

        fun says(text: String) { checking(false); problem.text = text; problem.visibility = View.VISIBLE }
    }

    /** The homes someone has at the address they picked ([same]): it may be one of them, or another house with the same address. */
    fun already(same: List<Home>, names: Map<String, String>) = SetupScene(context, T("pocket.homes.already")).apply {
        heading()
        sub(T("pocket.homes.already.body"))
        same.forEachIndexed { i, h -> home(names.getValue(h.id), h.host, if (i == 0) 20f else 10f) { taps.openHome(h.id) } }
        other(T("pocket.homes.already.add"), above = 14f) { taps.addAnyway() }
    }

    /** All is known, and Android couldn't write it down. */
    fun notSaved() = SetupScene(context, T("pocket.homes.notSaved")).apply {
        heading()
        space(8f)
        primary(T("pocket.setup.tryAgain")) { taps.open() }
    }

    /** Signed in, and Home Assistant hasn't said yet who that is. */
    fun waiting() = SetupScene(context, T("pocket.setup.signedIn")).apply {
        heading()
        sub(T("pocket.setup.hello.sub"))
        space(44f)
    }

    fun hello(account: HomeAccount, home: String) =
        SetupScene(context, if (account.firstName.isEmpty()) T("pocket.setup.hello.noName") else T("pocket.setup.hello", "name" to account.firstName)).apply {
            if (account.firstName.isNotEmpty()) { add(SetupFace(context, account.firstName, account.look), width = WRAP_CONTENT); space(16f) }
            heading()
            sub(T("pocket.setup.hello.sub"))
            works(T("pocket.setup.hello.connected", "home" to home))
            space(44f)
        }

    fun noAnswer(host: String) = SetupScene(context, T("pocket.setup.noAnswer")).apply {
        heading()
        sub(T("pocket.setup.noAnswer.sub", "host" to host))
        primary(T("pocket.setup.tryAgain")) { taps.askAgain() }
        other(T("pocket.setup.noAnswer.open")) { taps.skipPreviews() }
    }

    /** The row of dashboards goes into [Pick.row] once it knows its size. */
    fun pick(dashboards: List<HomeAccount.Dashboard>, look: HomeLook, cardW: Int, cardH: Int, wide: Float, start: Int, beside: Boolean): Pick {
        val scene = SetupScene(context, T("pocket.setup.pick"))
        val name = scene.ui.text(15f, weight = Inter.MEDIUM).apply { gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val note = scene.ui.text(13f, scene.ui.colors.mu).apply { gravity = Gravity.CENTER }
        lateinit var open: TextView
        val cards = dashboards.mapIndexed { i, d ->
            DashboardCard(context, OutlineArt(context, titleOf(d), d.outline, look), wide).apply {
                contentDescription = T("pocket.setup.pick.card", "name" to titleOf(d), "n" to i + 1, "count" to dashboards.size)
            }
        }
        val row = CardRow(context, cards, cardW, cardH) { i ->
            val d = dashboards[i]
            name.text = titleOf(d)
            note.text = when {
                d.default -> T("pocket.setup.pick.default")
                d.outline.views > 1 -> T("pocket.setup.pick.views", "count" to d.outline.views)
                else -> ""
            }
            open.text = T("pocket.setup.pick.open", "name" to titleOf(d))
        }
        scene.heading()
        scene.sub(T("pocket.setup.pick.sub"))
        if (!beside) scene.add(row, side = 0)
        scene.add(name, if (beside) 20f else 0f)
        scene.add(note, 2f)
        open = scene.primary("", above = 14f) { taps.open() }
        row.choose(start)
        return Pick(scene, row)
    }

    class Pick(val scene: SetupScene, val row: CardRow)

    /** Nothing said: the plates alone. */
    fun quiet(title: String) = SetupScene(context, title)

    companion object {
        fun nameOf(h: HaDiscovery.Found): String = h.name.ifEmpty { T("pocket.setup.homeAssistant") }
        fun titleOf(d: HomeAccount.Dashboard): String = d.title.ifEmpty { if (d.at == HomeAccount.OVERVIEW) T("pocket.setup.pick.overview") else T("pocket.setup.pick.home") }
    }
}

/** TalkBack says "button" for a view that's one by what it does. */
internal object AsButton : View.AccessibilityDelegate() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        info.className = Button::class.java.name
    }
}
