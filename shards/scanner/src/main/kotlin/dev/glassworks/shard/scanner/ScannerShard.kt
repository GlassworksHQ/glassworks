/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.scanner

import android.os.Handler
import android.os.Looper
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.esphome.TextSensorEntity
import dev.glassworks.shard.Claim
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Hold a barcode or a QR code up to the panel, and Home Assistant gets what it says: a shopping list, a pantry, a visitor's
 * pass. Home Assistant (or the dashboard's own button) starts a scan, the panel shows what its camera sees, and the first
 * code it reads ends it. The camera is on only while that card is up, and no picture is kept or sent.
 */
class ScannerShard : Shard {
    private lateinit var shard: ShardContext
    private lateinit var scan: ButtonEntity
    private lateinit var last: TextSensorEntity
    private lateinit var scanned: EventEntity
    private val main = Handler(Looper.getMainLooper())

    /** Opening the camera waits for its first frame, which the main thread mustn't. */
    private lateinit var worker: ExecutorService
    @Volatile private var said: String? = null

    /** The scan going on, or none. Main thread, but for reads. */
    @Volatile private var going: Scan? = null

    /** Main thread. A press that came just before the shard stopped starts nothing after it. */
    private var stopped = false

    override fun start(context: ShardContext) {
        shard = context
        worker = Executors.newSingleThreadExecutor { Thread(it, "scanner").apply { isDaemon = true } }
        val words = context.words
        scan = ButtonEntity(context.objectId("scan"), words("scanner.scan"), icon = "mdi:barcode-scan") { main.post(::begin) }
        last = TextSensorEntity(context.objectId("code"), words("scanner.code"), icon = "mdi:barcode", get = { said })
        scanned = EventEntity(context.objectId("scanned"), words("scanner.scanned"), icon = "mdi:barcode-scan", eventTypes = listOf("product", "qr", "other", "nothing"))
        showSettings()
    }

    override fun stop() {
        stopped = true
        going?.abandon()
        main.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        shard.camera.release()
    }

    override fun entities(): List<ApiEntity> = listOf(scan, last, scanned)

    override fun onEvent(event: ShardEvent) {
        when (event) {
            is ShardEvent.LanguageChanged -> showSettings()
            is ShardEvent.ClaimHeld -> if (event.claim == Claim.Kind.CAMERA) main.post { going?.frames(!event.held) }
            else -> {}
        }
    }

    private fun showSettings() {
        val words = shard.words
        shard.settings.show(
            listOf(
                Setting.Switch(MIRROR, words("scanner.mirror"), words("scanner.mirror.detail"), true, SettingEntity.NONE),
                Setting.Note(words("scanner.note")),
            ),
        )
    }

    /** One card and the camera behind it. */
    private inner class Scan(val view: ScanView) {
        /** Null while it's being shown, which can already end it. */
        var card: Overlay? = null
        private val reader = CodeReader()
        private var ended = false

        /** On [worker]. */
        fun openCamera() {
            if (!shard.camera.take()) return main.post { view.say(shard.words("scanner.nocamera")) }.let {}
            // The card may have gone while the camera opened.
            if (going !== this) return shard.camera.release()
            shard.camera.analyze(FRAMES) { frame ->
                val picture = Picture.of(frame)
                view.show(picture)
                reader.read(picture)?.let { code -> main.post { end(code) } }
            }
            main.post { if (!ended) view.say(shard.words("scanner.hold")) }
        }

        /** Main thread. The camera's privacy switch went on, or its frames stopped, or [coming] back: the card says so instead of a frozen picture. */
        fun frames(coming: Boolean) {
            if (coming) { if (shard.camera.isHeld) view.say(shard.words("scanner.hold")) } else { view.clear(); view.say(shard.words("scanner.nocamera")) }
        }

        /** Main thread. The shard stops: the card goes, and Home Assistant hears nothing more of it. */
        fun abandon() {
            ended = true
            going = null
            card?.dismiss()
        }

        /** Main thread. The first of a code, a dismissal or the timeout ends it. */
        fun end(code: Code?) {
            if (ended) return
            ended = true
            going = null
            card?.dismiss()
            // Closing the camera can wait on a frame.
            if (!worker.isShutdown) worker.execute(shard.camera::release)
            if (code != null) {
                said = code.text.take(STATE_MAX)
                // The code first: an automation the event starts reads it.
                shard.publishStates()
            }
            shard.sendEvent(scanned, code?.kind?.name?.lowercase() ?: "nothing")
        }
    }

    private fun begin() {
        if (stopped || going != null) return
        val view = ScanView(shard.appContext, shard.theme, shard.prefs.getBoolean(MIRROR, true)).apply { say(shard.words("scanner.opening")) }
        val scan = Scan(view)
        going = scan
        val card = shard.overlays.show(view, OverlayOptions(timeoutMs = 60_000, wakeScreen = true) { scan.end(null) })
        scan.card = card
        // The panel shows no card during Do Not Disturb, or after six in a minute: no camera behind one nobody sees.
        if (!card.isShowing) scan.end(null) else if (going === scan) worker.execute(scan::openCamera)
    }

    private companion object {
        const val MIRROR = "mirror"
        const val FRAMES = 8f

        /** Home Assistant refuses a longer state. */
        const val STATE_MAX = 255
    }
}
