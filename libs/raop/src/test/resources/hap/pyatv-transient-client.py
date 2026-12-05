#!/usr/bin/env python3
"""Pairs with a receiver the way pyatv 0.18.0 pairs with an Apple TV or a Mac, then asks it for /info.

PyatvInteropTest runs it against the receiver on 127.0.0.1: python -I pyatv-transient-client.py HOST PORT [PIN].
It touches only that address and port, over one TCP connection, and keeps nothing.

1. pyatv's own transient pairing: verify_connection() with TRANSIENT_CREDENTIALS, the procedure pyatv runs for any
   AirPlay 2 receiver (POST /pair-pin-start, then /pair-setup M1 to M4 with SRP-6a and PIN 3939), which then turns
   on its HAP session encryption on the connection.
2. pyatv checks only M4's HTTP status and drops its body, so this checks the receiver's proof in it (or its error)
   with srptools, the SRP library pyatv uses.
3. GET /info over the encrypted connection, read with plistlib.

It prints one JSON line: {"m4": "verified" | <what went wrong>, "info": {...} | null, "error": null | "..."}.
A PIN other than 3939 (the third argument) makes the receiver refuse M3, which the test checks too.
"""
import asyncio
import binascii
import json
import plistlib
import sys

from pyatv.auth import hap_tlv8
from pyatv.auth.hap_pairing import TRANSIENT_CREDENTIALS
from pyatv.protocols.airplay.auth import hap_transient, verify_connection
from pyatv.support.http import http_connect


async def main(host, port, pin):
    hap_transient.TRANSIENT_PIN = pin
    conn = await http_connect(host, port)
    replies = []
    post = conn.post

    async def recording_post(path, *args, **kwargs):
        reply = await post(path, *args, **kwargs)
        replies.append((path, reply))
        return reply

    conn.post = recording_post
    result = {"m4": None, "info": None, "error": None}
    try:
        verifier = await verify_connection(TRANSIENT_CREDENTIALS, conn)
        m4 = hap_tlv8.read_tlv(replies[-1][1].body)
        if m4.get(hap_tlv8.TlvValue.SeqNo) != b"\x04":
            result["m4"] = "not M4"
        elif hap_tlv8.TlvValue.Error in m4:
            result["m4"] = "error %d" % m4[hap_tlv8.TlvValue.Error][0]
        elif not verifier.srp._session.verify_proof(binascii.hexlify(m4[hap_tlv8.TlvValue.Proof])):
            result["m4"] = "bad proof"
        else:
            result["m4"] = "verified"
            reply = await conn.get("/info")
            info = plistlib.loads(reply.body)
            result["info"] = {k: (binascii.hexlify(v).decode() if isinstance(v, bytes) else v) for k, v in info.items()}
    except Exception as e:  # the test reads what failed from the JSON
        result["error"] = "%s: %s" % (type(e).__name__, e)
    finally:
        conn.close()
    print(json.dumps(result))


asyncio.run(main(sys.argv[1], int(sys.argv[2]), int(sys.argv[3]) if len(sys.argv) > 3 else 3939))
