---
topic: android
evidence: verified
---

# Why did a Dahua door call have sound and no picture?

**Status (2026-12-27): working.** A Dahua villa station sent fragmented H.264 slices after offering
H.264 without format parameters. The original receiver dropped every slice. The receive-side fix
passed the loopback test and displayed video on the indoor panel.

Devices were a DHI-VTO2211G-P on 4.500.0000000.8.R and a VTH5341G-W running Glassworks 1.2.0 on Android
8.1. Tools included Android platform tools, tcpdump 4.9.0, NDK r27c, baresip and re 4.14.0.

## Question

The door button rang the panel and answering started audio. Did the station offer video, send video,
and get a picture all the way to Android's display?

## What we tried

1. **Check the endpoints** (2026-12-27, verified). The station's web interface showed H.264 Baseline
   for both streams (1280 × 720 and 800 × 480 at 25 fps). A previous SIP server address was still in its
   settings. Checking that address alone led nowhere. The station itself answered SIP on UDP 5060, and
   the panel registered directly with the indoor account the button already called.
2. **Answer a test call** (2026-12-27, verified). The panel's ESPHome Call sensor went from `ringing` to
   `in_call` and back to `idle`. With a log line at the first TextureView update, there was audio but no
   update. Android's generic codec diagnostics didn't identify the cause.

   ```text
   $ adb logcat -d -s Glassworks.Intercom:I
   call stream at 5 of 5 (was 4)
   playback gain [redacted] on decoded audio
   call stream back at 4
   ```

3. **Compare the offer and answer to the RTP headers** (2026-12-27, verified). On the test panel, for a
   single call, filter SIP to the two endpoints and the INVITE and answer. Keep only the media lines and
   codec parameters. Separately count the RTP payload types, marker bits and H.264 unit types from the
   first 56 bytes of Ethernet frames. No packet file, credentials, audio or camera pictures needed.

   ```text
   Offer   m=video [port] RTP/AVP 96
           a=rtpmap:96 H264/90000
           a=sendrecv
   Answer  m=video [port] RTP/AVP 96
           a=rtpmap:96 H264/90000
           a=fmtp:96 packetization-mode=0;profile-level-id=42e01f;...
           a=recvonly
   Payload 96, 3429 packets, 224 markers
   2642 FU-A (type 1), 772 FU-A (type 5), 5 SPS, 5 PPS, 5 SEI
   ```

   [RFC 6184 §8.1](https://www.rfc-editor.org/rfc/rfc6184#section-8.1) defaults an omitted
   packetization mode to 0. The station sent the parameter sets as single units but fragmented both
   keyframes and delta frames. The original unpacker rejected type 28 in mode 0, so no frame could
   reach the decoder.
4. **Reproduce on loopback** (2026-12-27, verified). Offer only `H264/90000`, without `fmtp`, then send
   separate SPS and PPS packets followed by FU-A fragments of a generated 720p keyframe. The old
   receiver timed out. With the change, the byte sink gets the same picture that went in. Explicit
   mode 0 still refuses fragments. A missing fragment still discards the damaged picture.

   ```text
   $ shards/intercom/native/test/run.sh
   OK mode no-fmtp, recvonly, 720p, 8697-byte IDR
   ```

   The command above is the Linux entry point. On macOS we used the same tests with the system resolver
   and CoreFoundation and SystemConfiguration linked. The original 19,009-byte test slice exceeded this
   host's 9,216-byte UDP send limit in the existing mode 0 case. Using FFmpeg CRF 40 locally kept the
   test slice above 8 KiB and below that limit. The new fragmented case also passed in isolation
   with the original 19,009-byte slice. The machine's network settings stayed unchanged.

5. **Repeat on hardware** (2026-12-27, verified). We used a separately signed local build, keeping the
   official shard installed and off. The two test packages differed only in the native bridge for
   each ABI, manifest and signature. The VTO called the same indoor account. A tap on the call card
   before answering sent exactly one `press` to the new ESPHome event entity and left the call ringing.
   Home Assistant subscribed to the event with `event.received` for the dry run. The release was
   disconnected from the event throughout the test. The door control’s last-press time did not change.

   After answering, Android updated the remote video surface. We counted only the first update per
   surface and checked the call returned to idle after hanging up.

   ```text
   $ adb logcat -d -s Glassworks.Intercom:I | grep -F 'First video frame displayed'
   I/Glassworks.Intercom: First video frame displayed
   ```

## Result

The [receiver](../../shards/intercom/native/jni/avc.c) accepts FU-A for a bare H.264 offer. This leaves
the SDP answer and the outgoing packetizer unchanged. An explicit mode 0 or an offer with other
format parameters still follows the negotiated mode. Aggregated packets still require mode 1.
The [call card](../../shards/intercom/src/main/kotlin/dev/glassworks/shard/intercom/CallPicture.kt)
reports the first remote frame without reading or storing its pixels.

## How to reproduce

Run the [native loopback suite](../../shards/intercom/native/test/run.sh) on a Linux build host. It uses
local sockets, synthetic video and temporary build files. For an on-panel check, use a test account
on the station, register [Intercom](../../shards/intercom/README.md), ring it and answer. Check for
`First video frame displayed` under `Glassworks.Intercom`. End the call and restore any previous SIP
account. No firmware changes or door releases are needed.

## Open questions

Other door station firmware may advertise explicit mode 0 while sending fragments. We have no
evidence for relaxing that case.
