/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.drawsBehindKeyboard
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.jsDateMs
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaCheckbox
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.displayHeightDp
import dev.glassworks.engine.vitro.ui.displayWidthDp
import dev.glassworks.engine.vitro.ui.displayWidthPx
import dev.glassworks.engine.vitro.ui.endsPress
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.min

/** Patch of only the fields edited in [TodoItemEditDialog], merged onto the live item after HA confirms. */
internal class TodoItemPatch(val uid: String, val apply: (TodoItem) -> TodoItem)

/**
 * HA's to-do item editor (`dialog-todo-item-editor`, frontend 20261125.1): opens when an item is tapped under the
 * default `item_tap_action: edit`. Edits completion status, summary, optional description (`SET_DESCRIPTION_ON_ITEM`),
 * and optional due date/time (`SET_DUE_DATE_ON_ITEM`, `SET_DUE_DATETIME_ON_ITEM`), reuses [HaInputField] (with
 * [FieldLeave]), [DatePickerDialog] / [MonthGrid], [HaTimeField] and [HaConfirmDialog] (destructive confirmation before
 * `todo.remove_item`). Half-typed text is dropped when the dialog or page leaves, never sent to Home Assistant.
 */
internal class TodoItemEditDialog(
    ctx: VitroCardContext,
    private val entityId: String,
    item: TodoItem?,
    private val features: Int,
    private val onSaved: (TodoItemPatch) -> Unit,
    private val onDeleted: (TodoItem) -> Unit,
    private val onClosed: () -> Unit = {},
    private val onCreated: () -> Unit = {},
) {
    private val ctx = ctx.forDialog()
    private val zone: ZoneId = ZoneId.of(HaLocale.timeZone().id)
    private val creating = item == null
    private val entry = item ?: TodoItem("", "", false)
    private val editorTitle = HaText.ui(if (creating) "ui.components.todo.item.add" else "ui.components.todo.item.edit")
    private val canUpdate = features and (if (creating) TodoFeature.CREATE else UPDATE) != 0
    private val canDelete = !creating && features and DELETE != 0
    private val canSetDueDate = features and SET_DUE_DATE != 0
    private val canSetDueDateTime = features and SET_DUE_DATETIME != 0
    private val canSetDescription = features and SET_DESCRIPTION != 0

    private val initialChecked = entry.completed
    private val initialSummary = entry.summary
    private val initialDescription = entry.description.orEmpty()
    private val initialHasTime = entry.due?.contains('T') == true
    private val initialDueDate: LocalDate?
    private val initialDueTime: String?

    private var checked = initialChecked
    private var summary = initialSummary
    private var description = initialDescription
    private var hasTime = initialHasTime
    private var dueDate: LocalDate?
    private var dueTime: String?
    private var submitting = false
    private var error: String? = null
    private var dialog: Dialog? = null
    internal var view: EditorView? = null
        private set
    internal var datePicker: DatePickerDialog? = null
        private set

    init {
        val parsed = parseInitialDue(entry.due, zone)
        initialDueDate = parsed.first
        initialDueTime = parsed.second
        dueDate = initialDueDate
        dueTime = initialDueTime
    }

    internal val isShowing: Boolean get() = dialog?.isShowing == true

    /** Not `isDirty`: in [EditorView] that's Android's, whether the view waits to be drawn (#4031). */
    internal val hasChanges: Boolean
        get() = checked != initialChecked ||
            summary != initialSummary ||
            (canSetDescription && description != initialDescription) ||
            ((canSetDueDate || canSetDueDateTime) && (hasTime != initialHasTime || dueDate != initialDueDate || dueTime != initialDueTime)) ||
            view?.timeField?.hasPendingEdit == true

    fun show(): Boolean = OpenWindows.canOpen(ctx.context) && runCatching {
        val d = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar)
        val v = EditorView()
        d.setContentView(v)
        // What TalkBack says it's for, with its title gone too.
        d.setTitle(editorTitle)
        d.setCancelable(false)
        d.setCanceledOnTouchOutside(false)
        d.window?.let { w ->
            if (w.drawsBehindKeyboard(ctx.context)) v.avoidKeyboard()
            w.setLayout(MATCH_PARENT, MATCH_PARENT)
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN,
            )
        }
        d.showPanelDialog(ctx.context)
        dialog = d
        view = v
        v.playEnter()
        OpenWindows.add(OpenWindows.Window(ctx.context, input = true, unsaved = ::hasChanges, dialog = d) { close(now = true) })
    }.isSuccess

    /** Closes the editor and any picker or delete confirmation it opened, without sending unsaved edits. */
    fun close(now: Boolean = false) {
        datePicker?.close(now)
        datePicker = null
        HaConfirmDialog.closeFor(ctx.context)
        val d = dialog ?: return
        val v = view
        dialog = null
        view = null
        onClosed()
        // Always: a hidden one says it isn't showing.
        val dismiss = { runCatching { d.dismiss() }; Unit }
        if (now || v == null || !v.isLaidOut || !AnimatorScale.animating(ctx.context)) dismiss() else v.playExit(dismiss)
    }

    private fun saveItem() {
        if (!canUpdate || submitting) return
        val v = view ?: return
        v.timeField?.commitPending()
        // The name is what was last typed: the field shows one with a line break of its own without it, and nobody changed that.
        v.descriptionField?.let { description = it.text }
        if (summary.isEmpty()) {
            v.summaryField.validate()
            error = HaText.ui("ui.components.todo.item.not_all_required_fields")
            v.render()
            return
        }
        val summaryChanged = summary != initialSummary
        val statusChanged = checked != initialChecked
        val descriptionChanged = canSetDescription && description != initialDescription
        val dueChanged = (canSetDueDate || canSetDueDateTime) &&
            (dueDate != initialDueDate || dueTime != initialDueTime || hasTime != initialHasTime)
        if (!summaryChanged && !statusChanged && !descriptionChanged && !dueChanged) {
            close()
            return
        }
        error = null
        submitting = true
        v.render()
        val useDateTime = canSetDueDateTime && (hasTime || !canSetDueDate)
        val dueWire: String? = if (!dueChanged) {
            entry.due
        } else {
            dueDate?.let { d ->
                if (useDateTime) formatDueInstantUtc(d, dueTime ?: "00:00:00", zone)
                else if (canSetDueDate) d.toString()
                else null
            }
        }
        if (creating) {
            val data = JSONObject().put("entity_id", entityId).put("item", summary)
            if (canSetDescription && description.isNotEmpty()) data.put("description", description)
            if (dueWire != null) data.put(if (useDateTime) "due_datetime" else "due_date", dueWire)
            submit("add_item", data, onCreated)
            return
        }
        val sendStatus = statusChanged || entry.noStatus
        val data = JSONObject()
            .put("entity_id", entityId)
            .put("item", entry.uid)
        if (summaryChanged) data.put("rename", summary)
        // HA sends the status with every save, so an item without one becomes active or done.
        if (sendStatus) data.put("status", if (checked) "completed" else "needs_action")
        if (descriptionChanged) {
            data.put("description", if (description.isNotEmpty()) description else JSONObject.NULL)
        }
        if (dueChanged) {
            if (dueWire != null) {
                if (useDateTime) data.put("due_datetime", dueWire) else data.put("due_date", dueWire)
            } else if (canSetDueDate) {
                data.put("due_date", JSONObject.NULL)
            } else if (canSetDueDateTime) {
                data.put("due_datetime", JSONObject.NULL)
            }
        }
        val nextSummary = summary
        val nextChecked = checked
        val nextDescription = description.ifEmpty { null }
        val patch = TodoItemPatch(entry.uid) { current ->
            current.copy(
                summary = if (summaryChanged) nextSummary else current.summary,
                completed = if (sendStatus) nextChecked else current.completed,
                noStatus = if (sendStatus) false else current.noStatus,
                description = if (descriptionChanged) nextDescription else current.description,
                due = if (dueChanged) dueWire else current.due,
            )
        }
        submit("update_item", data) { onSaved(patch) }
    }

    private fun submit(service: String, data: JSONObject, saved: () -> Unit) {
        callTodo(service, data) { ok, err ->
            if (dialog == null) return@callTodo
            submitting = false
            if (ok) {
                saved()
                close()
            } else {
                error = err
                view?.render()
            }
        }
    }

    private fun deleteItem() {
        if (!canDelete || submitting) return
        submitting = true
        view?.render()
        val words = HaConfirmDialog.Words(
            title = HaText.ui("ui.components.todo.item.confirm_delete.delete"),
            text = HaText.ui("ui.components.todo.item.confirm_delete.prompt"),
            dismiss = HaText.ui("ui.common.cancel"),
            confirm = HaText.ui("ui.common.delete"),
            destructive = true,
        )
        HaConfirmDialog.ask(
            ctx,
            words,
            onConfirm = {
                if (dialog == null) return@ask
                val data = JSONObject()
                    .put("entity_id", entityId)
                    .put("item", JSONArray().put(entry.uid))
                callTodo("remove_item", data) { ok, err ->
                    if (dialog == null) return@callTodo
                    submitting = false
                    if (ok) {
                        onDeleted(entry)
                        close()
                    } else {
                        error = err
                        view?.render()
                    }
                }
            },
            onDismiss = {
                if (dialog == null) return@ask
                submitting = false
                view?.render()
            },
        )
    }

    private fun callTodo(service: String, data: JSONObject, done: (Boolean, String?) -> Unit) {
        val msg = JSONObject()
            .put("type", "call_service")
            .put("domain", "todo")
            .put("service", service)
            .put("service_data", data)
        ctx.callWs(msg) { ok, _, err ->
            val message = if (ok) null else {
                err?.text("message") ?: HaText.ui("ui.notification_toast.action_failed", "service" to "todo.$service")
            }
            ctx.main.post { done(ok, message) }
        }
    }

    private fun today(): LocalDate = Instant.ofEpochMilli(ctx.now()).atZone(zone).toLocalDate()

    @SuppressLint("ViewConstructor")
    internal inner class EditorView : FrameLayout(ctx.context) {
        private val theme = ctx.theme
        private val whole = resources.let { it.displayWidthDp <= 450 || it.displayHeightDp <= 500 }
        private val radius = if (whole) 0f else DialogCorners.dialog(theme) * ctx.dp
        private val scrim = MoreInfoScrim(theme.vars, wide = true)
        private val shadow = DialogShadow(theme.dark, ctx.dp, radius)
        private var fade: android.animation.ValueAnimator? = null

        /** Whether the keyboard is open, as the last measure found it. */
        private var keyboard = false
        private val keyboardRoom = KeyboardRoom()

        private val panel: LinearLayout = object : LinearLayout(ctx.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val offered = MeasureSpec.getSize(heightMeasureSpec)
                super.onMeasure(
                    widthMeasureSpec,
                    if (whole) MeasureSpec.makeMeasureSpec(offered, MeasureSpec.EXACTLY)
                    else MeasureSpec.makeMeasureSpec((offered - if (keyboard) 0 else ctx.px(80f)).coerceAtLeast(0), MeasureSpec.AT_MOST),
                )
            }
        }

        internal val errorBox = MirrorLinearLayout(ctx.context)
        internal val errorText = cssText(ctx, ctx.pageSize(PageSize.M), theme.color("ha-color-on-danger-normal"))
        internal val checkboxSlot = FrameLayout(ctx.context)
        internal val summaryField = HaInputField(ctx, rejectUnknown = false)
        internal val descriptionField: HaInputField? = if (canSetDescription) HaInputField(ctx, multiline = true, rejectUnknown = false) else null
        internal val dateField: HaInputField? = if (canSetDueDate || canSetDueDateTime) HaInputField(ctx, icon = "mdi:calendar") else null
        internal val timeField: HaTimeField? = if (canSetDueDateTime) HaTimeField(ctx) else null
        internal val saveButton = HaButton(ctx, accent = true).apply { setFooterLabel(if (creating) editorTitle else HaText.ui("ui.components.todo.item.save")) }
        internal val deleteButton: HaButton? = if (canDelete) {
            HaButton(ctx, accent = false, variant = HaButton.Variant.DANGER).apply { setFooterLabel(HaText.ui("ui.components.todo.item.delete")) }
        } else {
            null
        }
        internal val closeButton: View

        /** The title and Close. */
        internal val headerView: View

        init {
            background = scrim
            isClickable = true
            // Matches `.preventScrimClose=${this.isDirtyState}`: tapping the scrim closes only when clean.
            setOnClickListener {
                timeField?.commitPending()
                if (!hasChanges) close()
            }
            VitroAccess.notAControl(this)

            panel.apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                VitroAccess.notAControl(this)
                background = GradientDrawable().apply {
                    setColor(dialogSurface(theme, wide = true))
                    cornerRadius = radius
                }
                clipToOutline = true
                contentDescription = editorTitle
            }

            closeButton = pickerButton(ctx, "mdi:close", HaText.ui("ui.common.close"), ::close)
            headerView = header()
            panel.addView(headerView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            val body = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.px(24f), 0, ctx.px(24f), ctx.px(24f))
            }
            body.addView(errorAlert(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(16f) })
            body.addView(summaryRow(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            completedTimeLine()?.let { body.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(16f) }) }
            descriptionField?.let { desc ->
                desc.onInput = { value ->
                    description = value
                    render()
                }
                desc.onChange = { value ->
                    description = value
                    render()
                }
                body.addView(desc, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(8f) })
            }
            if (dateField != null) body.addView(dueSection(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            val scroll = ScrollView(ctx.context).apply {
                isVerticalScrollBarEnabled = false
                addView(body, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            panel.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
            panel.addView(footer(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            val screenW = resources.displayWidthPx
            addView(panel, LayoutParams(if (whole) MATCH_PARENT else min(ctx.px(WIDTH), (screenW * 0.95f).toInt()), WRAP_CONTENT, Gravity.CENTER))
            bindFields()
            render()
        }

        /**
         * Over a keyboard that leaves too little for a whole field between the title and the buttons, the title goes, as the
         * code dialog's does (#4189): Save stays, and the title and Close come back with the keyboard's going.
         */
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val room = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
            keyboard = keyboardRoom.taken(MeasureSpec.getSize(widthMeasureSpec), room)
            val title = !keyboard || room >= ctx.px(HEADER + HaInputLook.HEIGHT + FOOTER)
            if (title != (headerView.visibility == VISIBLE)) {
                headerView.visibility = if (title) VISIBLE else GONE
                panel.setPadding(0, if (title) 0 else ctx.px(16f), 0, 0)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        private fun header(): View = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val side = ctx.px(if (whole) 4f else 8f)
            setPadding(side, ctx.px(10f), side + ctx.px(8f), ctx.px(10f))
            minimumHeight = ctx.px(68f)
            addView(closeButton, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
            val subtitle = ctx.store[entityId]?.let { HaDisplay.registry[entityId]?.name ?: it.displayName } ?: entityId
            val start = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            addView(LinearLayout(ctx.context).apply {
                orientation = LinearLayout.VERTICAL
                addView(cssText(ctx, ctx.pageSize(PageSize.XL), theme.primaryTextColor, Inter.MEDIUM).apply {
                    (this as? GeckoCutText)?.pageParagraph = true
                    text = editorTitle
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = start
                    lineBox(ctx, this, ctx.pageSize(PageSize.XL), 1.2f, gecko = true)
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(cssText(ctx, ctx.pageSize(PageSize.M), theme.secondaryTextColor).apply {
                    (this as? GeckoCutText)?.pageParagraph = true
                    text = subtitle
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = start
                    lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.4f, gecko = true)
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = ctx.px(4f) })
        }

        private fun errorAlert(): View = errorBox.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(12f), ctx.px(10f), ctx.px(12f), ctx.px(10f))
            background = GradientDrawable().apply {
                cornerRadius = 8f * ctx.dp
                setColor(theme.color("ha-color-fill-danger-normal-resting"))
            }
            addView(MdiIconView(ctx.context).apply {
                setIcon("mdi:alert-circle", theme.color("ha-color-on-danger-normal"))
            }, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginEnd = ctx.px(8f) })
            errorText.cssWrap()
            addView(errorText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            visibility = GONE
        }

        private fun summaryRow(): View = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            checkboxSlot.apply {
                isClickable = canUpdate
                isEnabled = canUpdate
                VitroAccess.role(this, A11yRole.CHECKBOX, HaText.ui("ui.components.todo.item.completed")) { checked }
                setGuardedClickListener {
                    if (creating || !canUpdate || submitting) return@setGuardedClickListener
                    checked = !checked
                    render()
                }
            }
            addView(checkboxSlot, LinearLayout.LayoutParams(ctx.px(40f), ctx.px(HaInputLook.HEIGHT)).apply { marginEnd = ctx.px(8f) })
            summaryField.onInput = { value ->
                summary = value
                if (value.isNotEmpty() && error != null) error = null
                render()
            }
            summaryField.onChange = { value ->
                summary = value
                render()
            }
            addView(summaryField, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }

        private fun completedTimeLine(): View? {
            val raw = entry.completedTime ?: return null
            val ms = jsDateMs(raw) ?: return null
            return cssText(ctx, ctx.pageSize(PageSize.M), theme.secondaryTextColor).apply {
                setTypeface(typeface, Typeface.ITALIC)
                cssWrap()
                text = HaText.ui("ui.components.todo.item.completed_time", "datetime" to HaFormat.formatDateTime(ms))
            }
        }

        private fun dueSection(): View = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            val dueLabel = cssText(ctx, ctx.pageSize(PageSize.S), theme.secondaryTextColor, Inter.MEDIUM).apply {
                text = "${HaText.ui("ui.components.todo.item.due")}:"
                gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
                VitroAccess.notAControl(this)
            }
            addView(dueLabel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(4f) })
            val row = MirrorLinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
            }
            dateField?.let { df ->
                df.onTap = { openDatePicker() }
                row.addView(df, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            timeField?.let { tf ->
                tf.onInput = { render() }
                tf.onChange = { time ->
                    hasTime = true
                    if (dueDate == null) dueDate = today()
                    dueTime = time
                    render()
                }
                row.addView(tf, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(16f) })
            }
            addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        private fun footer(): View = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(ctx.px(16f), ctx.px(12f), ctx.px(16f), ctx.px(16f))
            deleteButton?.let { del ->
                del.setGuardedClickListener { deleteItem() }
                addView(del, LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(40f)))
            }
            saveButton.setGuardedClickListener { saveItem() }
            addView(saveButton, LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(40f)).apply {
                if (deleteButton != null) marginStart = ctx.px(12f)
            })
        }

        private fun openDatePicker() {
            if (!canUpdate || submitting || datePicker != null) return
            datePicker = DatePickerDialog(
                ctx,
                dueDate,
                onPick = { picked ->
                    runGuarded("change") {
                        dueDate = picked
                        if (!canSetDueDate && canSetDueDateTime) {
                            hasTime = true
                            if (dueTime == null) dueTime = "00:00:00"
                        }
                        render()
                    }
                },
                onClosed = { datePicker = null },
                onClear = {
                    runGuarded("change") {
                        dueDate = null
                        dueTime = null
                        hasTime = false
                        render()
                    }
                },
            ).takeIf { it.show() }
        }

        private fun bindFields() {
            val summaryLabel = HaText.ui("ui.components.todo.item.summary")
            summaryField.bind(
                value = summary,
                label = summaryLabel,
                name = summaryLabel,
                disabled = !canUpdate,
                rules = HaInputField.Rules(required = true),
            )
            descriptionField?.let { df ->
                val descLabel = HaText.ui("ui.components.todo.item.description")
                df.bind(value = description, label = descLabel, name = descLabel, disabled = !canUpdate)
            }
        }

        private var renderedChecked: Boolean? = null
        private var renderedBoxEnabled: Boolean? = null

        fun render() {
            errorBox.visibility = if (error != null) VISIBLE else GONE
            errorText.text = error.orEmpty()
            val boxEnabled = !creating && canUpdate && !submitting
            if (renderedChecked != checked || renderedBoxEnabled != boxEnabled) {
                renderedChecked = checked
                renderedBoxEnabled = boxEnabled
                checkboxSlot.removeAllViews()
                checkboxSlot.addView(
                    HaCheckbox(ctx, checked, mixed = false).apply { alpha = if (boxEnabled) 1f else HaInputLook.DISABLED },
                    LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER),
                )
            }
            checkboxSlot.isEnabled = boxEnabled
            checkboxSlot.isClickable = boxEnabled
            dateField?.bind(
                value = dueDate?.let { HaFormat.formatDateNumeric(noon(it)) }.orEmpty(),
                label = "",
                name = HaText.ui("ui.components.todo.item.due"),
                disabled = !canUpdate || submitting,
            )
            timeField?.bind(
                value = if (hasTime) dueTime else null,
                name = HaText.ui("ui.components.todo.item.due"),
                disabled = !canUpdate || submitting,
            )
            saveButton.setState(enabled = canUpdate && !submitting && hasChanges, loading = submitting)
            deleteButton?.setState(enabled = !submitting, loading = false)
        }

        override fun dispatchDraw(canvas: Canvas) {
            if (!whole) shadow.draw(canvas, panel)
            super.dispatchDraw(canvas)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_ESCAPE) return super.dispatchKeyEvent(event)
            if (endsPress(event)) {
                timeField?.commitPending()
                if (!hasChanges) close()
            }
            return true
        }

        fun playEnter() {
            panel.alpha = 0f
            panel.scaleX = ENTER_SCALE
            panel.scaleY = ENTER_SCALE
            scrim.progress = 0
            panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(ENTER_MS).setInterpolator(HaMotion.decelerate()).start()
            animateScrim(255, ENTER_MS)
        }

        fun playExit(end: () -> Unit) {
            panel.animate().cancel()
            panel.animate().alpha(0f).scaleX(ENTER_SCALE).scaleY(ENTER_SCALE).setDuration(EXIT_MS)
                .setInterpolator(HaMotion.accelerate()).withEndAction(end).start()
            animateScrim(0, EXIT_MS)
        }

        private fun animateScrim(to: Int, duration: Long) {
            fade?.cancel()
            fade = android.animation.ValueAnimator.ofInt(scrim.progress, to).apply {
                this.duration = duration
                interpolator = if (to == 0) scrim.exit else scrim.enter
                addUpdateListener { scrim.progress = it.animatedValue as Int }
                start()
            }
        }
    }

    internal companion object {
        const val DELETE = 2
        const val UPDATE = 4
        const val SET_DUE_DATE = 16
        const val SET_DUE_DATETIME = 32
        const val SET_DESCRIPTION = 64

        private const val WIDTH = 580f

        /** The title's and the buttons' height, CSS px. */
        private const val HEADER = 68f
        private const val FOOTER = 68f
        private const val ENTER_SCALE = 0.94f
        private const val ENTER_MS = 200L
        private const val EXIT_MS = 180L
        private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
        private val ISO_UTC: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)

        /** Parses an item's `due` (`YYYY-MM-DD` or ISO datetime) into local date and optional `HH:mm:ss` in [zone]. */
        internal fun parseInitialDue(raw: String?, zone: ZoneId): Pair<LocalDate?, String?> {
            if (raw.isNullOrEmpty()) return null to null
            return if ('T' !in raw) {
                runCatching { LocalDate.parse(raw) }.getOrNull() to null
            } else {
                val ms = jsDateMs(raw) ?: return null to null
                val zdt = Instant.ofEpochMilli(ms).atZone(zone)
                zdt.toLocalDate() to zdt.toLocalTime().format(CLOCK)
            }
        }

        /** Formats [date] at [time] (`HH:mm:ss`) in [zone] as UTC ISO-8601, matching JS `Date.prototype.toISOString()`. */
        internal fun formatDueInstantUtc(date: LocalDate, time: String, zone: ZoneId): String =
            ZonedDateTime.of(date, LocalTime.parse(time), zone).withZoneSameInstant(ZoneOffset.UTC).format(ISO_UTC)
    }
}
