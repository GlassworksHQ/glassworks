/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

/**
 * baresip and re, built by native/build.sh, through libintercom.so (native/jni/intercom.c). One per process: baresip
 * keeps its state in globals. The libraries load from the shard's own folder, the class loader's library path.
 */
class NativeBaresip : Sip {
    override var listener: (SipEvent) -> Unit = {}

    override fun start(config: String): Int = nativeStart(config)
    override fun stop() = nativeStop()
    override fun account(aor: String?, password: String?): Int = nativeAccount(aor, password)
    override fun dial(uri: String, camera: Boolean): Int = nativeDial(uri, camera)
    override fun answer(id: String, camera: Boolean): Int = nativeCall(id, if (camera) ANSWER_WITH_CAMERA else ANSWER)
    override fun decline(id: String): Int = nativeCall(id, DECLINE)
    override fun hangUp(id: String): Int = nativeCall(id, HANG_UP)
    override fun mute(id: String, muted: Boolean): Int = nativeCall(id, if (muted) MUTE else UNMUTE)
    override fun addresses(ips: List<String>): Int = nativeAddresses(ips.toTypedArray())
    override fun sync() = nativeSync()
    override fun playbackGain(gain: Float) = nativeGain(gain)
    override fun register(): Int = nativeRegister()
    override fun display(id: String, surface: android.view.Surface?) = nativeDisplay(id, surface)
    override fun local(aor: String?): Int = nativeLocal(aor)
    override fun answer(id: String, header: String, camera: Boolean): Int = nativeAnswerWith(id, header, camera)
    override fun camera(id: String, on: Boolean): Int = nativeCall(id, if (on) CAMERA_ON else CAMERA_OFF)
    override fun picture(id: String, picture: Picture): Boolean =
        nativePicture(id, picture.data, picture.size, picture.key, picture.ptsUs) == EAGAIN
    override fun refuse(id: String, clocksDisagree: Boolean): Int = nativeRefuse(id, clocksDisagree)
    override fun localFingerprint(id: String): String? = nativeLocalFingerprint(id)
    override fun message(uri: String, body: String): Int = nativeMessage(uri, body)

    /** Two steps around the signing: the call exists (its Call-ID and this panel's fingerprint), then the INVITE goes. */
    override fun dialPanel(uri: String, camera: Boolean, sign: (callId: String, fingerprint: String) -> String): Int {
        val fingerprint = nativePanelPrepare(camera)?.takeIf { it.isNotEmpty() } ?: return ENOENT
        // baresip makes the Call-ID inside the connect; the bridge asks for the proof then (panelProof).
        signing = { callId -> sign(callId, fingerprint) }
        return try { nativePanelConnect(uri) } finally { signing = null }
    }

    /** The proof for the panel call being connected now, once its Call-ID exists; null if there's none. */
    @Volatile private var signing: ((String) -> String)? = null

    @Suppress("unused") // called from native code, on the thread that's connecting
    private fun panelProof(callId: String?, fingerprint: String?): String? =
        if (callId.isNullOrEmpty()) null else runCatching { signing?.invoke(callId) }.getOrNull()

    /** From the native loop thread: intercom.c's event codes. */
    @Suppress("unused") // called from native code
    private fun onEvent(code: Int, id: String?, peer: String?, name: String?, text: String?, extra: String?) {
        val e = when (code) {
            1 -> SipEvent.Registered(text.orEmpty())
            2 -> SipEvent.RegisterFailed(text.orEmpty())
            3 -> SipEvent.Incoming(id ?: return, peer.orEmpty(), name?.takeIf { it.isNotBlank() }, panelCall(extra), Media.parse(text))
            4 -> SipEvent.Outgoing(id ?: return, peer.orEmpty())
            5 -> SipEvent.Ringing(id ?: return)
            6 -> SipEvent.Established(id ?: return, panelCall(extra), Media.parse(text))
            7 -> SipEvent.Closed(id ?: return, text.orEmpty())
            8 -> SipEvent.AudioError(id.orEmpty(), text.orEmpty())
            9 -> SipEvent.Secure(id ?: return)
            10 -> SipEvent.Message(extra ?: return, text ?: return)
            11 -> SipEvent.Video(id ?: return, Media.parse(text))
            12 -> SipEvent.VideoSize(id ?: return, text?.toIntOrNull() ?: return, extra?.toIntOrNull() ?: return)
            13 -> SipEvent.CameraRefused(id ?: return)
            14 -> SipEvent.VideoStats(id ?: return, text?.toLongOrNull() ?: return, extra?.toLongOrNull() ?: 0L)
            15 -> SipEvent.VideoFrameDisplayed(id ?: return)
            else -> return
        }
        listener(e)
    }

    private external fun nativeStart(config: String): Int
    private external fun nativeStop()
    private external fun nativeAccount(aor: String?, password: String?): Int
    private external fun nativeDial(uri: String, camera: Boolean): Int
    private external fun nativeCall(id: String, op: Int): Int
    private external fun nativeAddresses(ips: Array<String>): Int
    private external fun nativeSync()
    private external fun nativeGain(gain: Float)
    private external fun nativeRegister(): Int
    private external fun nativeLocal(aor: String?): Int
    private external fun nativeAnswerWith(id: String, header: String, camera: Boolean): Int
    private external fun nativeRefuse(id: String, clocksDisagree: Boolean): Int
    private external fun nativePanelPrepare(camera: Boolean): String?
    private external fun nativePanelConnect(uri: String): Int
    private external fun nativeLocalFingerprint(id: String): String?
    private external fun nativeMessage(uri: String, body: String): Int
    private external fun nativePicture(id: String, data: ByteArray, size: Int, key: Boolean, ptsUs: Long): Int
    private external fun nativeDisplay(id: String, surface: android.view.Surface?)

    companion object {
        private const val ANSWER = 1
        private const val DECLINE = 2
        private const val HANG_UP = 3
        private const val MUTE = 4
        private const val UNMUTE = 5
        private const val ANSWER_WITH_CAMERA = 6
        private const val CAMERA_ON = 7
        private const val CAMERA_OFF = 8
        private const val ENOENT = 2
        private const val EAGAIN = 11

        /**
         * intercom.c's "<source>\t<fingerprint>\t<header>" for a call on the panel account, or null for a server call
         * (no details at all). Details that don't parse still make a panel call, with what's missing left out: it then
         * fails the proof check and is refused. A call on the panel account never passes as a server call.
         */
        fun panelCall(extra: String?): PanelCall? {
            if (extra == null) return null
            val p = extra.split('\t', limit = 3)
            return PanelCall(p[0], p.getOrNull(2)?.ifBlank { null }, p.getOrNull(1)?.ifBlank { null })
        }

        /** Loads the libraries, each after what it needs, so the linker finds them in the shard's folder. */
        fun load() {
            System.loadLibrary("re")
            System.loadLibrary("baresip")
            System.loadLibrary("intercom")
        }
    }
}
