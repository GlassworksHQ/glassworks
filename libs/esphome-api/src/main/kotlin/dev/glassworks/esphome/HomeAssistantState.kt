package dev.glassworks.esphome

/**
 * Something of Home Assistant's the device reads: an entity's state, or one of its attributes, as ESPHome's
 * `homeassistant` sensors do. [ApiServer.followHomeAssistantStates] and [ApiServer.requestHomeAssistantStates] take it.
 *
 * Wire format: `SubscribeHomeAssistantStateResponse` (39), in aioesphomeapi 46.25.0's api.proto. Home Assistant asks for
 * these with `SubscribeHomeAssistantStatesRequest` (38) on every connection, and needs no option turned on.
 *
 * @property entityId The entity, such as `media_player.kitchen`.
 * @property attribute The attribute, such as `media_title`; null for the state itself.
 */
public class HomeAssistantStateId(public val entityId: String, public val attribute: String? = null) {
    init {
        require(ENTITY.matches(entityId)) { "not an entity id: '$entityId'" }
        require(attribute == null || attribute.isNotEmpty()) { "an attribute has a name; leave it null for the state" }
    }

    internal fun encode(once: Boolean): ProtoWriter =
        ProtoWriter().string(1, entityId).string(2, attribute.orEmpty()).bool(3, once)

    /** The same entity and attribute. */
    override fun equals(other: Any?): Boolean =
        other is HomeAssistantStateId && entityId == other.entityId && attribute == other.attribute

    /** By entity and attribute. */
    override fun hashCode(): Int = 31 * entityId.hashCode() + attribute.hashCode()

    /** `media_player.kitchen` or `media_player.kitchen.media_title`. */
    override fun toString(): String = if (attribute == null) entityId else "$entityId.$attribute"

    private companion object {
        val ENTITY = Regex("[a-z0-9_]+\\.[a-z0-9_]+")
    }
}

/**
 * A value Home Assistant sent for a [HomeAssistantStateId] (`HomeAssistantStateResponse`, 40).
 *
 * Home Assistant sends an attribute as text (`str()` of it; on and off for a boolean). When an attribute goes away,
 * Home Assistant 2026.12 and later send [GONE], and earlier ones send nothing: ask again with
 * [ApiServer.requestHomeAssistantStates] to tell. An attribute the entity doesn't have gets no answer either.
 *
 * @property id What it's the value of.
 * @property value The value, as text.
 */
public class HomeAssistantState(public val id: HomeAssistantStateId, public val value: String) {
    /** What it's of, without the value, so it is safe to log. */
    override fun toString(): String = "HomeAssistantState($id)"

    /** What Home Assistant's values mean. */
    public companion object {
        /** The value of an attribute that went away, from Home Assistant 2026.12 on. */
        public const val GONE: String = "None"

        /** Null for one with no entity a device could have asked for. */
        internal fun decode(m: ProtoMessage): HomeAssistantState? = try {
            HomeAssistantState(HomeAssistantStateId(m.string(1), m.string(3).ifEmpty { null }), m.string(2))
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
