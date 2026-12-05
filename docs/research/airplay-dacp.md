---
topic: panes
evidence: read
---

# AirPlay DACP: can an AirPlay 1 speaker pause and skip the sender?

**Status (2026-12-05): partly working.** The receiver reads the sender's remote control from its RTSP headers.
Checked against pyatv 0.18.0, a sender we didn't write. The panel looks the remote up over mDNS and sends DACP
commands, but only a fake remote has received them so far: no iPhone, iPad or Mac has been tried.

Device: none (JVM and Robolectric tests). Tools: pyatv 0.18.0 (`atvremote`), the `raop` library's tests.

## Question

The audio halo's sheet shows Play/Pause and skip only for what a source can carry out. AirPlay 1 has no way for a
speaker to talk back on the RTSP connection, so the sheet said "Pause and skip from the device that's playing".
Can the panel pause and skip the sender anyway?

## How we got here

iTunes' Remote app protocol, DACP (Digital Audio Control Protocol), runs the other way: the speaker is the client
and the sender is the server. Open receivers such as shairport-sync use it for their remote-control hooks. The
pieces:

- Every RTSP request from the sender carries `DACP-ID` (a 64-bit id in hex) and `Active-Remote` (a 32-bit number).
- The sender announces an HTTP server over mDNS as `iTunes_Ctrl_<DACP-ID>` under `_dacp._tcp`.
- The speaker sends `GET /ctrl-int/1/<command>` there, with the `Active-Remote` header as the credential.
  Commands include `playpause`, `play`, `pause`, `nextitem` and `previtem`.

That gave three things to check: that real senders send the headers, that the name and the request are right, and
what the speaker should do when the remote isn't there.

We weighed the toggle (`playpause`) against `play` and `pause` by name. The halo only learns that AirPlay paused
when audio stops arriving, about 3 s later (`AirPlaySpeaker.PAUSED_AFTER_NANOS`). In that window a second press of
the toggle would start the music again. Named commands can't do that, so the panel sends `pause` and `play`.

## What we tried

1. **pyatv's headers** (2026-12-05, verified). `PyatvInteropTest` streams a WAV from `atvremote` to the receiver,
   and the receiver's `onRemote` gets one `DacpRemote` per session:
   ```
   $ RAOP_ATVREMOTE=/tmp/pyatv-venv/bin/atvremote ./gradlew :raop:testDebugUnitTest --tests '*PyatvInteropTest*'
   PyatvInteropTest > pyatvStreamsAWavSampleForSample PASSED
   ```
   pyatv sends both headers on every request (`pyatv/support/rtsp.py`, `RtspSession.exchange`, read). Its `DACP-ID`
   is `f"{randrange(2**64):X}"`, so it isn't zero-padded and can be shorter than 16 digits. The receiver accepts
   1 to 16 hex digits and keeps the case it was sent in. pyatv serves no `_dacp._tcp` remote, so it can't test the
   commands themselves.
2. **The request** (2026-12-05, verified against a fake). `DacpRemoteTest` sends each command to a loopback HTTP
   server that answers 204 to the session's `Active-Remote` and 403 to anything else. It also checks a closed port
   and a remote that never answers (3 s connect and read timeouts; false, never an exception).
3. **The lookup** (untested on a network). `AirPlayRemote.mdns` browses `_dacp._tcp` with `NsdManager`, matches
   `iTunes_Ctrl_<DACP-ID>` without regard to case, resolves it, and gives up after 10 s. The pane's
   `AirPlayRemoteTest` drives it with a fake lookup.

## Result

| Claim | Evidence |
|---|---|
| Senders put `DACP-ID` and `Active-Remote` on the RTSP requests | pyatv 0.18.0, verified (1) |
| The remote is `iTunes_Ctrl_<DACP-ID>._dacp._tcp` | read: shairport-sync's documentation and pyatv's sender code; untested with Apple's senders |
| `GET /ctrl-int/1/{play,pause,nextitem,previtem}` with `Active-Remote` controls the sender | a fake remote only (2); untested with Apple's senders |

The halo offers its buttons only after the lookup finds the remote, and drops them when a command fails, falling
back to "Pause and skip from the device that's playing". A sender without a remote costs nothing but the lookup.

## How to reproduce

`RAOP_ATVREMOTE=<pyatv venv>/bin/atvremote ./gradlew :raop:testDebugUnitTest :pane-sendspin:testDebugUnitTest`
(loopback only; touches nothing on a panel).

## Open questions

- An iPhone, iPad and Mac with Apple Music, on a panel: does the remote resolve within 10 s, and do `play`,
  `pause`, `nextitem` and `previtem` act? Watch `adb logcat -s Glassworks.AirPlay` for "the sender's remote control
  answers on port", then press each button.
- Which apps don't announce a remote (podcasts apps, Spotify's AirPlay 1 output)? They should show no buttons.
- Does a Mac's Music app answer `play` after it paused itself, or only `playpause`?
