/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import dev.glassworks.brand.Tokens
import dev.glassworks.radio.radioText
import dev.glassworks.ui.DetailRow
import dev.glassworks.ui.Inter
import dev.glassworks.ui.QrCode
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.TypingField
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ZigbeeStack
import dev.glassworks.radio.ui.RadioFollowUp.Action
import dev.glassworks.radio.ui.RadioFollowUp.Health
import dev.glassworks.radio.ui.RadioFollowUp.Request
import dev.glassworks.ui.Glass
import dev.glassworks.ui.TightRow
import dev.glassworks.ui.Wrap

/**
 * The settings menu's Radio section: the modes as chips ([tiles], #63: the one in effect lit; tapping
 * another asks to switch) and under it [panel] (the owner's design "B"): a header strip in the role's colour with a status pill, then what
 * to do next (RadioFollowUp.Card: QR code, settings, buttons, the dataset field behind Advanced, "How does
 * this work?"). Tapping another tile previews that role with "Turn on …"; switching, leaving and the stack
 * change ask first in a centred dialog ([onAsk], drawn by [RadioDialog]). Also shown: Off as an empty
 * state, "Starting …" while a role starts, and a refused switch in plain words.
 *
 * Every request goes through [onRun] to the same RadioController calls as the Home Assistant entities.
 * Views are made once and updated on every [bind] (every couple of seconds while the menu is open), so
 * the dataset field keeps its focus and text. Main thread only.
 */
