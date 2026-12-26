/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.testing

import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * What somebody sees and hears of a password field. Its input type doesn't tell: `setSingleLine()` after a password's
 * type leaves the type and takes the dots, and the code stands there to read.
 */
object PasswordDots {
    private const val TYPED = "1234"

    /** The text [field] draws: its layout's, after the transformation. */
    fun drawn(field: EditText): String {
        field.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        field.layout(0, 0, 600, 100)
        return field.layout.text.toString()
    }

    /** All a screen reader gets of [field]: its node, and the words of an event from it. */
    private fun told(field: EditText): String {
        val node = field.createAccessibilityNodeInfo()
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_FOCUSED)
        field.onInitializeAccessibilityEvent(event)
        field.onPopulateAccessibilityEvent(event)
        assertTrue("a screen reader hears it's a password", node.isPassword && event.isPassword)
        return listOf(node.text, node.contentDescription, event.contentDescription, event.text).joinToString()
    }

    /** Types a made-up code in [field]: dots only, for the eye and for a screen reader, and the code still in it to send. Empties it again. */
    fun check(what: String, field: EditText) {
        field.setText(TYPED)
        assertTrue("$what: ${field.transformationMethod}", field.transformationMethod is PasswordTransformationMethod)
        assertEquals(what, "\u2022".repeat(TYPED.length), drawn(field))
        assertFalse("$what, for a screen reader", TYPED in told(field))
        assertEquals("$what keeps what was typed", TYPED, field.text.toString())
        field.setText("")
    }
}
