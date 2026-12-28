package livekit.org.webrtc.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaRecorder

/**
 * The prefixed M150 builder asks AudioFlinger about both microphone effects in its constructor
 * and again in createAudioDeviceModule, even with both flags off. Its record and track constructors
 * accept the flags directly. Keep this adapter in their package so upgrades check those calls at
 * compile time. Only the final module constructor is private (kept for JNI by consumer-rules.pro).
 */
internal fun cameraAudioModule(
    context: Context,
    attributes: AudioAttributes,
    samples: JavaAudioDeviceModule.SamplesReadyCallback,
    errors: JavaAudioDeviceModule.AudioRecordErrorCallback,
): JavaAudioDeviceModule {
    val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val rate = WebRtcAudioManager.getSampleRate(manager)
    val record = WebRtcAudioRecord(
        context, WebRtcAudioRecord.newDefaultScheduler(), manager, MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        AudioFormat.ENCODING_PCM_16BIT, errors, null, samples, null, false, false, rate, 1,
    )
    val track = WebRtcAudioTrack(context, manager, attributes, null, null, null, false, true)
    val constructor = JavaAudioDeviceModule::class.java.getDeclaredConstructor(
        Context::class.java, AudioManager::class.java, WebRtcAudioRecord::class.java, WebRtcAudioTrack::class.java,
        Integer.TYPE, Integer.TYPE, java.lang.Boolean.TYPE, java.lang.Boolean.TYPE,
    )
    constructor.isAccessible = true
    return constructor.newInstance(context, manager, record, track, rate, rate, false, false)
}