class RadioSectionView(
    private val context: Context,
    supportedModes: Set<RadioMode> = RadioMode.entries.toSet(),
) {

    var onRun: ((Request, (String?) -> Unit) -> Unit)? = null
    /** `Thread dataset` typed or pasted on the panel: null = handed over, else why not. */
    var onDataset: ((String) -> String?)? = null
    var onFieldFocus: ((View) -> Unit)? = null
    /**
     * Show [RadioFollowUp.Ask] and call back with the answer: true = go ahead, false = Cancel, null = closed without an
     * answer (Back, the menu closed). Only Cancel on the backup question switches back.
     */
    var onAsk: ((RadioFollowUp.Ask, (Boolean?) -> Unit) -> Unit)? = null
    /** Close a question that no longer applies, without choosing either answer. */
    var onDismissAsk: (() -> Unit)? = null

    val flow = RadioFollowUp.Flow()
    private val s = SetupStyle(context)

    // The settings host keeps native views across model rebuilds, including language changes.
    private val captions = mutableListOf<() -> Unit>()
    private fun TextView.caption(words: () -> String) = apply {
        text = words()
        captions += { text = words() }
    }
    private var language = radioText.language()
    private var facts: RadioFollowUp.Facts? = null
    /** A tile tapped that isn't the active role: the panel previews it. */
    private var selected: RadioMode? = null
    /** The last mode switch that was refused, and why (RadioController's status). */
    private var refused: Pair<RadioMode, String>? = null
    private var moreOpen = false
    private var datasetOpen = false
    private var datasetResult: Pair<Boolean, String>? = null
    /** The backup question was put for the agent's current wait (#2821): not again until the wait ends. */
    private var backupAsked: String? = null

    // ------------------------------------------------------------------ the picker

    /**
     * Turned on at the section's top right and not given a mode yet: the picker shows, the radio stays
     * off until a role is picked (#63 round 2).
     */
    var choosing = false

    /** Design C (#63 round 2), as setup's radio step: Zigbee or Thread, then the role. Tapping another role asks to switch. */
    val tiles = RadioTechPicker(context, supportedModes).apply { onPick = { m -> tap(m) } }

    /**
     * The lit role: the one being asked about (it stays lit behind the dialog until Cancel, #2827), else the one
     * starting, else the one in effect.
     */
    private fun bindChips(f: RadioFollowUp.Facts) {
        val asked = (flow.asking?.request as? Request.Mode)?.mode
        val starting = (flow.running as? Request.Mode)?.mode ?: flow.switching
        tiles.chosen = (asked ?: starting ?: f.mode).takeIf { it != RadioMode.OFF }
        tiles.isEnabled = flow.running == null
        tiles.visibility = if (f.mode != RadioMode.OFF || choosing || starting != null || asked != null) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ panel: header strip

    private val headerText = s.text(13f, SetupStyle.MU, SetupStyle.MEDIUM).apply { letterSpacing = 0.12f; setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
    private val headerPill = s.pill("", SetupStyle.GREEN)
    internal val header = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(s.px(20f), s.px(12f), s.px(16f), s.px(12f))
        addView(headerText, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = s.px(10f) })
        addView(headerPill)
    }

    // ------------------------------------------------------------------ panel: Off (empty state)

    private val offLeave = s.button(Action.THREAD_LEAVE.label, accent = false).apply { danger(this); setOnClickListener { handle(Request.Act(Action.THREAD_LEAVE)) } }
    private val offNote = s.text(14f, SetupStyle.FA, SetupStyle.REGULAR).apply { gravity = Gravity.CENTER }
    private var legendModes: Set<RadioMode>? = null
    private val legendRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    internal fun updateModes(modes: Set<RadioMode>) {
        tiles.updateModes(modes)
        if (legendModes == modes) return
        legendModes = modes
        drawn = null // its tiles are new
        legendRow.removeAllViews()
        val hasZigbee = RadioMode.ZIGBEE_TCP in modes || RadioMode.ZIGBEE_ROUTER in modes
        val hasThread = RadioMode.THREAD in modes || RadioMode.THREAD_ROUTER in modes
        if (hasZigbee) legendRow.addView(legend(RoleStyle.ZIGBEE, "Zigbee"), LinearLayout.LayoutParams(-2, -2).apply { if (hasThread) marginEnd = s.px(22f) })
        if (hasThread) legendRow.addView(legend(RoleStyle.THREAD, "Thread"))
    }

    init { updateModes(supportedModes) }

    private val offBlock = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(s.px(24f), s.px(22f), s.px(24f), s.px(22f))
        addView(s.text(26f, SetupStyle.TX, SetupStyle.REGULAR).caption { radioText("radio.offTitle") }.apply { gravity = Gravity.CENTER })
        addView(s.text(17f, SetupStyle.MU, SetupStyle.REGULAR).caption { radioText("radio.offBody") }.apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = s.px(4f) })
        addView(legendRow, LinearLayout.LayoutParams(-2, -2).apply { topMargin = s.px(14f) })
        addView(offNote, LinearLayout.LayoutParams(-2, -2).apply { topMargin = s.px(16f) })
        addView(offLeave, LinearLayout.LayoutParams(-2, -2).apply { topMargin = s.px(10f) })
    }

    // ------------------------------------------------------------------ panel: preview of a tapped role

    private val previewPitch = s.text(19f, SetupStyle.TX, SetupStyle.REGULAR).apply { setLineSpacing(0f, 1.2f) }
    private val previewSub = s.text(15.5f, SetupStyle.MU, SetupStyle.REGULAR).apply { setLineSpacing(0f, 1.2f) }
    private val previewGo = s.button("", accent = true).apply { setOnClickListener { selected?.let { handle(Request.Mode(it)) } } }
    private val previewBlock = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(s.px(20f), s.px(16f), s.px(20f), s.px(18f))
        addView(previewPitch)
        addView(previewSub, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(6f) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(previewGo, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = s.px(10f) })
            addView(s.button("", accent = false).caption { radioText("radio.cancel") }.apply { setOnClickListener { selected = null; rebind() } })
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = s.px(16f) })
    }

    // ------------------------------------------------------------------ panel: starting / refused

    private val startTitle = s.text(20f, SetupStyle.TX, SetupStyle.REGULAR)
    private val startSub = s.text(15.5f, SetupStyle.MU, SetupStyle.REGULAR).apply { setLineSpacing(0f, 1.2f); maxLines = 3; ellipsize = TextUtils.TruncateAt.END }
    private val startBar = Indeterminate(context)
    /** While the agent waits for the backup and its question isn't open (answered by Back): asks it again. */
    private val startBackup = s.button("", accent = true).caption { radioText("radio.backupContinue") }.apply { setOnClickListener { facts?.let { handle(RadioFollowUp.backupRequest(it)) } } }
    private val startResult = s.text(14.5f, SetupStyle.MU, SetupStyle.REGULAR).apply { setLineSpacing(0f, 1.2f) }
    private val startBlock = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(s.px(20f), s.px(16f), s.px(20f), s.px(20f))
        addView(startTitle)
        addView(startSub, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(4f) })
        addView(startBar, LinearLayout.LayoutParams(-1, s.px(6f)).apply { topMargin = s.px(16f) })
        addView(startBackup, LinearLayout.LayoutParams(-2, -2).apply { topMargin = s.px(14f) })
        addView(startResult, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(8f) })
    }

    private val refusedText = s.text(18f, SetupStyle.TX, SetupStyle.REGULAR).apply { setLineSpacing(0f, 1.25f) }
    private val stillDot = StatusDot(context, SetupStyle.GREEN, 9f, halo = false)
    private val stillText = s.text(15f, SetupStyle.MU, SetupStyle.REGULAR)
    private val refusedBlock = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(s.px(20f), s.px(16f), s.px(20f), s.px(18f))
        addView(refusedText)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(stillDot, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = s.px(8f) })
            addView(stillText)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(10f) })
        addView(s.button("", accent = false).caption { radioText("radio.dismiss") }.apply { setOnClickListener { refused = null; flow.dismissResult(); rebind() } },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = s.px(14f) })
    }

    // ------------------------------------------------------------------ panel: the active role

    private val qrImage = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private var qrFor: String? = null
    private val qrBox = FrameLayout(context).apply {
        background = GradientDrawable().apply { cornerRadius = 18 * s.dp; setColor(Color.WHITE) }
        setPadding(s.px(10f), s.px(10f), s.px(10f), s.px(10f))
        addView(qrImage, FrameLayout.LayoutParams(-1, -1))
    }
    private val info = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var infoFor: List<Any?>? = null
    private var under = false
    private var failed = false

    /** The code to scan and what's typed off beside it, while the card has an address. */
    internal val toCopy: View?
        get() = infoRow.takeIf { hasAddress && activeBlock.visibility == View.VISIBLE }
    private var hasAddress = false

    /** [header]'s pill as a picture, for where the header has no room. The same one until it says something else. */
    internal val sign: Drawable
        get() = signIs?.takeIf { (says, _) -> says == headerPill.text.toString() }?.second
            ?: s.picture(s.pill(headerPill.text.toString(), headerPill.currentTextColor)).also { signIs = headerPill.text.toString() to it }
    private var signIs: Pair<String, Drawable>? = null
    private val stateText = s.text(15.5f, SetupStyle.TX, SetupStyle.REGULAR).apply { setLineSpacing(0f, 1.2f) }
    private val badge = s.pill("", SetupStyle.MU)
    private val stateRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(stateText, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = s.px(10f) })
        addView(badge)
    }
    private val stackSegments = ZigbeeStack.entries.associateWith { z ->
        s.text(14.5f, SetupStyle.MU, SetupStyle.MEDIUM).apply {
            caption { RadioFollowUp.stackTitle(z) }
            setPadding(s.px(14f), s.px(8f), s.px(14f), s.px(8f))
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { handle(Request.Stack(z)) }
        }
    }
    /** The name and the two stacks: on to a line of their own, then one under the other, where the words are long. */
    private val stackRow = Wrap(context, s.px(12f), s.px(8f)).apply {
        addView(s.text(15f, SetupStyle.MU, SetupStyle.MEDIUM).caption { radioText("radio.stack") })
        addView(TightRow(context, 0).apply {
            background = s.glass(14f)
            setPadding(s.px(3f), s.px(3f), s.px(3f), s.px(3f))
            stackSegments.values.forEach { addView(it) }
        })
    }
    private val actionRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    /** Joining is the way forward (accent); the Leave actions are ghosts. */
    private val primaryActions = setOf(Action.ROUTER_JOIN, Action.THREAD_JOIN_HA)
    private val actionButtons = Action.entries.associateWith { a ->
        s.button(a.label, accent = a in primaryActions).apply {
            if (a !in primaryActions) danger(this)
            setOnClickListener { handle(Request.Act(a)) }
        }
    }
    private val result = s.text(14.5f, SetupStyle.MU, SetupStyle.REGULAR).apply { setLineSpacing(0f, 1.2f) }

    // Thread dataset, write-only, behind "Advanced" (collapsed by default).
    private val datasetToggle = s.text(15f, SetupStyle.MU, SetupStyle.MEDIUM).apply {
        isClickable = true
        setPadding(0, s.px(6f), 0, s.px(6f))
        setOnClickListener { datasetOpen = !datasetOpen; rebind() }
    }
    private val datasetEdit = TypingField(context).apply {
        textSize = 15f
        setTextColor(SetupStyle.TX)
        setHintTextColor(SetupStyle.FA)
        hint = radioText("radio.pasteHint")
        setSingleLine() // before the type: after it, it would show the dataset, its network key too, in place of the dots
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        typeface = Inter.typeface(context, SetupStyle.REGULAR, 15f) // password fields default to monospace
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        background = s.glass(14f)
        setPadding(s.px(14f), s.px(10f), s.px(14f), s.px(10f))
        setOnFocusChangeListener { v, has -> if (has) onFieldFocus?.invoke(v) }
        setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { submitDataset(); true } else false }
    }
    private val datasetMsg = s.text(13.5f, SetupStyle.MU, SetupStyle.REGULAR).apply { setLineSpacing(0f, 1.2f) }
    private val datasetBody = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(s.text(13.5f, SetupStyle.MU, SetupStyle.REGULAR).apply {
            caption { RadioFollowUp.DATASET_HINT + " " + RadioFollowUp.DATASET_KEY }
            setLineSpacing(0f, 1.2f)
        })
        addView(TightRow(context, s.px(8f), share = 0.4f).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(datasetEdit, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = s.px(10f) })
            addView(s.button("", accent = false).caption { radioText("radio.setDataset") }.apply { setOnClickListener { submitDataset() } })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(8f) })
        addView(datasetMsg, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(6f) })
    }
    private val datasetBox = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(datasetToggle)
        addView(datasetBody, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(4f) })
    }
    private val note = s.text(14f, SetupStyle.FA, SetupStyle.REGULAR).apply { setLineSpacing(0f, 1.25f) }
    private val moreToggle = s.text(15f, SetupStyle.MU, SetupStyle.MEDIUM).apply {
        isClickable = true
        setPadding(0, s.px(6f), 0, s.px(6f))
        setOnClickListener { moreOpen = !moreOpen; rebind() }
    }
    private val moreBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var moreFor: List<String>? = null

    private val letters = context.resources.configuration.fontScale
    // The serial path or border router URL is there to be typed off, so it's whole and in sight, in setup too: beside the
    // code, and over it on a narrow screen or with very large letters. It fits there at any size of theirs
    // ([SetupStyle.line]), so the limit grows less than they do.
    private val infoRow = DetailRow(
        info, qrBox.apply { layoutParams = LinearLayout.LayoutParams(s.px(QR_DP), s.px(QR_DP)) }, s.px(20f),
        stackBelow = s.px(BESIDE_DP * (1f + (letters - 1f).coerceAtLeast(0f) * BESIDE_GROWS)), companionFirst = true, align = Gravity.TOP, wordsLead = true,
    ) {
        under = it
        facts?.let { f -> writeInfo(RadioFollowUp.card(f, RadioFollowUp.Place.SETTINGS)) }
    }
    private val activeBlock = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(s.px(20f), s.px(16f), s.px(20f), s.px(16f))
        addView(infoRow, LinearLayout.LayoutParams(-1, -2))
        addView(stateRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(12f) })
        addView(stackRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(12f) })
        addView(actionRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(14f) })
        addView(result, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(8f) })
        addView(datasetBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(8f) })
        addView(note, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(8f) })
        addView(moreToggle, LinearLayout.LayoutParams(-2, -2).apply { topMargin = s.px(6f) })
        addView(moreBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(2f) })
    }

    val panel: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(header, LinearLayout.LayoutParams(-1, -2))
        addView(offBlock, LinearLayout.LayoutParams(-1, -2))
        addView(previewBlock, LinearLayout.LayoutParams(-1, -2))
        addView(startBlock, LinearLayout.LayoutParams(-1, -2))
        addView(refusedBlock, LinearLayout.LayoutParams(-1, -2))
        addView(activeBlock, LinearLayout.LayoutParams(-1, -2))
        background = s.glass(20f)
        clipToOutline = true
    }

    // ------------------------------------------------------------------ binding

    fun bind(f: RadioFollowUp.Facts) {
        if (language != radioText.language()) {
            language = radioText.language()
            captions.forEach { it() }
            datasetEdit.hint = radioText("radio.pasteHint")
            datasetResult = null
            if (flow.running == null) flow.finish(null)
        }
        val modeChanged = facts?.mode != f.mode
        facts = f
        flow.tick(f.status)
        flow.settle(f)
        if (modeChanged) {
            if (selected == f.mode) selected = null
            moreOpen = false; datasetOpen = false; datasetResult = null; datasetEdit.setText("")
        }
        askBackup(f)
        if (looks() != drawn) rebind()
    }

    /** What the card was last drawn from ([looks]). Setup and the settings bind it every couple of seconds, mostly with the same radio. */
    private var drawn: List<Any?>? = null

    /** Everything [rebind] draws from. The status in the panel's language comes as a function, a new one with every reading: by its words. */
    private fun looks(): List<Any?>? = facts?.let { f ->
        listOf(f.copy(panelDetail = null), f.panelDetail?.invoke(), language, flow.running, flow.switching, flow.asking, flow.result,
            selected, refused, choosing, moreOpen, datasetOpen, datasetResult, onAsk != null, context.resources.configuration.screenWidthDp)
    }

    /**
     * The agent waits for a backup before it replaces the radio's firmware (#2821): ask once per wait, by itself, as
     * soon as the status says so. Not while a request runs (a confirm on its way) or another question is open; after
     * Cancel or Back, the card's button asks again.
     */
    private fun askBackup(f: RadioFollowUp.Facts) {
        val wait = f.status.takeIf { RadioFollowUp.backupWaiting(f) }
        val open = flow.asking?.request as? Request.Backup
        if (open != null && !sameBackupWait(open, f)) {
            flow.cancel()
            onDismissAsk?.invoke()
        }
        if (wait != backupAsked) backupAsked = null
        if (wait == null || backupAsked != null || flow.running != null || flow.asking != null || onAsk == null) return
        backupAsked = wait
        handle(RadioFollowUp.backupRequest(f))
    }

    private fun sameBackupWait(request: Request.Backup, f: RadioFollowUp.Facts): Boolean =
        f.status == backupAsked && RadioFollowUp.backupWaiting(f) && RadioFollowUp.backupRequest(f) == request

    /** Previews (RadioMockups): a tapped tile, an open disclosure, a refused switch. Public for the mock-ups. */
    fun previewSelect(m: RadioMode?) { selected = m; rebind() }
    fun previewOpen(more: Boolean = false, dataset: Boolean = false) { moreOpen = more; datasetOpen = dataset; rebind() }
    fun previewRefused(m: RadioMode, status: String) { refused = m to status; rebind() }

    private fun rebind() {
        val f = facts ?: return
        drawn = looks()
        val health = RadioFollowUp.health(f)
        bindChips(f)
        // A switch shows as starting from its confirmation until the agent reports it running or failed (#2823).
        val runningMode = (flow.running as? Request.Mode)?.mode ?: flow.switching
        val ref = refused
        val sel = selected?.takeIf { it != f.mode && runningMode == null }
        val view = when {
            runningMode != null -> Show.STARTING
            ref != null -> Show.REFUSED
            sel != null -> Show.PREVIEW
            f.mode == RadioMode.OFF && health != Health.ERROR -> Show.OFF
            health == Health.STARTING -> Show.STARTING
            else -> Show.ACTIVE
        }
        offBlock.visibility = if (view == Show.OFF) VISIBLE else GONE
        previewBlock.visibility = if (view == Show.PREVIEW) VISIBLE else GONE
        startBlock.visibility = if (view == Show.STARTING) VISIBLE else GONE
        refusedBlock.visibility = if (view == Show.REFUSED) VISIBLE else GONE
        activeBlock.visibility = if (view == Show.ACTIVE) VISIBLE else GONE
        startBar.running = view == Show.STARTING

        val role = when (view) {
            Show.PREVIEW -> sel!!
            Show.REFUSED -> ref!!.first
            Show.STARTING -> runningMode ?: f.mode
            else -> f.mode
        }
        val hue = RoleStyle.hue(role)
        header.visibility = if (view == Show.OFF) GONE else VISIBLE
        header.background = GradientDrawable().apply {
            val r = 20 * s.dp
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setColor(RoleStyle.tint(hue, 0.14f))
        }
        headerText.text = RoleStyle.header(role)
        headerText.setTextColor(hue)
        val (pillText, pillColor) = when (view) {
            Show.PREVIEW -> (if (RadioStep.OPTIONS.any { it.mode == role && it.experimental }) radioText("radio.experimental") else radioText("radio.offNow")) to SetupStyle.FA
            Show.STARTING -> (if (RadioFollowUp.backupWaiting(f) && role == f.mode) radioText("radio.waiting") else radioText("radio.starting")) to SetupStyle.AMBER
            Show.REFUSED -> radioText("radio.notStarted") to SetupStyle.ROSE
            else -> health.label to healthColor(health)
        }
        setPill(headerPill, pillText, pillColor)
        if (view == Show.PREVIEW && f.mode == role) setPill(headerPill, radioText("radio.on"), SetupStyle.GREEN)

        when (view) {
            Show.OFF -> bindOff(f)
            Show.PREVIEW -> bindPreview(f, role)
            Show.STARTING -> bindStarting(f, role)
            Show.REFUSED -> bindRefused(f, ref!!)
            Show.ACTIVE -> bindActive(f, health)
        }
    }

    private enum class Show { OFF, PREVIEW, STARTING, REFUSED, ACTIVE }

    private fun bindOff(f: RadioFollowUp.Facts) {
        val c = RadioFollowUp.card(f, RadioFollowUp.Place.SETTINGS)
        val leave = Action.THREAD_LEAVE in c.actions && onAsk != null // it asks first
        offNote.text = c.note.orEmpty()
        offNote.visibility = if (leave && c.note != null) VISIBLE else GONE
        offLeave.visibility = if (leave) VISIBLE else GONE
        busy(offLeave, Action.THREAD_LEAVE)
    }

    private fun bindPreview(f: RadioFollowUp.Facts, m: RadioMode) {
        previewPitch.text = RadioFollowUp.pitch(m)
        val sameTech = RoleStyle.hue(m) == RoleStyle.hue(f.mode)
        previewSub.text = when {
            f.mode == RadioMode.OFF || m == RadioMode.OFF -> ""
            !sameTech -> radioText("radio.exclusive", "mode" to titleOf(f.mode))
            else -> radioText("radio.modeStops", "mode" to titleOf(f.mode))
        }
        previewSub.visibility = if (previewSub.text.isEmpty()) GONE else VISIBLE
        previewGo.text = if (m == RadioMode.OFF) radioText("radio.stop") else radioText("radio.startMode", "mode" to titleOf(m).substringBefore(" ("))
    }

    private fun bindStarting(f: RadioFollowUp.Facts, m: RadioMode) {
        val switching = flow.running is Request.Mode || flow.switching != null
        startTitle.text = when {
            m == RadioMode.OFF -> radioText("radio.turningOff")
            switching && f.mode != m ->
                radioText("radio.startingFrom", "mode" to titleOf(m), "from" to titleOf(f.mode))
            else -> radioText("radio.startingMode", "mode" to titleOf(m))
        }
        // "applying <mode>: waiting for zigbeed" -> "Waiting for zigbeed"
        val detail = f.status.substringAfter(": ", "").ifEmpty { radioText("radio.duration") }.replaceFirstChar { it.uppercase() }
        // Until the agent works on this mode, its status still describes the old one: say what happens instead.
        val agentOnIt = f.mode == m && f.status.trim().startsWith("applying ${m.label}")
        val waiting = f.mode == m && RadioFollowUp.backupWaiting(f)
        startSub.text = when {
            waiting -> radioText("radio.waitingBackup")
            flow.running != null || (switching && !agentOnIt) -> radioText("radio.restartDelay")
            else -> detail
        }
        startBar.visibility = if (waiting) GONE else VISIBLE
        startBackup.visibility = if (waiting && flow.running == null && flow.asking == null && onAsk != null) VISIBLE else GONE
        val msg = if (flow.running is Request.Backup) radioText("radio.continuing") else flow.result
        startResult.text = msg.orEmpty()
        startResult.visibility = if (msg == null) GONE else VISIBLE
    }

    private fun bindRefused(f: RadioFollowUp.Facts, r: Pair<RadioMode, String>) {
        refusedText.text = RadioFollowUp.refusedText(r.second)
        stillText.text = if (f.mode == RadioMode.OFF) radioText("radio.staysOff") else radioText("radio.stillRunning", "mode" to titleOf(f.mode))
        stillDot.visibility = if (f.mode == RadioMode.OFF) GONE else VISIBLE
    }

    /** In setup, which has no dialogs, the card may end soon on a small screen. */
    private val inSetup get() = onAsk == null

    /** What's typed off comes before the rest: a small screen ends soon after it. */
    private val leads get() = under || inSetup && (failed || letters > 1f)

    /** What to do, and what to type. */
    private fun writeInfo(c: RadioFollowUp.Card) {
        info.removeAllViews()
        hasAddress = c.kv.any { it.isAddress }
        fun add(v: View, top: Float) = info.addView(v, lp(if (info.childCount == 0) 0f else top))
        fun kv(kv: RadioFollowUp.Kv, label: Boolean = true) {
            if (label) add(s.label(kv.label), 10f)
            add(s.line(kv.value, if (kv.big) 26f else 18.5f, SetupStyle.TX, if (kv.big) SetupStyle.LIGHT else SetupStyle.MEDIUM), 0f)
        }
        val typedFirst = leads && c.kv.isNotEmpty()
        if (typedFirst) c.kv.sortedByDescending { it.isAddress }.forEach { kv(it) }
        c.headline?.let {
            add(s.text(28f, SetupStyle.TX, SetupStyle.REGULAR).apply { text = it }, 0f)
            c.subline?.let { sub -> add(s.text(16f, SetupStyle.MU, SetupStyle.REGULAR).apply { text = sub; setLineSpacing(0f, 1.2f) }, 2f) }
        }
        if (c.title.isNotEmpty()) add(s.text(18.5f, SetupStyle.TX, SetupStyle.MEDIUM).apply { text = c.title }, if (typedFirst) 14f else 0f)
        if (typedFirst) return // "Then enter this URL:" would point at nothing
        c.lines.forEach { l -> add(s.text(15f, SetupStyle.MU, SetupStyle.REGULAR).apply { text = l; setLineSpacing(0f, 1.25f) }, 6f) }
        // That line is the URL's label.
        c.kv.forEach { kv(it, label = !it.big || c.lines.isEmpty()) }
    }

    private fun stateLeads(leads: Boolean) {
        if ((activeBlock.getChildAt(0) === stateRow) == leads) return
        activeBlock.removeView(stateRow)
        activeBlock.addView(stateRow, if (leads) 0 else 1)
        for (i in 0..1) (activeBlock.getChildAt(i).layoutParams as LinearLayout.LayoutParams).topMargin = if (i == 0) 0 else s.px(12f)
    }

    private val RadioFollowUp.Kv.isAddress get() = "://" in value

    private fun bindActive(f: RadioFollowUp.Facts, health: Health) {
        val c = RadioFollowUp.card(f, RadioFollowUp.Place.SETTINGS)
        // what to do (rebuilt only when it changes)
        failed = health == Health.ERROR
        val key = listOf(c.title, c.headline, c.subline, c.lines, c.kv, leads)
        if (key != infoFor) {
            infoFor = key
            writeInfo(c)
        }
        val q = c.qr
        if (q != null) {
            if (qrFor != q.url) { qrImage.setImageBitmap(QrCode.bitmap(q.url, s.px(QR_DP))); qrFor = q.url }
            qrBox.visibility = VISIBLE
            qrBox.contentDescription = q.caption
        } else qrBox.visibility = GONE

        // live state: the role's own line, or what went wrong
        val state = if (health == Health.ERROR) RadioFollowUp.statusDetail(f) else c.state
        stateText.text = state.orEmpty()
        stateText.setTextColor(if (health == Health.ERROR) SetupStyle.ROSE else SetupStyle.TX)
        stateText.visibility = if (state == null) GONE else VISIBLE
        badge.visibility = if (c.badge == null) GONE else VISIBLE
        c.badge?.let { setPill(badge, it, SetupStyle.MU) }
        stateRow.visibility = if (state == null && c.badge == null) GONE else VISIBLE
        // In setup what went wrong comes first: a small screen may end before what's under the code.
        stateLeads(failed && inSetup)

        val running = flow.running
        // Controls that ask first need somewhere to ask (onAsk); setup has none, so they're left out there.
        stackRow.visibility = if (c.stackChoice && onAsk != null) VISIBLE else GONE
        stackSegments.forEach { (z, b) ->
            val on = f.stack == z
            b.setTextColor(if (on) SetupStyle.BG else SetupStyle.MU)
            b.background = if (on) GradientDrawable().apply { cornerRadius = 11 * s.dp; setColor(SetupStyle.TX) } else null
            b.isEnabled = running == null
        }

        val actions = c.actions.filter { a -> onAsk != null || RadioFollowUp.ask(Request.Act(a), f) == null }
        // Three actions (Join, Leave Zigbee, Leave Thread) don't fit side by side on a 500 dp portrait panel: stack them.
        val stacked = stackActions(actions.size, context.resources.configuration.screenWidthDp)
        val wantOrientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (actionRow.orientation != wantOrientation || actionRow.childCount != actions.size ||
            actions.withIndex().any { (i, a) -> actionRow.getChildAt(i) !== actionButtons[a] }) {
            actionRow.removeAllViews()
            actionRow.orientation = wantOrientation
            actionRow.gravity = if (stacked) Gravity.START else Gravity.CENTER_VERTICAL
            actions.forEachIndexed { i, a ->
                (actionButtons.getValue(a).parent as? LinearLayout)?.removeView(actionButtons.getValue(a))
                val lp = if (stacked) LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = s.px(10f) }
                else LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) marginStart = s.px(10f) }
                actionRow.addView(actionButtons.getValue(a), lp)
            }
        }
        actionRow.visibility = if (actions.isEmpty()) GONE else VISIBLE
        actions.forEach { busy(actionButtons.getValue(it), it) }
        val msg = if (running is Request.Stack) radioText("radio.switchingStack") else flow.result
        result.text = msg.orEmpty()
        result.visibility = if (msg == null) GONE else VISIBLE

        datasetBox.visibility = if (c.datasetField) VISIBLE else GONE
        datasetToggle.text = RadioFollowUp.DATASET_DISCLOSURE + if (datasetOpen) "  ˅" else "  ›"
        datasetBody.visibility = if (datasetOpen) VISIBLE else GONE
        datasetResult.let { r ->
            datasetMsg.visibility = if (r == null) GONE else VISIBLE
            if (r != null) { datasetMsg.text = r.second; datasetMsg.setTextColor(if (r.first) SetupStyle.GREEN else SetupStyle.ROSE) }
        }
        note.text = c.note.orEmpty()
        note.visibility = if (c.note == null) GONE else VISIBLE

        // Support can read the controller's exact report in Settings, behind the disclosure.
        val more = if (failed && !inSetup) c.more + f.status else c.more
        moreToggle.visibility = if (more.isEmpty()) GONE else VISIBLE
        moreToggle.text = radioText("radio.more") + if (moreOpen) "  ˅" else "  ›"
        if (more != moreFor) {
            moreFor = more
            moreBox.removeAllViews()
            more.forEach { l -> moreBox.addView(s.text(14.5f, SetupStyle.MU, SetupStyle.REGULAR).apply { text = l; setLineSpacing(0f, 1.3f) }, lp(top = 6f)) }
        }
        moreBox.visibility = if (moreOpen) VISIBLE else GONE
    }

    // ------------------------------------------------------------------ actions

    private fun tap(m: RadioMode) {
        val f = facts ?: return
        if (flow.running != null || m == (flow.switching ?: f.mode)) { rebind(); return }
        refused = null
        selected = null
        handle(Request.Mode(m))
    }

    private fun handle(r: Request) {
        // A switch on its way counts as the mode in effect: a request for the old one asks first, as any switch does.
        val now = flow.press(r, facts?.let { f -> flow.switching?.takeIf { it != f.mode }?.let { f.copy(mode = it) } ?: f })
        if (now != null) { run(now); return }
        val a = flow.asking ?: return
        val ask = onAsk
        if (ask == null) { flow.cancel(); return }
        ask(a) { yes ->
            if (flow.asking !== a) return@ask
            when (yes) {
                true -> flow.confirm()?.let(::run)
                false -> {
                    flow.cancel()
                    val backup = a.request as? Request.Backup
                    val f = facts
                    if (backup?.back != null && f != null && sameBackupWait(backup, f)) {
                        run(Request.Mode(backup.back, cancelBackupFor = backup.to))
                    }
                }
                null -> flow.cancel()
            }
            rebind()
        }
    }

    private fun run(r: Request) {
        val f = facts ?: return
        flow.started(r, f.status)
        if (r is Request.Mode) { refused = null; moreOpen = false }
        rebind()
        val host = onRun
        if (host == null) { flow.finish(radioText("radio.unavailable")); rebind(); return }
        host(r) { msg ->
            if (r is Request.Act && msg == null) return@host // ends with the status (Flow.tick)
            flow.finish(msg)
            if (r is Request.Mode) {
                if (msg != null) refused = r.mode to msg
                selected = null
            }
            rebind()
        }
    }

    private fun submitDataset() {
        val text = datasetEdit.text?.toString().orEmpty()
        if (text.isBlank()) return
        val err = onDataset?.invoke(text) ?: if (onDataset == null) radioText("radio.unavailable") else null
        datasetResult = if (err == null) {
            datasetEdit.setText("") // write-only: never kept or shown again
            true to radioText("radio.handedOver")
        } else false to err
        rebind()
    }

    // ------------------------------------------------------------------ pieces

    private fun busy(b: TextView, a: Action) {
        val running = flow.running
        val mine = running == Request.Act(a)
        b.text = if (mine) a.busyLabel else a.label
        b.isEnabled = running == null
        b.alpha = if (running != null && !mine) 0.5f else 1f
    }

    /** Leave and the like: a ghost button. Status colours are for status, never a button (#63 D1-D6); the dialog asks first. */
    private fun danger(b: TextView) {
        b.setTextColor(SetupStyle.TX)
        b.background = GradientDrawable().apply {
            cornerRadius = 16 * s.dp
            setColor(Glass.S2); setStroke(s.px(1f).coerceAtLeast(1), SetupStyle.BD)
        }
    }

    private fun setPill(p: TextView, text: String, c: Int) {
        p.text = text
        p.setTextColor(c)
        p.background = GradientDrawable().apply {
            cornerRadius = 999f
            setColor(RoleStyle.tint(c, 0.12f)); setStroke(s.px(1f).coerceAtLeast(1), RoleStyle.tint(c, 0.40f))
        }
    }

    private fun legend(c: Int, label: String) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(StatusDot(context, c, 10f, halo = false), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = s.px(8f) })
        addView(s.text(14f, SetupStyle.MU, SetupStyle.MEDIUM).apply { text = label })
    }

    private fun lp(top: Float) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = s.px(top) }

    private fun titleOf(m: RadioMode) = RadioStep.title(m)

    private companion object {
        const val QR_DP = 136f
        /** From this width on the code stands beside the words. An address in the rest of it is still easy to read. */
        const val BESIDE_DP = 340f
        const val BESIDE_GROWS = .35f

        const val VISIBLE = android.view.View.VISIBLE
        const val GONE = android.view.View.GONE
    }
}

