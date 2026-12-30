package dev.glassworks.voice

/**
 * The microphone and wake word side of the assistant, and the wake word catalog Home Assistant picks
 * from. [VoiceEngine] is the real one; tests and apps without a microphone pass their own.
 */
public interface VoiceInput : WakeWordCatalog {
    /** An input that can confirm its recorder has stopped before a camera takes over. */
    public interface Releasable : VoiceInput {
        /**
         * Mute the input. After the recorder's bounded stop, [VoiceEngine] calls [onReleased] on its
         * voice executor. True means the running input is still muted and all readers have exited.
         * False means the caller must keep its recorder closed, including when a read outlasts the stop.
         *
         * Stopping the engine can cancel the callback. Callers need an independent deadline. Assist
         * refuses the handover after 2.5 seconds and ignores a late reply.
         */
        public fun muteAndAwaitRelease(onReleased: (Boolean) -> Unit)
    }

    /** Recorder state shared across input instances, including an engine being replaced. */
    public companion object {
        /** A previous engine may still be inside AudioRecord.read after its bounded stop. */
        public val microphoneReleased: Boolean get() = Microphone.allReleased
    }

    /** Where a detection starts a run, and where the run's audio goes. Set before [start]. */
    public var controller: VoiceAssistantController?

    /** The wake word score (0 to 1) that counts as a detection of the first word; the second uses its model's own. */
    public var threshold: Float

    /** Local failures (models missing, microphone), on a background thread. */
    public var onError: ((String) -> Unit)?

    /**
     * The level (0 to 1, -55 dBFS to -15 dBFS) of each microphone frame sent to Home Assistant, after the
     * gain, for an orb or a meter; 0 when the stream stops, and when the microphone is muted or stopped.
     * On the microphone's thread, or on the thread that mutes or stops it. [VoiceEngine]
     * reports it; an input that has no levels (a test's fake) keeps this default, which reads null and
     * ignores what is set.
     */
    public var onMicLevel: ((Float) -> Unit)?
        get() = null
        set(_) {}

    /**
     * Whether the wake word can listen now, and if not, why. Starting before [start] and after [stop]. An input
     * that can't tell (a test's fake) keeps this default, Ready.
     */
    public val readiness: VoiceReadiness
        get() = VoiceReadiness.Ready

    /** Whether the input can stream audio for a manual start, independently of the wake word. */
    public val microphoneReady: Boolean
        get() = readiness == VoiceReadiness.Ready

    /** Gets [readiness] each time it changes, on a background thread. A fake that can't tell ignores it. */
    public var onReadiness: ((VoiceReadiness) -> Unit)?
        get() = null
        set(_) {}

    /** After a failure ([readiness]), tries the wake word again now instead of at its next retry. */
    public fun retryNow() {}

    /**
     * Listens for the words the app has stored or somebody picked on the panel: the first and the second, "" for none, as
     * [VoiceEngine]'s callback gave them. Unlike [setActive], which is Home Assistant's pick, it says which is which.
     */
    public fun setWords(words: List<String>) { setActive(words.filter { it.isNotEmpty() }.distinct()) }

    /** Starts listening for the wake word; with [muted], the microphone stays closed until [setMuted] false. */
    public fun start(muted: Boolean)

    /** Stops listening and frees the microphone and the models. */
    public fun stop()

    /** Closes (true) or opens (false) the microphone. */
    public fun setMuted(m: Boolean)

    /** The linear gain on the microphone's samples (1 = unchanged). */
    public fun setGain(g: Float)
}

/** Optional handoff for an input that can share a recorder with other owners. */
public interface ShareableVoiceInput : VoiceInput {
    /** After stop(), a device read can outlive the bounded wait. Only true once its recorder is free. */
    public val microphoneReleased: Boolean

    /** Stop recording synchronously for another owner. False during a run or if release times out. */
    public fun yieldMicrophone(): Boolean

    /** Give the microphone back to wake word detection, respecting the current mute switch. */
    public fun resumeMicrophone()
}
