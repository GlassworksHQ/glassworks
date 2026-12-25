/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check.fixtures

import android.hardware.Camera
import android.media.AudioRecord
import android.media.AudioTrack
import dalvik.system.DexClassLoader
import dev.glassworks.setup.Backdrop
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.TouchGesture
import java.net.URL

/** Shards the tests pack, each with one thing to find. Only named in dex: none is ever run. */
open class Quiet : Shard {
    override fun start(context: ShardContext) {}
    override fun stop() {}
}

/** A Shard only through its superclass. */
class Inherits : Quiet()

/** Calls what SDK apiVersion 2 added. */
class FillsTheScreen : Quiet() {
    override fun start(context: ShardContext) { context.fullScreen.close() }
}

class NotAShard

class NeedsAnArgument(val name: String) : Quiet()

class Hidden private constructor() : Quiet()

class Network : Quiet() {
    fun load() = URL("https://example.com").openStream()
}

class Records : Quiet() {
    fun record() = AudioRecord(1)
}

class RecordsWithClaim : Quiet() {
    override fun start(context: ShardContext) {
        if (context.microphone.take()) AudioRecord(1)
    }
}

class Plays : Quiet() {
    fun play() = AudioTrack(3)
}

class OpensCamera : Quiet() {
    fun open(): Camera? = Camera.open()
}

class PanelInternals : Quiet() {
    val backdrop = Backdrop()
}

class NotInTheSdk : Quiet() {
    override fun start(context: ShardContext) = context.speaker.teleport()
}

/** Uses what SDK apiVersion 2 added. */
class HearsGestures : Quiet() {
    var last: TouchGesture? = null
}

/** The same through one new value of an enum that SDK 1 has. */
class ListensForGestures : Quiet() {
    val kind = PanelEventKind.GESTURES
}

/** What an enum has from the SDK and from Java. */
class ReadsAnEnum : Quiet() {
    fun read() = PanelEventKind.VIEW.name.length + PanelEventKind.VIEW.ordinal + PanelEventKind.VIEW.compareTo(PanelEventKind.valueOf("VIEW"))
}

class NotInTheEnum : Quiet() {
    fun go() = PanelEventKind.teleport()
}

class InheritedCall : Quiet() {
    override fun start(context: ShardContext) {
        if (context.camera.isAvailable) context.camera.take()
    }
}

class PanelStorage : Quiet() {
    override fun start(context: ShardContext) {
        context.appContext.filesDir
    }
}

class LoadsCode : Quiet() {
    val loader = DexClassLoader("x.dex")
    fun run(): Process = ProcessBuilder("id").start()
}

class HomeAddress : Quiet() {
    val hub = "http://192.168.1.20:8123"
    val version = "10.1.2"
}

class Secret : Quiet() {
    val key = "-----BEGIN PRIVATE KEY-----\nMADEUPMADEUPMADEUPMADEUPMADEUPMADEUPMADEUPMADEUP\n-----END PRIVATE KEY-----"
}

/** Reads the owner's key, and has none of its own. */
class ReadsKeys : Quiet() {
    fun body(pem: String) = pem.replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "")
}

private class NotPublic : Quiet()

abstract class NotWhole : Quiet()

val notPublic: kotlin.reflect.KClass<*> = NotPublic::class
