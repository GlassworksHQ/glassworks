package dev.glassworks.hawebrtc

import android.media.audiofx.AudioEffect
import livekit.org.webrtc.audio.JavaAudioDeviceModule
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], shadows = [CameraAudioTest.UnavailableEffects::class])
class CameraAudioTest {
    @Implements(AudioEffect::class)
    class UnavailableEffects {
        companion object {
            @JvmStatic @Implementation
            fun queryEffects(): Array<AudioEffect.Descriptor> = throw AssertionError("Android effects service unavailable")
        }
    }

    @Test fun theRealCameraModuleSkipsEffectsAndLeavesOtherBuildersAlone() {
        WebRtcRuntime.cameraAudio(RuntimeEnvironment.getApplication()).release()
        assertThrows(AssertionError::class.java) { JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported() }
        assertThrows(AssertionError::class.java) { JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported() }
    }
}
