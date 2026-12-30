"""The one entry of the stand-in panels, made by the integration itself."""

from homeassistant.config_entries import ConfigFlow


class FakePanelsFlow(ConfigFlow, domain="fake_panels"):
    """Takes no questions."""

    async def async_step_import(self, _data):
        """Make the entry."""
        return self.async_create_entry(title="Fake panels", data={})
