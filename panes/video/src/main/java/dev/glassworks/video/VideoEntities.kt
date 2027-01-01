/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import dev.glassworks.esphome.ActionArg
import dev.glassworks.esphome.ActionArgType
import dev.glassworks.esphome.ActionResponse
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.TextSensorEntity

/**
 * The video pane's Home Assistant entities, made once by [VideoPane].
 *
 * - `play_media`, the action HA lists as `esphome.<panel>_play_media`, with `url`, `title` and `data` (a JSON object:
 *   `subtitle`, `artwork`, `start`, `controls`). It answers with success or the problem in words, so a mistake shows in the
 *   script's trace.
 * - `stop_media`, which closes the player.
 * - `video_status`, a sensor with what the player is doing: idle, loading, playing, paused or error. Close on the panel sets
 *   it to idle, so an automation hears the stop.
 *
 * Both actions take the API key only ([ApiAction.authOnly]): what shows full screen comes from Home Assistant, not
 * from anyone on the network.
 */
class VideoEntities(
    onPlay: (url: String, title: String, data: String) -> Unit,
    onStop: () -> Unit,
    phase: () -> Phase,
) {
    val play = ApiAction(
        "play_media",
        args = listOf(
            ActionArg("url", ActionArgType.STRING),
            ActionArg("title", ActionArgType.STRING),
            ActionArg("data", ActionArgType.STRING),
        ),
        supportsResponse = ActionResponse.STATUS,
    ) { call ->
        onPlay(call.string("url"), call.string("title"), call.string("data"))
        null
    }.apply { authOnly = true }

    val stop = ApiAction("stop_media", supportsResponse = ActionResponse.STATUS) { onStop(); null }.apply { authOnly = true }

    val state = TextSensorEntity("video_status", "Video", "mdi:play-box-outline") { phase().word }

    val all: List<ApiEntity> = listOf(play, stop, state)
}
