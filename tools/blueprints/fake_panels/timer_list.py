"""Home Assistant's own in-memory timer list for each stand-in panel, sent on as its ESPHome integration does (2026.12.4)."""

from homeassistant.components.timer_list import InMemoryTimerListEntity
from homeassistant.helpers.device_registry import CONNECTION_NETWORK_MAC, DeviceInfo


async def async_setup_entry(hass, entry, async_add_entities):
    """One list per panel."""
    async_add_entities([PanelTimers(p) for p in hass.data["fake_panels"].values()])


class PanelTimers(InMemoryTimerListEntity):
    """The timers of one panel."""

    _attr_has_entity_name = True
    _attr_name = "Timers"

    def __init__(self, panel):
        """Belongs to the panel's device."""
        super().__init__()
        self.panel = panel
        self._attr_unique_id = f"{panel.mac}-timers"
        self._attr_device_info = DeviceInfo(connections={(CONNECTION_NETWORK_MAC, panel.mac)})

    async def async_added_to_hass(self):
        """Tell the panel while it is connected."""
        await super().async_added_to_hass()
        self.panel.timers = self
        self.async_on_remove(self.async_subscribe_updates(self.panel.on_timer))
