/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

/**
 * `FALLBACK_DOMAIN_ICONS` (`src/data/icons.ts`, the same from 2026.10 to 2027.1): what `ha-state-icon` and
 * `ha-domain-icon` draw for a domain Home Assistant sends no icon for. DomainIconsTest holds the whole table to Home
 * Assistant's.
 */
internal val FALLBACK_DOMAIN_ICONS = mapOf(
    "ai_task" to "mdi:star-four-points", "air_quality" to "mdi:air-filter", "alert" to "mdi:alert",
    "automation" to "mdi:robot", "battery" to "mdi:battery", "calendar" to "mdi:calendar", "climate" to "mdi:thermostat",
    "configurator" to "mdi:cog", "conversation" to "mdi:forum-outline", "counter" to "mdi:counter",
    "date" to "mdi:calendar", "datetime" to "mdi:calendar-clock", "demo" to "mdi:home-assistant",
    "device_tracker" to "mdi:account", "door" to "mdi:door-open", "garage_door" to "mdi:garage-open", "gate" to "mdi:gate",
    "google_assistant" to "mdi:google-assistant", "group" to "mdi:google-circles-communities",
    "homeassistant" to "mdi:home-assistant", "homekit" to "mdi:home-automation", "humidity" to "mdi:water-percent",
    "illuminance" to "mdi:brightness-6", "image_processing" to "mdi:image-filter-frames", "image" to "mdi:image",
    "infrared" to "mdi:led-on", "input_boolean" to "mdi:toggle-switch", "input_button" to "mdi:button-pointer",
    "input_datetime" to "mdi:calendar-clock", "input_number" to "mdi:ray-vertex", "input_select" to "mdi:format-list-bulleted",
    "input_text" to "mdi:form-textbox", "lawn_mower" to "mdi:robot-mower", "light" to "mdi:lightbulb",
    "moisture" to "mdi:water", "motion" to "mdi:motion-sensor", "notify" to "mdi:comment-alert", "number" to "mdi:ray-vertex",
    "occupancy" to "mdi:home-account", "persistent_notification" to "mdi:bell", "person" to "mdi:account",
    "plant" to "mdi:flower", "power" to "mdi:flash", "proximity" to "mdi:apple-safari", "radio_frequency" to "mdi:radio-tower",
    "remote" to "mdi:remote", "scene" to "mdi:palette", "schedule" to "mdi:calendar-clock", "script" to "mdi:script-text",
    "select" to "mdi:format-list-bulleted", "sensor" to "mdi:eye", "simple_alarm" to "mdi:bell", "siren" to "mdi:bullhorn",
    "stt" to "mdi:microphone-message", "sun" to "mdi:white-balance-sunny", "temperature" to "mdi:thermometer",
    "text" to "mdi:form-textbox", "time" to "mdi:clock", "timer" to "mdi:timer-outline", "template" to "mdi:code-braces",
    "todo" to "mdi:clipboard-list", "tts" to "mdi:speaker-message", "vacuum" to "mdi:robot-vacuum",
    "wake_word" to "mdi:chat-sleep", "weather" to "mdi:weather-partly-cloudy", "window" to "mdi:window-closed",
    "zone" to "mdi:map-marker-radius",
)
