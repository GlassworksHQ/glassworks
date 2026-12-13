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
    override fun dial(uri: String): Int = nativeDial(uri)
    override fun answer(id: String): Int = nativeCall(id, ANSWER)
    override fun decline(id: String): Int = nativeCall(id, DECLINE)
    override fun hangUp(id: String): Int = nativeCall(id, HANG_UP)
    override fun mute(id: String, muted: Boolean): Int = nativeCall(id, if (muted) MUTE else UNMUTE)
    override fun addresses(ips: List<String>): Int = nativeAddresses(ips.toTypedArray())
    override fun sync() = nativeSync()
    override fun playbackGain(gain: Float) = nativeGain(gain)
    override fun register(): Int = nativeRegister()

    /** From the native loop thread: intercom.c's event codes. */
    @Suppress("unused") // called from native code
    private fun onEvent(code: Int, id: String?, peer: String?, name: String?, text: String?) {
        val e = when (code) {
            1 -> SipEvent.Registered(text.orEmpty())
            2 -> SipEvent.RegisterFailed(text.orEmpty())
            3 -> SipEvent.Incoming(id ?: return, peer.orEmpty(), name?.takeIf { it.isNotBlank() })
            4 -> SipEvent.Outgoing(id ?: return, peer.orEmpty())
            5 -> SipEvent.Ringing(id ?: return)
            6 -> SipEvent.Established(id ?: return)
            7 -> SipEvent.Closed(id ?: return, text.orEmpty())
            8 -> SipEvent.AudioError(id.orEmpty(), text.orEmpty())
            else -> return
        }
        listener(e)
    }

    private external fun nativeStart(config: String): Int
    private external fun nativeStop()
    private external fun nativeAccount(aor: String?, password: String?): Int
    private external fun nativeDial(uri: String): Int
    private external fun nativeCall(id: String, op: Int): Int
    private external fun nativeAddresses(ips: Array<String>): Int
    private external fun nativeSync()
    private external fun nativeGain(gain: Float)
    private external fun nativeRegister(): Int

    companion object {
        private const val ANSWER = 1
        private const val DECLINE = 2
        private const val HANG_UP = 3
        private const val MUTE = 4
        private const val UNMUTE = 5

        /** Loads the libraries, each after what it needs, so the linker finds them in the shard's folder. */
        fun load() {
            System.loadLibrary("re")
            System.loadLibrary("baresip")
            System.loadLibrary("intercom")
        }
    }
}
