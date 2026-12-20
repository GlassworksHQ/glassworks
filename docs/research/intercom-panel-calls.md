---
topic: android
evidence: verified
---

# Intercom: can panels call each other with no SIP server, and know who's calling?

**Status (2026-12-14): working.** Pinned and tested against baresip 4.14.0's source: the custom-header and
fingerprint mechanics, the two patches that close the gaps, and host tests where two agents carry headers both ways,
read the other's SDP, and sign over a Call-ID that only exists from `call_connect()` on. On real hardware an S1 and a
Pixel Tablet find each other and call both ways, encrypted, across subnets (through Home Assistant, or pairing alone)
and on one subnet (DNS-SD or Home Assistant). The runs found five bugs, all fixed (items 8 and 9).

Devices: Aqara S1 Plus (Android 10) and Pixel Tablet (Android 17), on signed test builds. Tools: baresip 4.14.0 and
re 4.14.0 (the shard's pinned sources), GCC 13.3 and OpenSSL 3.0.13 on METIS's WSL Ubuntu 24.04 for the host tests.

## Question

The intercom shard (#940) called door stations and other phones through a SIP server. #2289 asks for calls between
Glassworks panels out of the box, for 1.2: no server, nothing installed in Home Assistant. That needs four things
baresip doesn't give as-is:

- panels find each other, on one network and across networks;
- a panel rings only for a panel it trusts, on a local address;
- each call proves both ends: the caller is who it says, and so is whoever answered;
- the audio is encrypted, with keys bound to those proofs.

## How we got here

With no server, nothing vouches for a caller: anything on the LAN can send an INVITE to port 5060. The plan gives
each panel a P-256 key in the Android Keystore, publishes its fingerprint, and signs each call. A signature over the
INVITE alone isn't enough, because an attacker on the path could answer in the callee's place. So both ends sign
`(signer id, other id, Call-ID, timestamp, own DTLS fingerprint)`: the INVITE carries the caller's statement and the
200 OK the callee's. Binding the DTLS fingerprint means the SRTP keys come from the panel that signed. baresip then
refuses a DTLS handshake whose certificate doesn't match the SDP fingerprint.

That left the question of what baresip lets a client do with custom headers and SDP, answered from source.

Home Assistant is the trust anchor: each panel publishes a diagnostic text sensor (`intercom-peer/v1 <id> <name>
<addresses> <port> <fingerprint>`), and the others read only entities that belong to ESPHome devices
(`config/entity_registry/list_for_display`, platform `esphome`). That rules out an MQTT or template sensor posing as a
panel. DNS-SD (`_glassworks-intercom._udp`) covers a network with no Home Assistant reachable. Manual pairing with a
numeric comparison (commit, then reveal) covers networks where neither works.

## What we tried

1. **Custom headers on an outgoing INVITE** (2026-12-13, read; partly wrong, see item 8). `ua_call_alloc()`, then
   `call_set_custom_hdrs()`, then `call_connect()` is a public two-step path (`ua_connect()` does both in one go). The
   reading was that the call's Call-ID exists after the alloc; it doesn't (item 8). dtls_srtp has already set the
   session-level `a=fingerprint`
   (`modules/dtls_srtp/dtls_srtp.c:192`). There's no getter for a session-level local attribute, so the bridge
   `sdp_encode()`s the local session and reads the fingerprint line. The proof then covers the real Call-ID.

2. **Headers on an incoming INVITE** (2026-12-13, read). `ua_add_xhdr_filter(ua, "X-Glassworks-Id")` makes
   `src/ua.c:815–839` copy that header into the call, and `call_get_custom_hdrs()` reads it at
   `BEVENT_CALL_INCOMING`. `call_msg_src()` gives the source address for the local-address check.

3. **Headers on the 200 OK** (2026-12-13, read, dead end without a patch). `sipsess_estab_handler(const struct
   sip_msg *msg, …)` does `(void)msg` (`src/call.c:2092`): response headers never reach the call, and
   `BEVENT_CALL_ESTABLISHED` carries no message. `call_answer()` sends no custom headers either. The alternative
   without a patch (a signed SIP INFO or MESSAGE after answering, with the call held silent) is two messages, a gap,
   and more state. The maintainer chose a pinned patch (2026-12-13).

4. **The remote SDP** (2026-12-13, read). The proof must cover the other end's fingerprint as the SDP gave it, and
   baresip has no public getter for a call's SDP session, so there's nothing to call `sdp_session_rattr()` on.

5. **DTLS fingerprint enforcement** (2026-12-13, read). In `modules/dtls_srtp/dtls_srtp.c:233`, a remote certificate
   that doesn't match the SDP `a=fingerprint` calls the session's error handler: `call.c`'s `menc_error_handler`,
   then `call_stream_stop()` and `CLOSED "mediaenc failed"`. The call ends with no SRTP keys installed. Two things
   are on the shard: a peer with no fingerprint is refused (the proof needs the fingerprint it signed), and audio
   waits for `BEVENT_CALL_MENC` ("DTLS-SRTP complete"). baresip with `mediaenc=dtls_srtp` already starts audio only
   on that event, and the bridge passes the event on as `Secure`.

6. **Two patches** (2026-12-13, verified: they apply, build and work). In `shards/intercom/native/patches/`, each with
   its SHA-256 pinned in `build.sh` and applied in order with `patch -F0` (no fuzz) after the tarball's own hash
   check:

   | Patch | sha256 | What it changes |
   |---|---|---|
   | `0001-custom-headers-both-ways-on-a-dialog.patch` | `895da671bdf50e26c09389a7b87d8e9cbd6e5624e54180c5a38a3360d91505ca` | `call_answer()` sends the call's custom headers on the 2xx; `sipsess_estab_handler()` copies the account's filtered X-headers from the 2xx into an outgoing call (a new `ua_xhdr_filter_apply()`, the INVITE path's copy); `call_set_custom_hdrs()` is declared public |
   | `0002-call-sdp-getter.patch` | `41054ca648adb246775d5b02dc0a2758bafe82a4b365f90fa080b2099dec52c2` | `struct sdp_session *call_sdp(const struct call *call)` |

   Both are small, keep baresip's behaviour for calls that set no headers, and are candidates to offer upstream.
   That's the maintainer's call, and nothing has been opened there.

   `shards/intercom/native/test/run.sh` builds re and the patched baresip for the build host (static, modules
   `g711`, `ausine` and `aufile`, the system OpenSSL) and runs `patches_test.c`: two agents on 127.0.0.1 in one
   baresip. A calls B with the header `from-a`. B checks it on the INVITE, sets `from-b` with
   `call_set_custom_hdrs()` and an SDP attribute `x-glassworks-test`, and answers. A, on `ESTABLISHED`, reads
   `from-b` with `call_get_custom_hdrs()` and the attribute with `sdp_session_rattr(call_sdp(call), …)`. It fails if
   either patch is missing: without 0001 there's no `from-b` (or no `call_set_custom_hdrs` to link), and without
   0002 there's no `call_sdp` to link. CI runs it in the intercom job on every run.
   ```
   $ shards/intercom/native/test/run.sh
   …
   call: answering call on line 1 from sip:a@127.0.0.1 with 200
   a@127.0.0.1: Call established: sip:b@127.0.0.1:15060
   OK: the 200 OK's X-Glassworks-Id reached call_get_custom_hdrs(), and call_sdp() reads the answer's session
   ```
   On METIS the host had no C++ compiler and no OpenSSL headers. re's configure needs C++ for an atomics check, and
   re won't build without a crypto backend (`#error missing HMAC-SHA1 backend`). So they came from Ubuntu's own
   packages (`apt-get download`, unpacked into the home directory) and reached the script through `CXX`,
   `CMAKE_ARGS`, `CFLAGS` and `LDFLAGS`. CI's runner has both installed.

   Two dead ends on the way, both in the test, not the patches. baresip leaves loopback out of its local
   addresses (`ua: no laddr for 127.0.0.1`, `ua_connect` → 22), so the test adds 127.0.0.1 with
   `net_add_address()`. With `call_accept no`, nothing accepted B's INVITE (`no call within 10 s`), as item 14 of the
   [baresip note](sip-intercom-baresip.md) found for the shard, so the test sets `call_accept yes` like the shard
   does.

7. **One panel on the S1** (2026-12-13, verified). Aqara S1 Plus, Android 10, Glassworks 1.1.4 with the radio as a
   Thread router. A signed test build of this branch went over it as 1.1.4 (`test-build.yml`'s version input; the
   branch-name form is refused by the signing environment), and the shard was installed through Manage. Its
   `minApp` was set to 1.1.4 for this run only, never committed.
   - **DNS-SD:** NsdService registered `_glassworks-intercom._udp` on port 5060 with the TXT record, and the panel's
     own browse found and resolved it. The shard leaves its own id out of the list.
   - **Home Assistant:** a new entity, *Aqara S1 Plus Intercom peer*, platform `esphome`, `entity_category:
     diagnostic`, enabled, with the value `intercom-peer/v1 <id> Aqara%20S1%20Plus <one IPv4> 5060 <fingerprint>`.
     The panel has no global IPv6, so it published only its IPv4 address.
   - **Settings › Intercom:** "This panel: Aqara S1 Plus · <address>:5060", "No other panels found yet…", Add a
     panel, then "With a door station or phone system" with "Ready for calls with other panels. No door station or
     phone system set up."
   - **Add a panel**, typed on Manage:
     - `not-an-address` → the card "That isn't a local network address."
     - an RFC 1918 address with nothing behind it → the card "Pairing ran out of time. Try again." 120 s later, gone
       after 6 s.

     Both cards stayed hidden while the panel's own settings were open: shard cards sit below them. That's why the
     settings now repeat where a pairing stands, with Confirm and Decline there when this panel is asked.
   - **Stop time:** not measurable here. Turning the shard off, and Restart app (on the panel and from Manage), both
     end the process. `KioskService.onDestroy` never runs, so `IntercomShard.stop()` doesn't either, and
     `am stopservice` is refused to the shell. The 5 s wait stays until a path that stops the service in-process can be
     timed.

8. **Two panels, across subnets: discovery, then two bugs** (2026-12-14, verified). The S1 on the IoT network and a
   Pixel Tablet (Android 17) on the main network, both on signed test builds as 1.1.4. adb ran over Wireless debugging,
   on an adb server of our own with no USB and no mDNS; the pairing and connect ports came from a one-off zeroconf query.
   - **Discovery through Home Assistant alone works across subnets.** Each panel's *Intercom peer* entity showed in Home
     Assistant: the tablet's carried its IPv4 address and one non-link-local IPv6, as `PeerRecord.publishable` allows.
     Each panel's Intercom settings listed the other within a minute. DNS-SD doesn't cross subnets, and didn't.
   - **Bug: no call started, either way.** Home Assistant's `call` with the other panel's name failed with "Couldn't place
     the call (error 2)". A host program doing what the bridge's first step did (`ua_call_alloc` on a `dtls_srtp`
     account, then reading the SDP) showed why:
     ```
     ua_call_alloc 0 call=0x…
     call_id (null)
     a=fingerprint:SHA-256 16:DE:…
     ```
     baresip makes the Call-ID in `call_connect()` (`src/call.c:1062`), not at allocation, so item 1's reading was wrong
     there. `call_connect()` raises OUTGOING on the same thread with the Call-ID set, then sends the INVITE. The bridge now
     asks Kotlin for the proof at OUTGOING (`sign_connecting`), so the proof still covers the Call-ID, with no new patch.
     `native/test/outgoing_test.c` holds that order: `OUTGOING, call_id=set` … `INCOMING header matches the Call-ID: OK`.
   - **Bug: the S1 went deaf once.** Right after an update restart, baresip's transport reset failed:
     ```
     W Glassworks.Intercom: ua: SIP Transport failed: Address already in use [98]
     ```
     Nothing listened on UDP 5060 after that (`/proc/net/udp` had no `:13C4`), and nothing would have recovered it until
     the next network change. Its addresses then matched what baresip held, so the bridge saw nothing to rebind. The next
     restart bound normally. The bridge now redoes a reset that failed, and the shard tries again 1, 2, 4… up to 60 s
     apart. A success resets the delay, and a stop drops a try still waiting.
   - On the tablet, Glassworks had never been allowed to draw over other apps (`appops` `SYSTEM_ALERT_WINDOW: default`),
     so Manage couldn't show it an install code (503, "The panel can't show a code right now"). It was allowed for the
     installs and goes back to `default` at the restore.

9. **Two panels, calls** (2026-12-14, verified). The same S1 and tablet, shard 0.1.3 to 0.1.5 (the fixes in items 8
   and below). States are Home Assistant's `call` sensors; "encrypted" is the shard's `call media encrypted` (DTLS-SRTP
   up) in each panel's log.

   | Networks | Found through | Placed by | Answered by | Result |
   |---|---|---|---|---|
   | S1 on IoT, tablet on main | Home Assistant | HA's `call`, target `Pixel Tablet` | HA's `answer` | `in_call` on both, encrypted on both |
   | S1 on IoT, tablet on main | Home Assistant | HA's `call`, target `Aqara S1 Plus` | a tap on the S1 | `in_call` on both, encrypted |
   | S1 on IoT, tablet on main | pairing by hand only (both peer entities disabled in HA) | Call in the S1's Settings | a tap on the tablet | `in_call`, encrypted on both |
   | S1 on IoT, tablet on main | pairing; the tablet's shard off | Call in the S1's Settings | nothing listening | "Couldn't reach Pixel Tablet…" after 36 s |
   | both on IoT | DNS-SD only (peer entities disabled) | Call in the S1's Settings | a tap on the tablet | `in_call`, encrypted on both |
   | both on IoT | DNS-SD only | HA's `call` on the tablet, target `Aqara S1 Plus` | a tap on the S1 | `in_call`, encrypted |
   | both on IoT | Home Assistant and DNS-SD | Call in the S1's Settings | a tap on the tablet | `in_call`, encrypted on both |

   - **Pairing by hand across subnets:** the S1 added the tablet by its address; both showed the same code, Confirm was
     tapped on the tablet, and both logged `paired with`. Remove on the S1 logged `removed a paired panel`.
   - **A call placed from open Settings** closed them (the urgent-card fix in Core) and showed the calling card.
   - **Strangers:** two INVITEs sent from the build host to the S1's panel agent, one with no proof and one signed by a
     key it doesn't know: `180 Ringing -> 403 Forbidden` both times (the 180 is baresip's own, before the shard decides),
     logged `refused … (no_header)` and `(unknown_panel)`. No ring event in Home Assistant, last caller unchanged.
   - **Found and fixed on the way:**
     - *A call to a panel found by DNS-SD timed out.* Both panels' records resolved to an IPv4 and an IPv6
       link-local address, and Android's resolve hands over one; the S1 got the link-local one, which can't be called
       without its interface. Records now name their callable addresses in TXT (`a=`), and a link-local IPv6 is never
       called.
     - *A declined call* said "Couldn't call Pixel Tablet: 486 Busy Here"; it now says the panel is busy or didn't
       take the call.
     - *A removed pairing* left "Paired with…" in Settings.
     - *TXT and record limits:* a 64-emoji name was 256 bytes, over a TXT string's 255. Names are now cut in bytes, and
       never mid-character.
     - *An IPv6-only LAN's global addresses* weren't counted as local. They are now, on this panel's own /64s.
   - **The transport retry (item 8)** fired on the S1 after an update restart ("again in 1s") and bound 5060 on the next
     try.
   - **Restored:** both on their release 1.1.4 APKs (installed APKs byte-identical to the releases and to what was there
     before), the shard removed (no intercom entities left in Home Assistant), the S1's radio mode as it was, and the
     tablet on the network it started on, with Glassworks' overlay app-op back to `default`. The tablet's pairing with
     the test adb server was forgotten on the tablet, and that server was stopped.

## Result

| Question | Answer | Confidence |
|---|---|---|
| Custom header on the INVITE, read by the callee | Yes, stock baresip | read |
| Custom header on the 200 OK, read by the caller | Yes, with patch 0001 | verified (host test) |
| The other end's SDP fingerprint, per call | Yes, with patch 0002 | verified (host test) |
| A DTLS certificate that doesn't match the SDP fingerprint | The call closes, no keys | read |
| Panels find each other, accept known ones, refuse strangers, pair by hand | Yes, in the shard's JVM tests | verified (tests) |
| Panels find each other across subnets through Home Assistant | Yes, S1 (IoT network) and tablet (main network) | verified |
| Calls between panels, across subnets (via Home Assistant, via pairing alone) and on one subnet (via DNS-SD, via Home Assistant), both ways, encrypted | Yes | verified (item 9) |
| A stranger's call to a panel | Refused, 403, no ring | verified (item 9) |

## How to reproduce

1. The host test, on a Linux build host with a C and C++ compiler, CMake, Ninja, and OpenSSL and zlib headers. It
   writes only under `~/.cache/glassworks-intercom/host-test` (`rm -rf` it to undo):
   ```
   $ shards/intercom/native/test/run.sh
   ```
2. The Android libraries with the patches: `native/build.sh` as in
   [the baresip note](sip-intercom-baresip.md#how-to-reproduce), step 1.

## Open questions

- How long the shard takes to stop on an S1 (baresip's loop and the DNS-SD unregister).
- Whether the two patches are welcome upstream.
