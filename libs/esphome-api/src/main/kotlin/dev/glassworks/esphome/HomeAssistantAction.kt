package dev.glassworks.esphome

/**
 * An action of Home Assistant's the device runs, as ESPHome's `homeassistant.action` does.
 * [ApiServer.callHomeAssistant] sends it.
 *
 * Home Assistant runs it only when the owner turned on **Allow the device to perform Home Assistant actions** in the
 * device's ESPHome options. While that's off it drops the call, raises a repair issue that says so, and never answers.
 *
 * Wire format: `HomeassistantActionRequest` (35) with a `call_id`, in aioesphomeapi 46.25.0's api.proto.
 *
 * @property action The action, such as `media_player.media_pause`.
 * @property data Its data, as text: Home Assistant's own checks turn it into numbers and lists.
 * @property responseTemplate A Home Assistant template that turns what the action returns (`response`) into
 * [HomeAssistantActionResult.response], or null for no response. Only for an action that returns something: Home Assistant
 * refuses the others. Home Assistant runs the template, so never put text in it that came from somebody else.
 */
public class HomeAssistantAction(public val action: String, public val data: Map<String, String>, public val responseTemplate: String?) {
    /** An action without a response. */
    public constructor(action: String, data: Map<String, String> = emptyMap()) : this(action, data, null)

    init {
        require(NAME.matches(action)) { "action '$action' must be <domain>.<snake_case>" }
    }

    internal fun encode(callId: Int): ProtoWriter {
        val w = ProtoWriter().string(1, action, force = true)
        for ((k, v) in data) w.message(2, ProtoWriter().string(1, k).string(2, v))
        w.uint32(6, callId)
        return if (responseTemplate == null) w else w.bool(7, true).string(8, responseTemplate)
    }

    /** The action and its data's keys, without the values, so it is safe to log. */
    override fun toString(): String = "HomeAssistantAction($action, keys=${data.keys})"

    private companion object {
        val NAME = Regex("[a-z0-9_]+\\.[a-z0-9_]+")
    }
}

/**
 * How a [HomeAssistantAction] went (`HomeassistantActionResponse`, 130).
 *
 * @property success Whether Home Assistant ran it.
 * @property error Home Assistant's message when it didn't, or "". It can repeat the action's data: don't log it if that is private.
 * @property response What [HomeAssistantAction.responseTemplate] made, as JSON: `{"response": ...}`. "" if none was asked for.
 */
public class HomeAssistantActionResult(public val success: Boolean, public val error: String, public val response: String) {
    /** An answer without a response. */
    public constructor(success: Boolean, error: String) : this(success, error, "")
}