/** A thin bar with a segment sliding across, while something starts (no made-up percentage). */
private class Indeterminate(context: Context) : android.view.View(context) {
    var running = false
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = resources.displayMetrics.density

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val r = h / 2f
        p.color = SetupStyle.S2
        c.drawRoundRect(RectF(0f, 0f, w, h), r, r, p)
        val t = (SystemClock.uptimeMillis() % 1600L) / 1600f
        val seg = w * 0.35f
        val x = -seg + (w + seg) * t
        p.color = SetupStyle.AMBER
        c.drawRoundRect(RectF(x.coerceAtLeast(0f), 0f, (x + seg).coerceAtMost(w), h), r, r, p)
        if (running && isShown) postInvalidateDelayed(32)
    }
}

/**
 * The centred confirmation dialog over the dimmed menu: the question, the consequence in plain words,
 * Cancel and the action, white (#63 D3: no icon row; a status colour is never a button). It looks as the settings'
 * own sheet does (KioskSettingsOverlay's Sheet), which asks "Turn the radio off?" on the same page.
 */
class RadioDialog(context: Context) : FrameLayout(context) {
    private val g = Glass(context)
    private var answer: ((Boolean) -> Unit)? = null
    private var dismissed: (() -> Unit)? = null
    private val title = g.heading(27f)
    private val body = g.text(15f, Glass.MU).apply { setLineSpacing(0f, 1.2f) }
    private val yes = pill(g.primary("")).apply { setOnClickListener { close(true) } }
    private val no = pill(g.ghost("")).apply { setOnClickListener { close(false) } }
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = g.surface(Tokens.R_DIALOG.toFloat(), SetupStyle.SHEET)
        setPadding(g.px(26f), g.px(24f), g.px(26f), g.px(20f))
        isClickable = true
        addView(title)
        addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = g.px(8f) })
        addView(Wrap(context, g.px(10f), g.px(10f)).apply { addView(no); addView(yes) },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = g.px(16f); gravity = Gravity.END })
    }

    init {
        setBackgroundColor(Color.argb(148, 0, 0, 0))
        isClickable = true // nothing behind it reacts while it's up
        visibility = GONE
        addView(card, LayoutParams(g.px(WIDE_DP), -2, Gravity.CENTER).apply { topMargin = g.px(EDGE_DP); bottomMargin = g.px(EDGE_DP) })
    }

    private fun pill(b: TextView) = b.apply { setPadding(g.px(20f), g.px(14f), g.px(20f), g.px(14f)) }

    /** As wide as the sheet, or the room less a margin on a narrow screen. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED)
            card.layoutParams.width = minOf(g.px(WIDE_DP), MeasureSpec.getSize(widthMeasureSpec) - g.px(32f))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    val isOpen: Boolean get() = visibility == VISIBLE

    /**
     * Shows [a]; [onAnswer] gets the button pressed. Closed without one (Back, the menu closed, another question):
     * [onDismiss], or a no when there is none.
     */
    fun show(a: RadioFollowUp.Ask, onDismiss: (() -> Unit)? = null, onAnswer: (Boolean) -> Unit) {
        drop() // a previous one, unanswered
        answer = onAnswer
        no.text = radioText("radio.cancel")
        dismissed = onDismiss
        title.text = a.title
        body.text = a.body
        yes.text = a.button
        visibility = VISIBLE
        bringToFront()
    }

    /** Closes without an answer being a yes (menu closed, Back). */
    fun dismiss() { if (isOpen) { visibility = GONE; drop() } }

    private fun drop() {
        val a = answer; val d = dismissed
        answer = null; dismissed = null
        if (d != null) d() else a?.invoke(false)
    }

    private fun close(ok: Boolean) {
        visibility = GONE
        val a = answer; answer = null; dismissed = null
        a?.invoke(ok)
    }

    private companion object {
        /** The settings sheet's width, and the room above and below. */
        const val WIDE_DP = 560f
        const val EDGE_DP = 24f
    }
}

/**
 * Whether a role card stacks its action buttons full width instead of in one row: three of them (Join, Leave Zigbee
 * network, Leave Thread network) don't fit side by side on a 500 dp portrait panel, and two don't below 360 dp.
 * [widthDp] 0 (unknown) keeps the row.
 */
internal fun stackActions(count: Int, widthDp: Int): Boolean = count > 2 || (count > 1 && widthDp in 1 until 360)
