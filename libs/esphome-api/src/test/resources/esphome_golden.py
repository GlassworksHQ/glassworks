"""Prints the golden bytes in ActionsCameraWireTest and TimesWireTest, made by aioesphomeapi's own api_pb2 (the client
Home Assistant uses). Run it with the aioesphomeapi version in test-requirements.txt:
  python -I esphome_golden.py
It only prints; it touches nothing."""
from aioesphomeapi import api_pb2 as p
r = p.ExecuteServiceRequest(key=0x12345678, call_id=7, return_response=True)
a = r.args
a.add(bool_=True); a.add(int_=-42); a.add(float_=1.5); a.add(string_="héllo")
x = a.add(); x.bool_array.extend([True, False, True])
x = a.add(); x.int_array.extend([1, -2, 300])
x = a.add(); x.float_array.extend([0.5, -2.0])
x = a.add(); x.string_array.extend(["a", "", "c"])
print("execute", r.SerializeToString().hex())
r2 = p.ExecuteServiceRequest(key=0x12345678); r2.args.add(legacy_int=-5)
print("legacy", r2.SerializeToString().hex())
def fnv(s):
    h = 0x811C9DC5
    for b in s.encode(): h = ((h ^ b) * 0x01000193) & 0xFFFFFFFF
    return h
l = p.ListEntitiesServicesResponse(name="notify", key=fnv("notify"), supports_response=p.SUPPORTS_RESPONSE_OPTIONAL)
l.args.add(name="title", type=p.SERVICE_ARG_TYPE_STRING); l.args.add(name="flag", type=p.SERVICE_ARG_TYPE_BOOL); l.args.add(name="levels", type=p.SERVICE_ARG_TYPE_INT_ARRAY)
print("list_services", l.SerializeToString().hex())
c = p.ListEntitiesCameraResponse(object_id="porch", key=fnv("porch"), name="Porch", icon="mdi:cctv", entity_category=2)
print("list_camera", c.SerializeToString().hex())
print("image_chunk", p.CameraImageResponse(key=fnv("porch"), data=bytes([0xFF,0xD8,0xFF]), done=True).SerializeToString().hex())
print("image_empty", p.CameraImageResponse(key=fnv("porch"), done=True).SerializeToString().hex())
print("resp_ok", p.ExecuteServiceResponse(call_id=7, success=True, response_data=b'{"a":1}').SerializeToString().hex())
print("resp_err", p.ExecuteServiceResponse(call_id=7, error_message="no").SerializeToString().hex())
print("req_cam", p.CameraImageRequest(stream=True).SerializeToString().hex())
e = p.HomeassistantActionRequest(service="esphome.notification_action", is_event=True)
e.data.add(key="action", value="open_gate"); e.data.add(key="tag", value="doorbell")
print("ha_event", e.SerializeToString().hex())
w = fnv("wake_up")
print("list_time", p.ListEntitiesTimeResponse(object_id="wake_up", key=w, name="Wake-up time", icon="mdi:alarm", disabled_by_default=True, entity_category=1).SerializeToString().hex())
print("time_state", p.TimeStateResponse(key=w, hour=7, minute=30, second=5).SerializeToString().hex())
print("time_midnight", p.TimeStateResponse(key=w).SerializeToString().hex())
print("time_missing", p.TimeStateResponse(key=w, missing_state=True).SerializeToString().hex())
print("time_command", p.TimeCommandRequest(key=w, hour=23, minute=59, second=58).SerializeToString().hex())
b = fnv("next_backup")
print("list_datetime", p.ListEntitiesDateTimeResponse(object_id="next_backup", key=b, name="Next backup", icon="mdi:backup-restore", disabled_by_default=True, entity_category=1).SerializeToString().hex())
print("datetime_state", p.DateTimeStateResponse(key=b, epoch_seconds=4102444800).SerializeToString().hex())
print("datetime_missing", p.DateTimeStateResponse(key=b, missing_state=True).SerializeToString().hex())
print("datetime_command", p.DateTimeCommandRequest(key=b, epoch_seconds=4102444800).SerializeToString().hex())
print("device_info_project", p.DeviceInfoResponse(name="t", mac_address="02:00:00:00:00:01", esphome_version="2026.10.2", compilation_time="now", model="Tablet", project_name="acme.wall_tablet", project_version="1.4.0", manufacturer="Me", friendly_name="T").SerializeToString().hex())
