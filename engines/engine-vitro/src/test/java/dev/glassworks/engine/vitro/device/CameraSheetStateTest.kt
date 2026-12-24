/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Application
import android.view.TextureView
import androidx.test.core.app.ApplicationProvider
import dev.glassworks.engine.vitro.camera.CameraFitFrame
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A device step that gives up on a camera says what its player views show (#2880, CameraTalkStep). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CameraSheetStateTest {
    @Test fun saysWhetherAPlayerViewHasASurfaceAndAFirstFrame() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        assertEquals("no badge; no player view", CameraSheetState.describe(emptyList()))
        val frame = CameraFitFrame(ctx, "contain").apply { addView(TextureView(ctx).apply { alpha = 0f }) }
        assertEquals(
            "no badge; frame alpha 1.00 (0x0, not shown, window gone, detached): TextureView surface no, alpha 0.00, 0x0",
            CameraSheetState.describe(listOf(frame)),
        )
    }

    @Test fun namesTheH264DecodersAndWhatAndroidSaysTheyAre() {
        assertEquals("H.264 decoders: none", CameraSheetState.decoders(emptyList()))
        assertEquals(
            "H.264 decoders: c2.goldfish.h264.decoder (hardware), c2.android.avc.decoder (not hardware, software only), " +
                "OMX.google.h264.decoder (not hardware, software only, alias), old.decoder",
            CameraSheetState.decoders(listOf(
                CameraSheetState.Decoder("c2.goldfish.h264.decoder", hardware = true, softwareOnly = false, alias = false),
                CameraSheetState.Decoder("c2.android.avc.decoder", hardware = false, softwareOnly = true, alias = false),
                CameraSheetState.Decoder("OMX.google.h264.decoder", hardware = false, softwareOnly = true, alias = true),
                CameraSheetState.Decoder("old.decoder", null, null, null),
            )),
        )
    }
}
