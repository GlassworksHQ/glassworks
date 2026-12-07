<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-library-raop-on-dark.svg">
      <img alt="raop, a Glassworks library" src="https://www.glassworks.dev/brand/banner-library-raop-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">raop</h1>

<p align="center">
  <b>An AirPlay audio receiver for Android.</b><br>
  iPhones, iPads and Macs play to the device like any AirPlay speaker.
</p>

<p align="center">
  <a href="../../LICENSE">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-license-mit-on-dark.svg">
      <img alt="License: MIT" src="https://www.glassworks.dev/brand/badge-license-mit-on-light.svg" height="30">
    </picture>
  </a>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-alpha-on-dark.svg">
    <img alt="Status: alpha" src="https://www.glassworks.dev/brand/badge-status-alpha-on-light.svg" height="30">
  </picture>
  <a href="https://github.com/orgs/GlassworksHQ/projects/1">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-roadmap-on-dark.svg">
      <img alt="Roadmap" src="https://www.glassworks.dev/brand/badge-roadmap-on-light.svg" height="30">
    </picture>
  </a>
</p>

---

An AirPlay 1 receiver for Android, in plain Kotlin. Senders find the device in their AirPlay menu and
play to it: the library answers their RTSP session, proves it holds the key they check for, unwraps the
session's AES key, decrypts and decodes the audio (Apple Lossless or PCM), and asks again for packets
the network lost. It hands you PCM with the time each packet should be heard on your clock, so
several receivers playing the same stream stay together.

