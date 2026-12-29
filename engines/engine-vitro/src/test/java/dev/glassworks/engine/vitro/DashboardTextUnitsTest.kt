/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File

/** The page follows GeckoView's CSS pixel density. Only Glassworks' own status messages use Android text sizes. */
class DashboardTextUnitsTest {
    @Test fun onlyPanelMessagesUseSp() {
        // Android inlines COMPLEX_UNIT_SP as the integer 2, so check the named constant before compilation.
        val uses = mutableListOf<String>()
        for (file in File("src/main").walkTopDown()) {
            when (file.extension) {
                "kt", "java" -> {
                    val source = file.readText()
                    if ("COMPLEX_UNIT_SP" !in source) continue
                    KotlinComments.code(source).lineSequence().filter { "COMPLEX_UNIT_SP" in it }.forEach {
                        uses += "${file.name} ${it.trim()}"
                    }
                }
                "xml" -> if (Regex("""\dsp\b""").containsMatchIn(file.readText())) uses += file.path
            }
        }
        assertEquals(listOf("DisplaySize.kt setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)"), uses)
    }

    @Test fun noImplicitSpOrAndroidTextMultiplier() {
        // A Kotlin property write, even on an implicit receiver, calls setTextSize(float).
        // Look at the receiver after compilation so Paint and TextPaint can keep taking pixels.
        val problems = mutableListOf<String>()
        for (type in vitroMainClasses()) {
            val bytes = type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class")!!.use { it.readBytes() }
            ClassReader(bytes).accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(access: Int, method: String, desc: String, signature: String?, exceptions: Array<out String>?) =
                    object : MethodVisitor(Opcodes.ASM9) {
                        val site = "${type.name}.$method"

                        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                            if (name == "setTextSize" && descriptor == "(F)V" &&
                                TextView::class.java.isAssignableFrom(Class.forName(owner.replace('/', '.'), false, type.classLoader))
                            ) problems += "$site uses implicit SP"
                            if (name == "setPanelTextSize" && type.simpleName != "VitroView" && type.simpleName != "HandoffVeil") {
                                problems += "$site uses a panel text size on the page"
                            }
                        }

                        override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
                            if (opcode != Opcodes.GETFIELD) return
                            if (owner == "android/util/DisplayMetrics" && name == "scaledDensity") problems += site
                            // The sidebar's reuse key tracks configuration changes. It never sets a text size.
                            if (owner == "android/content/res/Configuration" && name == "fontScale" &&
                                !(type.simpleName == "DashboardSidebar" && method == "snapshot")
                            ) problems += site
                        }
                    }
            }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
        assertEquals(emptyList<String>(), problems)
    }
}
