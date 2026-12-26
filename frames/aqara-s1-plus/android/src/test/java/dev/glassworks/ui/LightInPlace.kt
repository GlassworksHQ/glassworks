package dev.glassworks.ui

import org.junit.rules.ExternalResource

/**
 * [Uplight]'s light is baked where it's asked for, not on a thread of its own: now and then that thread was the first to
 * fill a bitmap from a buffer, and Robolectric's native code ended the whole test run ("Class not found: java/nio/IntBuffer").
 * The harness that runs the real activity (GeckoPinHarness) does the same by itself.
 */
class LightInPlace : ExternalResource() {
    private val before = Uplight.bakeOn
    override fun before() { Uplight.bakeOn = { it.run() } }
    override fun after() { Uplight.bakeOn = before }
}