RAOP (Remote Audio Output Protocol) is the protocol's own name, and the one AirPlay speakers announce
over mDNS (`_raop._tcp`). AirPlay 2 isn't supported yet: the library has the first pieces of it (see
[AirPlay 2 groundwork](#airplay-2-groundwork)), but nothing turns them on, and senders see an AirPlay 1 speaker.

It has no Pane API and no app classes. The Glassworks music pane wraps it with settings and entities.
Package `dev.glassworks.raop`, MIT licensed (the ported ALAC decoder stays Apache-2.0), minSdk 23.

## Use it in your own app

The receiver hands you PCM and the time to play it. [`synced-audio`](../synced-audio/README.md)
plays it at that time:

```kotlin
val playing = AtomicBoolean(true) // the audio thread runs until stop() clears it
val sink = AudioTrackSink()
val scheduler = PlaybackScheduler(sink, { StreamClock.LOCAL }) // presentAtNanos is on this device's clock
var rate = 44_100
val receiver = RaopReceiver(
    name = "Kitchen panel",          // what the AirPlay menu shows
    hardwareId = myStableRandomId,   // 6 bytes, the same on every start; not the real MAC
    output = object : RaopReceiver.Output {
        override fun start(sampleRate: Int, channels: Int) { rate = sampleRate; scheduler.start(PcmFormat(sampleRate, channels)) }
        override fun write(pcm: ShortArray, frames: Int, presentAtNanos: Long) {
            scheduler.push(PcmChunk(presentAtNanos / 1000, pcm, frames, rate, pcm.size / frames))
        }
        override fun flush() = scheduler.clear()
        override fun stop() = scheduler.end()
    },
    listener = object : RaopReceiver.Listener {
        override fun onVolume(db: Float) = sink.setGain(RaopReceiver.gainOf(db))
        override fun onMetadata(metadata: RaopReceiver.Metadata) { showNowPlaying(metadata.title, metadata.artist) }
    },
)
thread(name = "audio", isDaemon = true) {
    try {
        while (playing.get()) if (!scheduler.step()) scheduler.awaitWork(200)
    } finally {
        scheduler.end()
        sink.close() // the audio thread owns the output: it releases the AudioTrack when it stops
    }
}
val port = receiver.start(5000)
```

Then announce it, with Android's `NsdManager` or any mDNS responder:

```kotlin
val info = NsdServiceInfo().apply {
    serviceName = receiver.serviceName   // "021122334455@Kitchen panel"
    serviceType = "_raop._tcp"
    this.port = port
    receiver.txtRecord.forEach { (k, v) -> setAttribute(k, v) }
}
nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener)
```

When you're done, undo all three: take it out of the AirPlay menu, stop the receiver, and let the
audio thread end, which closes the `AudioTrack`:

```kotlin
nsdManager.unregisterService(registrationListener) // the same listener it was registered with
receiver.stop()                                    // closes its sockets and ends the sender's session
playing.set(false)                                 // the audio thread leaves its loop and closes the sink
```

One sender plays at a time; a new sender takes over from the one playing, as AirPlay speakers do.

`write` gets packets in arrival order, and a packet the network lost arrives late, when it's resent.
The scheduler puts them back in order by `presentAtNanos`. With an output of your own, order them
yourself and start each one when `System.nanoTime()` reaches it, less the output's own latency.

## What's in it

| | |
|---|---|
| `RaopReceiver` | The receiver: RTSP (`OPTIONS`, `ANNOUNCE`, `SETUP`, `RECORD`, `FLUSH`, `PAUSE`, `SET_PARAMETER`, `GET_PARAMETER`, `TEARDOWN`), the `Apple-Challenge`, the audio, control and timing sockets, resend requests, and the track's volume, metadata, cover and progress. |
| `RaopReceiver.Output`, `RaopReceiver.Listener` | Where the audio and the track details go. Output calls come one at a time; listener calls come in order on their own thread, so a listener may call `stop()`. |
| `RaopReceiver.gainOf` | AirPlay's volume (-30 to 0 dB, -144 for mute) as a gain from 0 to 1. |
| `DacpRemote` | The sender's remote control (DACP), as `Listener.onRemote` hands it over: pause, play or skip the device that plays. |
| internal | The ALAC decoder (a port of Apple's), RSA and AES, the SDP and DMAP parsers, and the clock sync with the sender. |
| internal, off | AirPlay 2 groundwork: binary plists, HomeKit transient pairing and the encrypted RTSP channel. |

The manifest adds `INTERNET`. The library doesn't log.

## Pause and skip the sender

A sender that can be controlled names its remote control in its requests, and `Listener.onRemote` hands it to you
as a `DacpRemote` after `onSessionStarted`. The sender announces the remote over mDNS as `remote.serviceName`
(`iTunes_Ctrl_<DACP-ID>`) under `_dacp._tcp`. Find it, as you announce the receiver, then send commands to the port
it gives. `send` blocks for a network round trip (at most `DacpRemote.TIMEOUT_MS` in all), so call it off the main
thread:

```kotlin
override fun onRemote(remote: DacpRemote) {
    // Browse DacpRemote.SERVICE_TYPE for remote.serviceName (NsdManager on Android), then resolve it.
    val (port, host) = findDacp(remote.serviceName) ?: return // no announcement: the sender can't be controlled
    if (!remote.isSender(host)) return // another host announces the sender's name: not the sender's port
    executor.execute { remote.send(DacpRemote.Command.NEXT, port) } // GET /ctrl-int/1/nextitem, Active-Remote: …
}
```

`send` only connects to `remote.sender`, the address the AirPlay session came from (with its interface, for a
link-local IPv6 sender), as shairport-sync does: anyone on the network can announce `iTunes_Ctrl_<DACP-ID>`, and the
`Active-Remote` token is the session's credential. `isSender` turns down a resolved address of the same family that
isn't the sender's. `send` returns false when the sender refuses or doesn't answer. Then the remote is gone; stop
offering its buttons. `DacpRemote.toString()` leaves the token out, so don't log it either.

## How AirPlay 1 works

The parts a receiver has to get right, in the order a sender uses them:

1. **The challenge.** On `OPTIONS`, the sender sends 16 random bytes in `Apple-Challenge`. The receiver
   appends the address the sender reached it on and its 6-byte hardware id, pads it to 32 bytes and
   signs it with the AirPort Express's RSA key (PKCS#1 v1.5, no digest). That key has been public since
   2011 and every open receiver carries it.
2. **The keys.** `ANNOUNCE` carries SDP: the codec (`AppleLossless` with its parameters in `a=fmtp`, or
   `L16` PCM), and the session's AES-128 key, wrapped with the same RSA key (OAEP, SHA-1), with its IV.
3. **The sockets.** `SETUP` names the sender's control and timing ports; the receiver opens three UDP
   ports (audio, control, timing) and answers with them.
4. **The audio.** RTP packets of 352 frames, each payload AES-CBC encrypted from the same IV (only whole
   16-byte blocks; the tail is clear). A gap in sequence numbers is asked for again on the control port.
5. **The timing.** The receiver sends NTP-style timing requests to learn the offset between the
   sender's clock and its own. On the control port, sync packets say which RTP time is heard at which
   NTP time. Together they give each packet's time on the receiver's clock.

## AirPlay 2 groundwork

AirPlay 2 is on its way, one piece at a time, in the order the
[AirPlay 2 research note](../../docs/research/airplay2.md#the-plan) gives. The pieces so far are internal and switched
off: the receiver doesn't advertise AirPlay 2, and with the switch off it answers exactly as before.

- **Binary plists** (`BinaryPlist`). Apple's `bplist00`, which AirPlay 2 uses for `/info`, SETUP and most other
  bodies: dicts, arrays, ASCII and UTF-16 strings, integers of every width, reals, booleans, data, dates and UIDs. It
  writes a file byte for byte as Python's `plistlib` does. It refuses a malformed file (offsets out of range, counts
  larger than the file, cycles, nesting deeper than 32, more than 100,000 values) with an error instead of looping or
  allocating what the file claims.
- **Transient pairing** (`TransientPairing`, `Tlv8`, `SrpServer`). HomeKit pair-setup M1 to M4 with the transient flag,
  as AirPlay 2 senders run it: SRP-6a in RFC 5054's 3072-bit group with SHA-512, user `Pair-Setup`, PIN 3939, in TLV8.
  Transient pairing has no pair-verify and keeps no keys. Full HomeKit pairing (M5 and M6, pair-verify, stored
  controllers) comes later.
- **The encrypted RTSP channel** (`HapInputStream`, `HapOutputStream`). After M4, both sides derive keys with
  HKDF-SHA-512 (`Control-Salt`, `Control-Write-Encryption-Key`, `Control-Read-Encryption-Key`) and every byte is sent
  in ChaCha20-Poly1305 frames of up to 1,024 bytes, as HomeKit does.

With the internal switch on (tests only), the RTSP server also takes HTTP/1.1 request lines, the way senders pair,
and answers `POST /pair-pin-start`, `POST /pair-setup` and `GET /info` (a binary plist with the receiver's name and id,
no feature bits yet).

## Gradle

Not on Maven Central yet. In this repository: `implementation(project(":raop"))`. An Android library
(AAR), minSdk 23 (Android 6). Besides the Kotlin standard library it depends on Bouncy Castle
(`org.bouncycastle:bcprov-jdk18on`, MIT) for ChaCha20-Poly1305 and HKDF, which Android doesn't have at API 23.

## Tests

`./gradlew :raop:testDebugUnitTest`.

- `AlacDecoderTest` decodes ffmpeg's Apple Lossless and checks every sample against the source, stereo
  and mono. The source takes every path in the decoder: predicted and verbatim frames, zero runs and
  matrixed stereo. `src/test/resources/make-alac-fixtures.sh` makes the files.
- `RaopReceiverTest` plays a sender written from the protocol against the receiver: the challenge
  (checked with the public key), an encrypted ALAC stream with one packet lost and resent, the times
  each packet is heard, volume, metadata, progress, a second sender taking over and a format it refuses.
- `BinaryPlistTest` reads files Python's `plistlib` wrote back to their values, writes those values to the same bytes,
  and refuses malformed files. `src/test/resources/bplist/make-bplist-fixtures.py` makes the files.
- `HapPairingTest` checks SRP-6a against RFC 5054's test vectors and against srptools (the SRP pyatv pairs with),
  HKDF against RFC 5869 and pyatv, ChaCha20-Poly1305 against RFC 8439, the frames against pyatv's HAP session, and
  transient pair-setup M1 to M4, including the wrong PIN. `src/test/resources/hap/make-hap-vectors.py` makes the
  vectors.
- `AirPlay2GroundworkTest` pairs with the receiver over loopback, reads `/info` on the encrypted channel, and checks
  that with the switch off nothing of it answers.
- `PyatvInteropTest` streams a WAV from pyatv 0.18.0, an AirPlay sender we didn't write, and checks
  every sample, and that the receiver reads pyatv's `DACP-ID` and `Active-Remote`. Then pyatv pairs with the
  receiver the way it pairs with an Apple TV (transient pair-setup, PIN 3939), checks the receiver's M4 proof, and
  reads `/info` over the encrypted channel; with the wrong PIN the receiver refuses it. It skips unless
  `RAOP_ATVREMOTE` points at pyatv's `atvremote`; CI installs it from `test-requirements.txt`.
- `DacpRemoteTest` sends each DACP command to a fake remote that answers as iOS does, and checks a refusal, a
  closed port, a remote that never answers and one that trickles its answer, a link-local IPv6 sender, and which
  resolved addresses count as the sender's.
