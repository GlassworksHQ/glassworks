/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.camera

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.glassworks.camera.CameraDefinition
import dev.glassworks.camera.CameraHub
import dev.glassworks.camera.CameraIdentity
import dev.glassworks.camera.CameraPane
import dev.glassworks.camera.CameraStream
import dev.glassworks.camera.CameraUsePickers
import dev.glassworks.camera.FrameEgress
import dev.glassworks.camera.stillGate
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.frame.Input
import dev.glassworks.Glassworks
import dev.glassworks.PaneOverlay
import dev.glassworks.device.DeviceHost
import dev.glassworks.pane.SharedCamera

/**
 * The camera pane (#117) as an app builds it: its definition, the pane for the device, and the privacy dot. The S1 app
 * (S1Panes) and the generic app (GenericParts) both build it here, so the two can't drift apart. In the shell's
 * package: it builds on the app's runtime and device host, which the pane's own code (dev.glassworks) never names.
 */
object CameraWiring {
    /** The device's camera for the process: the pane's, a shard's (#2493). Made on first need; its thread on first use. */
    @Volatile private var processHub: CameraHub? = null
    @Volatile private var processEgress: FrameEgress? = null

    private fun hub(glassworks: Glassworks, ctx: Context): CameraHub = synchronized(this) {
        processHub ?: CameraHub(
            ctx,
            maxPixels = glassworks.frame.cameraMaxPixels ?: CameraHub.MAX_PIXELS,
            frameSensorDegrees = glassworks.frame.cameraSensorDegrees,
            memory = CameraMemory({ ctx.applicationContext.getSharedPreferences(CameraMemory.FILE, Context.MODE_PRIVATE) }, glassworks.build.versionCode),
        ).also { processHub = it }
    }

    /** Whether frames leave the panel, for the privacy dot: one for the process, as the camera is. */
    private fun egress(glassworks: Glassworks): FrameEgress = synchronized(this) {
        processEgress ?: run {
            val main = Handler(Looper.getMainLooper())
            FrameEgress(SystemClock::elapsedRealtime, { ms, r -> main.postDelayed(r, ms) }) { leaving ->
                EspHomeLog.i("Camera frames ${if (leaving) "leaving the panel" else "no longer leaving"}")
                glassworks.cameraLeaving = leaving
                main.post { glassworks.onCameraLeaving?.invoke() }
            }
        }.also { processEgress = it }
    }

    /**
     * The camera for installed shards ([SharedCamera]): the same hub as the pane's, so the pane's uses share frames with
     * a shard's and never lose the camera to it. Usable while Android allows the camera and the pane's privacy is off,
     * whether the pane is on or not. Nothing opens until a shard asks.
     *
     * The privacy switch going on stops a shard's frames, even one already holding the camera, and closes the camera if
     * nothing else wants it; going off opens it again for that shard, whether the pane is on or not.
     */
    private fun shared(glassworks: Glassworks, ctx: Context, def: CameraDefinition): SharedCamera = object : SharedCamera {
        // Held here, never read: Android keeps a preference listener only while something else does.
        @Suppress("unused")
        private val privacy = def.prefs.onPrivacyChanged { synchronized(this@CameraWiring) { processHub }?.idle() }
        override val usable: Boolean get() = granted(ctx) && !def.prefs.privacy
        override fun open(fps: Float, sink: SharedCamera.Sink): AutoCloseable =
            hub(glassworks, ctx).openYuv(fps, sink) { !def.prefs.privacy }
        override val firstFrameMs: Long get() = CameraHub.FIRST_FRAME_MS
        override fun leaving(): AutoCloseable = egress(glassworks).stream()
    }

    fun granted(context: Context): Boolean = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** The definition, with its cards and Android's permission. On a frame without touch its setup step never waits. */
    fun definition(context: Context, glassworks: Glassworks, file: SharedPreferences): CameraDefinition = CameraDefinition(
        file,
        granted = { granted(context) },
        pickers = CameraUsePickers { c -> CameraUseCards(c) },
        touch = { glassworks.frame.input == Input.TOUCH },
    )

    /** The pane, on a device with a camera only: elsewhere its definition is CantRun (#23), and this finds none. */
    fun pane(glassworks: Glassworks, host: DeviceHost): CameraPane? {
        val paneContext = host.paneContext
        val ctx = paneContext.context
        val identity = paneContext.device
        val main = Handler(Looper.getMainLooper())
        val def = glassworks.paneDefinitions(ctx).filterIsInstance<CameraDefinition>().firstOrNull() ?: return null
        val hub = hub(glassworks, ctx.applicationContext ?: ctx)
        // The hub outlives the device: what the pane leaves open closes, and its thread stays for the next start.
        host.onStop { hub.idle() }
        val egress = egress(glassworks)
        SharedCamera.current = shared(glassworks, ctx.applicationContext ?: ctx, def)
        var pane: CameraPane? = null
        // The pane's own judgement: no still while it is off or Android doesn't allow the camera.
        val gate = stillGate(hub, { pane?.stillPolicy() ?: def.prefs.policy.copy(privacy = true) }, egress)
        val stream = CameraStream(
            ctx, hub, egress,
            identity = { CameraIdentity(identity.friendlyName, "Glassworks ${glassworks.build.versionName}", identity.macAddress) },
            host = host::ipAddress,
            snapshot = gate,
        )
        return CameraPane(
            paneContext, def.prefs, hub, hub, stream, egress,
            permitted = { granted(ctx) },
            roomSensor = { glassworks.presence.roomSensor(ctx) },
            // The relay is main-thread state (#1922): a reconcile on [host.exec] that stops presence offers its far from there.
            toScreen = { near, raw -> main.post { glassworks.presence.offer(near, raw) } },
            exec = host.exec,
            release = hub::idle,
            facts = hub,
        ).also { pane = it }
    }

    /** The privacy dot, drawn above the menus: it follows images leaving the panel, on the main thread. */
    fun dot(glassworks: Glassworks, activity: Activity): PaneOverlay {
        val dot = CameraDot(activity)
        glassworks.onCameraLeaving = { dot.show(glassworks.cameraLeaving) }
        dot.show(glassworks.cameraLeaving)
        return object : PaneOverlay {
            override val view = dot
            override val layoutParams = dot.layoutParams()
            override val aboveMenus = true
            override fun destroy() { glassworks.onCameraLeaving = null }
        }
    }
}
