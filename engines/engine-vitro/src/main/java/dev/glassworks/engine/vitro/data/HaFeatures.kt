/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import java.util.Locale

/**
 * What an entity's `supported_features` stand for (`get_domain_features.ts` and the enum of each domain's data file, the names
 * Home Assistant's details view gives them): English in every language, as there. The same in 2026.10, 2026.11 and 2026.12, but
 * for `ai_task`'s EVALUATE (2026.11) and `timer_list` (2026.12), which an older Home Assistant has no entity with.
 */
internal object HaFeatures {
    /** By domain, the name of each bit from the lowest up, "-" for one without. */
    private val NAMES = mapOf(
        "ai_task" to "generate_data,support_attachments,generate_image,evaluate",
        "alarm_control_panel" to "arm_home,arm_away,arm_night,trigger,arm_custom_bypass,arm_vacation",
        "assist_satellite" to "announce",
        "calendar" to "create_event,delete_event,update_event",
        "camera" to "on_off,stream",
        "climate" to "target_temperature,target_temperature_range,target_humidity,fan_mode,preset_mode,swing_mode,aux_heat,turn_off,turn_on,swing_horizontal_mode",
        "conversation" to "control",
        "cover" to "open,close,set_position,stop,open_tilt,close_tilt,stop_tilt,set_tilt_position,speed",
        "fan" to "set_speed,oscillate,direction,preset_mode,turn_off,turn_on",
        "humidifier" to "modes",
        "lawn_mower" to "start_mowing,pause,dock,stop",
        "light" to "-,-,effect,flash,-,transition",
        "lock" to "open",
        "media_player" to "pause,seek,volume_set,volume_mute,previous_track,next_track,-,turn_on,turn_off,play_media,volume_step,select_source,stop,clear_playlist,play,shuffle_set,select_sound_mode,browse_media,repeat_set,grouping,media_announce,media_enqueue,search_media",
        "notify" to "title",
        "remote" to "learn_command,delete_command,activity",
        "siren" to "turn_on,turn_off,tones,volume_set,duration",
        "timer_list" to "create_timer,pause_timer,cancel_timer,add_time,remove_timer,finish_timer",
        "todo" to "create_todo_item,delete_todo_item,update_todo_item,move_todo_item,set_due_date_on_item,set_due_datetime_on_item,set_description_on_item",
        "update" to "install,specific_version,progress,backup,release_notes",
        "vacuum" to "turn_on,turn_off,pause,stop,return_home,fan_speed,-,status,send_command,locate,clean_spot,map,state,start,clean_area",
        "valve" to "open,close,set_position,stop",
        "water_heater" to "target_temperature,operation_mode,away_mode,on_off",
        "weather" to "forecast_daily,forecast_hourly,forecast_twice_daily",
    )

    /** The names of those [features] has, or null in a domain that names none. */
    fun of(domain: String, features: Any?): List<String>? {
        val names = NAMES[domain] ?: return null
        val bits = (features as? Number)?.toLong() ?: 0L
        return names.split(',').filterIndexed { i, n -> n != "-" && bits and (1L shl i) != 0L }
            .map { it.replace('_', ' ').replaceFirstChar { c -> c.titlecase(Locale.ROOT) } }
    }
}
