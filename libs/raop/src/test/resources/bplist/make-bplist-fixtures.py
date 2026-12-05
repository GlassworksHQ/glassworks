#!/usr/bin/env python3
"""Writes the binary plist fixtures BinaryPlistTest reads, with Python's own plistlib (FMT_BINARY).

Run it from this folder: python3 make-bplist-fixtures.py. It writes only the .bplist files next to it, and is
deterministic: the same Python writes the same bytes. Every value is made up; none comes from a real device.
BinaryPlistTest builds the same values in Kotlin, checks that BinaryPlist reads each file back to them, and that
BinaryPlist writes them to the same bytes. Keep the two in step.
"""
import datetime
import os
import plistlib

HERE = os.path.dirname(os.path.abspath(__file__))


def write(name, value):
    data = plistlib.dumps(value, fmt=plistlib.FMT_BINARY, sort_keys=False)
    with open(os.path.join(HERE, name), "wb") as f:
        f.write(data)
    print(f"{name}: {len(data)} bytes")


# What an AirPlay 2 /info answer looks like, with made-up values.
write("info.bplist", {
    "name": "Kitchen panel",
    "deviceID": "02:11:22:33:44:55",
    "features": 0x1C340405FCA00,
    "statusFlags": 4,
    "protocolVersion": "1.1",
    "keepAliveLowPower": True,
    "keepAliveSendStatsAsBody": False,
    "audioLatencies": [
        {"inputLatencyMicros": 0, "outputLatencyMicros": 400000, "type": 100},
        {"audioType": "default", "inputLatencyMicros": 0, "outputLatencyMicros": 400000, "type": 100},
    ],
    "pk": bytes(range(32)),
    "initialVolume": -20.5,
})

# Every type, and every integer width at its edges.
write("types.bplist", [
    0, 1, 255, 256, 65535, 65536, 2**32 - 1, 2**32, 2**63 - 1, -1, -(2**63), 2**64 - 1,
    0.5, -1.25e300,
    True, False,
    "",
    "short",
    "a string longer than fourteen characters",
    "Küche ☕",
    "🎵",
    b"",
    bytes(range(256)) + bytes(44),
    datetime.datetime(2026, 12, 5, 12, 0, 0),
    datetime.datetime(1999, 12, 31, 23, 59, 59),
    plistlib.UID(1),
    plistlib.UID(300),
    [],
    {},
    {"nested": {"deeper": [1, [2, [3]]]}},
])

# More than 255 objects, so references take 2 bytes; more than 65535 bytes, so offsets take 4.
write("wide.bplist", {
    "numbers": list(range(1000, 1300)),
    "blob": bytes(i % 251 for i in range(70000)),
})

# Equal strings and numbers written once; one list object used twice is written once too.
shared = ["same", "same", 7]
write("shared.bplist", {"a": shared, "b": shared, "c": ["same", 7, 7.0]})
