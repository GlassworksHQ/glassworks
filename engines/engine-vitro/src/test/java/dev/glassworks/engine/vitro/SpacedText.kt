/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.R
import android.content.Context
import android.util.AttributeSet
import android.widget.TextView
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowTextView
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

/**
 * TextView on an Aqara S1, whose Android gives every text a line spacing of 1.1 in its base style (`Widget.TextView`), unless
 * the theme says another one. Stock Android has none there. For a test's `@Config(shadows = [SpacedText::class])`.
 */
@Implements(TextView::class)
class SpacedText : ShadowTextView() {
    @RealObject private lateinit var real: TextView

    @Implementation
    @Suppress("TestFunctionName")
    override fun __constructor__(context: Context, attrs: AttributeSet?, style: Int, styleRes: Int) {
        val int = Int::class.javaPrimitiveType
        Shadow.invokeConstructor(TextView::class.java, real, from(Context::class.java, context), from(AttributeSet::class.java, attrs), from(int, style), from(int, styleRes))
        val own = context.obtainStyledAttributes(attrs, intArrayOf(R.attr.lineSpacingMultiplier), style, styleRes)
        if (style == R.attr.textViewStyle && !own.hasValue(0)) real.setLineSpacing(0f, 1.1f)
        own.recycle()
    }
}
