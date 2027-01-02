package dev.glassworks.esphome

import org.junit.Assert.assertEquals
import org.junit.Test

class NumberCommandTest {
    @Test fun aValueStaysInRangeAndOneThatIsNoNumberIsLeftOut() {
        val sets = mutableListOf<Float>()
        val number = NumberEntity("n", "N", min = 0f, max = 50f, step = 5f, get = { 0f }, set = { sets += it })
        for (v in listOf(Float.NaN, 20f, Float.POSITIVE_INFINITY, 80f, Float.NEGATIVE_INFINITY, -3f)) {
            number.command(ProtoMessage(ProtoWriter().fixed32(1, number.key, true).float(2, v).toByteArray()))
        }
        assertEquals(listOf(20f, 50f, 0f), sets)
    }

    @Test fun brightnessLightDropsNonFiniteBrightnessAndKeepsValidState() {
        val sets = mutableListOf<Pair<Boolean?, Float?>>()
        val light = BrightnessLightEntity("s", "S", get = { true to 1f }, set = { on, b -> sets += on to b })
        for (v in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            light.command(ProtoMessage(ProtoWriter().fixed32(1, light.key, true).bool(4, true).float(5, v).toByteArray()))
        }
        light.command(ProtoMessage(ProtoWriter().fixed32(1, light.key, true).bool(2, true).bool(3, true).bool(4, true).float(5, Float.NaN).toByteArray()))
        light.command(ProtoMessage(ProtoWriter().fixed32(1, light.key, true).bool(4, true).float(5, 1.5f).toByteArray()))
        light.command(ProtoMessage(ProtoWriter().fixed32(1, light.key, true).bool(4, true).float(5, -0.5f).toByteArray()))
        assertEquals(listOf(true to null, null to 1f, null to 0f), sets)
    }

    @Test fun mediaPlayerDropsNonFiniteVolumeAndClampsFiniteVolume() {
        val calls = mutableListOf<MediaPlayerCommandData>()
        val player = MediaPlayerEntity(
            "sp", "Speaker", formats = emptyList(), featureFlags = 0,
            get = { MediaPlayerStateData(MediaState.IDLE, 0.5f, false) },
            handle = { calls += it },
        )
        for (v in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            player.command(ProtoMessage(ProtoWriter().fixed32(1, player.key, true).bool(4, true).float(5, v).toByteArray()))
        }
        player.command(ProtoMessage(ProtoWriter().fixed32(1, player.key, true).bool(2, true).uint32(3, MediaCommand.PLAY).bool(4, true).float(5, Float.NaN).toByteArray()))
        player.command(ProtoMessage(ProtoWriter().fixed32(1, player.key, true).bool(4, true).float(5, 1.8f).toByteArray()))
        player.command(ProtoMessage(ProtoWriter().fixed32(1, player.key, true).bool(4, true).float(5, -0.3f).toByteArray()))
        assertEquals(
            listOf(
                MediaPlayerCommandData(MediaCommand.PLAY, null, null, false),
                MediaPlayerCommandData(null, 1f, null, false),
                MediaPlayerCommandData(null, 0f, null, false),
            ),
            calls,
        )
    }
}
