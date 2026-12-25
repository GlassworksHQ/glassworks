---
topic: android
evidence: verified
---

# SIP intercom: does baresip build for the panel's ABIs with permissive licences only, and does it call?

**Status (2026-12-14).** Audio and incoming H.264 video work on the Aqara S1 Plus.
`shards/intercom/native/build.sh` builds baresip
4.14.0 and re (libre) 4.14.0 with OpenSSL 3.5.10 and Opus 1.5.2 for armeabi-v7a, arm64-v8a and x86_64, from
downloads pinned by sha256, with nothing GPL or LGPL in them, and two builds from different directories give
byte-identical libraries. One build at API 26 serves every panel: AAudio's API 28 calls are linked weak, so the
library loads on Android 8 and uses OpenSL ES there. On emulators it registered to Asterisk and called a second
baresip both ways, Opus and G.711, with 0 packets lost: through AAudio on API 34 (x86_64, and arm64-v8a under
translation) and through OpenSL ES on API 26 (x86_64; playing only, since the shell can't record on Android 8).
The [video measurements](#video-h264-from-a-door-station-without-ffmpeg) cover the 32-bit build on hardware.
The spike also found that baresip has to be told when the panel's network changes.

Device: Android Emulator, API 34 and API 26 `google_apis` x86_64 images (API 34 with ARM64 translation), headless.
Build host: METIS's
WSL Ubuntu 24.04. Tools: NDK r27c (27.2.12479018), CMake 3.28, Ninja, Asterisk 20.6.0 and baresip 1.0.0 from
Ubuntu's archive as the far end.

## Question

The first shard on the [shards plan](../design/shards/README.md#the-first-shards) is a SIP intercom on baresip. Before
writing it we need to know, for #940 step 7:

- whether baresip, re and a TLS library build reproducibly with the NDK for both of the panel's ABIs, using only
  components whose licences we can ship (no GPL, hard rule 3; no LGPL without a maintainer's say);
- how big the native libraries are (a shard is its own `.gwp`, so this is measured, not optimised);
- whether the build actually registers and calls, with audio frames flowing;
- how a door station's video would reach the screen without FFmpeg;
- what the shard needs from Core's microphone claim, step 5.

## How we got here

baresip is a SIP user agent as a library: re does SIP, SDP, RTP, STUN/ICE and TLS; baresip adds calls, accounts,
codecs and audio and video devices as modules. Most of its modules wrap a third-party library, and that's where the
licences go wrong: `g722` needs spandsp (LGPL-2.1), `avcodec` is FFmpeg, `gst` is GStreamer (LGPL), `sndfile` is
libsndfile (LGPL). So the build names every module it compiles instead of taking baresip's default list, which
auto-detects whatever libraries the host has. What's left links nothing outside the four sources and Android's own
system libraries.

Three choices shaped the script:

- **TLS: OpenSSL 3.5 (LTS, Apache-2.0), static, inside `libre.so`.** re's TLS and DTLS code is written for OpenSSL
  (or LibreSSL); its `USE_MBEDTLS` option only swaps the hashes and HMAC (read, `cmake/re-config.cmake` and
  `src/sha/wrap.c`). Linking OpenSSL statically into libre avoids shipping `libssl.so.3`/`libcrypto.so.3`, whose
  versioned names Android's packaging doesn't handle.
- **Modules compiled in, one `libbaresip.so`.** baresip's `STATIC=ON` compiles the modules into its library instead
  of loading `.so` modules by path, which an APK can't do cleanly. baresip's own build then only makes a static
  archive and the CLI, so `shards/intercom/native/CMakeLists.txt` links the whole archive and the module objects
  into one shared `libbaresip.so`, the form the shard's JNI side would load next to `libre.so`.
- **The emulator does the calling.** API 34's x86_64 image runs arm64-v8a binaries through Google's ARM translation
  (`ro.dalvik.vm.native.bridge=libndk_translation.so`, `abilist64=x86_64,arm64-v8a`), so the arm64 build runs there
  as well as an x86_64 build. Its 32-bit ABI list is empty, so armeabi-v7a can't run on it.

## What we tried

1. **Toolchain and sources** (2026-12-12, verified). METIS had no NDK, CMake or Ninja:
   ```
   $ sudo apt-get install -y make cmake ninja-build pkg-config asterisk baresip-core
   $ sdkmanager --install "ndk;27.2.12479018" "system-images;android-34;google_apis;x86_64" "platforms;android-34"
   ```
   The four source archives and their hashes, each checked against the project's own published sum where there is
   one (OpenSSL's `.sha256`, Xiph's `SHA256SUMS`):

   | Component | Version | Archive | sha256 |
   |---|---|---|---|
   | re (libre) | 4.14.0, tag commit `7e18b65d09696a1b0418888d82be2e44e2917af6` | `github.com/baresip/re/archive/refs/tags/v4.14.0.tar.gz` | `72b42ce3c9be7fa4ce785ffefea4e9bb5903094eb6eb786c87ee2d102603ede2` |
   | baresip | 4.14.0, tag commit `96a5de241db5f6a57fab30e8b73f9f54bdf9be53` | `github.com/baresip/baresip/archive/refs/tags/v4.14.0.tar.gz` | `1aa4d65fdd86eb9e58a710b919884d26a89e5bc6e765a6115f547ab9379451de` |
   | OpenSSL | 3.5.10 (LTS) | `github.com/openssl/openssl/releases/download/openssl-3.5.10/openssl-3.5.10.tar.gz` | `809c73022dfbda5dc7c6c6908cb838d59cbbace61c02f4e6b5cbf0b3c456ca03` |
   | Opus | 1.5.2 | `downloads.xiph.org/releases/opus/opus-1.5.2.tar.gz` | `65c1d2f78b9f2fb20082c38cbe47c951ad5839345876e46941612ee87f9a7ce1` |

   The script downloads into `~/.cache/glassworks-intercom` and refuses an archive whose hash doesn't match. Nothing
   is vendored into the repo.

2. **The first build: baresip couldn't find re** (2026-12-12, verified, dead end). OpenSSL, Opus and re built, then
   baresip's configure failed:
   ```
   CMake Error at /usr/share/cmake-3.28/Modules/FindPackageHandleStandardArgs.cmake:230 (message):
     Could NOT find RE (missing: RE_INCLUDE_DIR)
   ```
   baresip's `FindRE.cmake` looks in `/usr/local/include/re` and `/usr/include/re`, which the NDK toolchain re-roots
   into its sysroot. The script now passes `RE_INCLUDE_DIR`, `RE_LIBRARY`, `OPUS_INCLUDE_DIR` and `OPUS_LIBRARY`
   outright. Configure then detected all 22 requested modules (`MODULES_DETECTED=account;contact;menu;…`).

3. **AAudio needs API 28** (2026-12-12, verified; dead end, then weak linking). At API 26 the `aaudio` module
   doesn't compile:
   ```
   modules/aaudio/player.c:199:2: error: 'AAudioStreamBuilder_setUsage' is unavailable: introduced in Android 28
   modules/aaudio/recorder.c:229:2: error: 'AAudioStreamBuilder_setInputPreset' is unavailable: introduced in Android 28
   ```
   (and `setSessionId`/`getSessionId`, 17 errors in all), and it calls them without a runtime check. The first
   version of the script left `aaudio` out below API 28. The maintainer's call (2026-12-13) was one build at API 26
   that uses AAudio where it exists, since generic Android and Shelly panels and Android 8 tablets start at API 26:
   minSdk 28 would drop them and two variants would double the packaging. So the script compiles with
   `-D__ANDROID_UNAVAILABLE_SYMBOLS_ARE_WEAK__`, which makes the NDK declare APIs newer than the target weak instead
   of unavailable. The module then compiles at API 26 with no patch, and its six API 28 calls are weak references
   (the rest of AAudio is API 26):
   ```
   $ llvm-nm -D api26/armeabi-v7a/libbaresip.so | grep ' w AAudio'
            w AAudioStreamBuilder_setInputPreset
            w AAudioStreamBuilder_setSessionId
            w AAudioStreamBuilder_setUsage
            w AAudioStream_getInputPreset
            w AAudioStream_getSessionId
            w AAudioStream_getUsage
   ```
   A weak reference that isn't there is a null pointer, so on API 26–27 the shard's config must load `opensles` and
   not `aaudio`; on 28 and up it loads `aaudio`. Item 13 tests both on one build.

4. **One shared library** (2026-12-12, verified). baresip's `STATIC=ON` build made `libbaresip.a` and the CLI, no
   `.so`. `CMakeLists.txt` here adds `baresip` as a subdirectory and links `$<LINK_LIBRARY:WHOLE_ARCHIVE,baresip>`
   into `libbaresip.so` (`NEEDED`: `libre.so`, `libz.so`, `libm.so`, `libdl.so`, `libaaudio.so`, `libOpenSLES.so`,
   `libc.so`; all but libre are Android system libraries).

5. **Build paths in the binaries** (2026-12-13, verified). `strings` found the builder's home directory in the
   libraries, 40 times in `libre.so` and 75 in `libbaresip.so`, from `__FILE__` in re's and Opus's assert messages:
   ```
   ~/.cache/glassworks-intercom/src/re-4.14.0/src/sip/ctrans.c
   ~/.cache/glassworks-intercom/src/opus-1.5.2/silk/decode_pulses.c
   ```
   That leaks a user name and makes the output depend on where it was built. re, Opus and baresip now compile with
   `-ffile-prefix-map=<cache>=/glassworks-intercom`, and baresip gets a fixed install prefix (it only names module and
   share directories a static build doesn't read). OpenSSL compiles in its own tree with relative paths, so it needs
   no map, but it compiles its prefix (`ENGINESDIR`, `MODULESDIR`) and its compiler flags in as strings, so a first
   try that passed it the map only moved the path into its "compiler:" line. It's configured with fixed `--prefix`
   and `--openssldir` paths under `/glassworks-intercom` (not read on Android), and its headers and archives are
   copied into the build prefix by hand. After that, `strings` finds no `/home/` or `/tmp/` path in either library.

6. **Reproducibility** (2026-12-13, verified). The build, run twice from two directories (`~/.cache/glassworks-intercom` and
   `/tmp/gwi-repro`), compared with `sha256sum`:
   ```
   $ OUT=~/sip/out API=26 build.sh armeabi-v7a arm64-v8a x86_64
   $ OUT=~/sip/out2 CACHE=/tmp/gwi-repro API=26 build.sh armeabi-v7a arm64-v8a
   $ diff <(grep -v x86_64 hashes-a.txt) hashes-b.txt && echo REPRODUCIBLE
   REPRODUCIBLE
   ```
   It took two fixes. `libbaresip.so` matched once the paths were gone; `libre.so` didn't, because OpenSSL compiles
   its build time in:
   ```
   < built on: Sun Dec 13 08:49:03 2026 UTC
   > built on: Sun Dec 13 08:52:19 2026 UTC
   ```
   The script exports `SOURCE_DATE_EPOCH=0` (unless it's set already), which OpenSSL turns into "built on:
   reproducible build, date unspecified". It held at API 28 and again at API 26 with weak linking. The API 26
   hashes, the same from both directories:
   ```
   a29f67941d06202271e627478068b2f82e84c43d6af7173aa0bdb8e504879f1e  armeabi-v7a/libre.so
   6d351db2f87dde44fc6779edad8dec7e457e25771f5bd1bf669d6e783f178a22  armeabi-v7a/libbaresip.so
   1210422c0fbc39d3ebd62e1e599b0554bc1d7a853aade1ca818c24eec484bcb3  arm64-v8a/libre.so
   49323f442ce81ff03b7b287cac80182c1350819c7ea431070a75c3c5d4054ff4  arm64-v8a/libbaresip.so
   ```
   Same host both times: another host should match with the same NDK (the script warns on any other), but that
   isn't tested.

7. **Sizes** (2026-12-13, verified). Stripped (`llvm-strip --strip-unneeded`), in bytes:

   | ABI | API | `libre.so` (with OpenSSL) | `libbaresip.so` (22 modules, Opus) | Both |
   |---|---|---|---|---|
   | armeabi-v7a (S1) | 26, weak AAudio | 4,901,724 | 655,412 | **5,557,136** (5.3 MiB) |
   | arm64-v8a | 26, weak AAudio | 7,088,184 | 925,896 | **8,014,080** (7.6 MiB) |
   | x86_64 (emulator only) | 26, weak AAudio | 7,513,864 | 1,022,960 | 8,536,824 |
   | armeabi-v7a | 28 | 4,901,724 | 655,452 | 5,557,176 |
   | arm64-v8a | 28 | 7,088,184 | 925,984 | 8,014,168 |
   | armeabi-v7a | 26, no AAudio (first version) | 4,901,724 | 647,032 | 5,548,756 |

   A `.gwp` with both panel ABIs would carry about 13.6 MB of native code before compression.

   `libre.so` is the same size at every API level; AAudio adds about 8 KB (armeabi-v7a) to 14 KB (arm64-v8a) to
   `libbaresip.so`, and weak linking costs nothing measurable. Most of `libre.so` is
   probably OpenSSL (untested: no size breakdown was made); re's shared library exports its symbols by default, so
   whatever of libcrypto and libssl the linker pulls in stays. Not optimised, as asked. The levers, untested: `-Wl,--exclude-libs,ALL` and `--gc-sections` on
   libre, and OpenSSL `no-*` options for ciphers SIP and SRTP don't use. The CLI (`baresip`, about 0.55–0.9 MB) is a
   test tool and wouldn't ship.

8. **Asterisk as the registrar** (2026-12-12, verified, two dead ends). Docker on METIS doesn't answer, so Asterisk
   ran natively in WSL from its own config directory (`asterisk -C ~/sip/ast/asterisk.conf`, the packaged service
   stopped and disabled). Two test extensions, `panel` and `door`, with throwaway passwords. The whole config
   directory, `<dir>` standing for wherever it lives:
   ```
   ; asterisk.conf
   [directories]
   astetcdir => <dir>
   astmoddir => /usr/lib/x86_64-linux-gnu/asterisk/modules
   astvarlibdir => <dir>/var
   astdbdir => <dir>/var
   astkeydir => <dir>/var
   astdatadir => /usr/share/asterisk
   astagidir => /usr/share/asterisk/agi-bin
   astspooldir => <dir>/spool
   astrundir => <dir>/run
   astlogdir => <dir>/log
   [options]

   ; modules.conf
   [modules]
   autoload=yes
   noload => chan_dahdi.so
   noload => chan_iax2.so
   noload => res_hep.so
   noload => chan_mobile.so

   ; logger.conf
   [logfiles]
   console => notice,warning,error,verbose
   messages.log => notice,warning,error,verbose

   ; rtp.conf
   [general]
   rtpstart=10000
   rtpend=10100

   ; pjsip.conf
   [transport-udp]
   type=transport
   protocol=udp
   bind=0.0.0.0:5060

   [endpoint-tpl](!)
   type=endpoint
   context=spike
   disallow=all
   allow=opus,ulaw,alaw
   direct_media=no
   rtp_symmetric=yes
   force_rport=yes
   rewrite_contact=yes

   [panel](endpoint-tpl)
   ; The emulator reaches this host as 10.0.2.2; without this Asterisk offers 127.0.0.1, the emulator's own loopback.
   media_address=10.0.2.2
   auth=panel-auth
   aors=panel
   [panel-auth]
   type=auth
   auth_type=userpass
   username=panel
   password=spike-panel
   [panel]
   type=aor
   max_contacts=1
   remove_existing=yes

   [door](endpoint-tpl)
   auth=door-auth
   aors=door
   [door-auth]
   type=auth
   auth_type=userpass
   username=door
   password=spike-door
   [door]
   type=aor
   max_contacts=1
   remove_existing=yes

   ; extensions.conf
   [spike]
   exten => panel,1,Dial(PJSIP/panel,30)
   exten => door,1,Dial(PJSIP/door,30)
   ```
   Started with `asterisk -C <dir>/asterisk.conf`, stopped with `asterisk -C <dir>/asterisk.conf -rx "core stop
   now"`. The first dead end: a
   hand-written `modules.conf` with `autoload=no` left `chan_pjsip` unloaded (`Failed to resolve dependencies for
   chan_pjsip`), so calls rang nowhere; `autoload=yes` fixed it. The second: Asterisk offered the emulator
   `c=127.0.0.1`, the address the registration came from through the emulator's NAT, so the panel sent RTP to its
   own loopback and Asterisk sent the door's RTP to the emulator's inside address (`Sent RTP P2P packet to
   10.0.2.16:19930`); both ends sent and neither received. `media_address=10.0.2.2` on the panel's endpoint fixed it.

   The far end is desktop baresip 1.0.0 (Ubuntu's `baresip-core`) as `door`, auto-answering, its microphone a
   440 Hz tone (`ausine` at 48 kHz; for G.711 an 8 kHz WAV through `aufile`, since 1.0's `ausine` only runs at
   48 kHz), driven over `ctrl_tcp`.

9. **The emulator** (2026-12-12, verified). Its own AVD (`gw_intercom_api34`), headless, its own console port
   (5720) and adb server (port 5093, `ADB_USB=0 ADB_MDNS=0`), no host audio (`QEMU_AUDIO_DRV=none`, so the microphone
   reads silence). The build and a config go to `/data/local/tmp/bs`; the panel side registers as
   `<sip:panel@10.0.2.2>;auth_pass=…;answermode=auto`, uses `aaudio` for player and source, and takes commands on the
   `cons` module's UDP console (not on 5555: adbd has it):
   ```
   panel@10.0.2.2: (prio 0) {0/UDP/v4} 200 OK (Asterisk PBX 20.6.0~dfsg+~cs6.13.40431414-2build5) [1 binding]
   ```

10. **AAudio plays mono only** (2026-12-12, verified, dead end). The first call with Opus ended as it started:
    ```
    audio_recv: Set audio decoder: opus 48000Hz 2ch
    aaudio: player: unsupported channel count (2)
    audio_recv: start_player failed (aaudio.): Operation not supported on transport endpoint [95]
    ```
    Opus's SDP name is always `opus/48000/2`, and baresip asks the player for the codec's channels. The panel config
    now sets `auplay_channels 1`, `ausrc_channels 1`, `opus_stereo no` and `opus_sprop_stereo no`. The shard has to
    ship that config.

11. **Calls both ways** (2026-12-13, verified). The x86_64 build, API 28, 26–31 s calls, the hangup's RTP summary on the panel
    side:

    | Call | Codec | Panel sent | Panel received | Lost | Errors | Jitter (rx) |
    |---|---|---|---|---|---|---|
    | Panel dials door | Opus 48 kHz mono | 1542 | 1537 | 0 | 0 | 1.5 ms |
    | Door dials panel | G.711 µ-law 8 kHz | 1297 | 1291 | 0 | 0 | 0.7 ms |

    The panel's side of the Opus call, from `-v` and the `/audio_debug` console command mid-call:
    ```
    aaudio: player: opened stream with direction 0, sharing mode 1, sample rate 48000, format 1, sessionId 217, usage 2, performance mode 10
    aaudio: recorder: opened stream with direction 1, sharing mode 1, sample rate 48000, format 1, sessionId 225, input preset 7, usage 2, performance mode 10
    audio tx pipeline:      aaudio ---> aubuf ---> auconv ---> auresamp ---> vumeter ---> opus
    audio rx pipeline:      aaudio <--- aubuf <--- auconv <--- auresamp <--- vumeter <--- opus
    panel@10.0.2.2: Call established: sip:door@10.0.2.2
    rtprecv: incoming rtp for 'audio' established, receiving from 10.0.2.2:10050
    auresamp: resample decoder 48000/1 (S16LE) --> 48000/1 (S16LE)
           aubuf: wish_sz=1920 cur_sz=1920 fill_sz=0 [overrun=0 underrun=0] (cur 20.00ms, max 160.00ms)
      member 0xc4fcf8d1: lost=0 Jitter=16.6ms RTT=1.5ms
    sip:panel@10.0.2.2: Call with sip:door@10.0.2.2 terminated (duration: 31 secs)
    audio           Transmit:     Receive:
    packets:           1542         1537
    errors:               0            0
    pkt.report:        1505         1500
    lost:                 0            0
    jitter:            16.6          1.5  (ms)
    ```
    The decoded frames are the rx pipeline's: the resampler logs its decoder line when Opus hands it the first
    decoded frame, and the player's buffer (`aubuf`, the second line) holds 20 ms of them with no overrun or
    underrun. The G.711 call is the same at 8 kHz (`PCMU 8000Hz 1ch`, `aubuf: wish_sz=320 …`). The microphone is the
    emulator's silent one, so the panel sends silence; the far end's packets carry its 440 Hz tone. Each call logged
    one `tx aubuf underrun` at its start, while AAudio's first capture buffer filled.

12. **The ARM build on the emulator** (2026-12-13, verified). The arm64-v8a CLI first wouldn't start under the emulator's ARM
    translation, with `LD_LIBRARY_PATH` relative or absolute:
    ```
    CANNOT LINK EXECUTABLE "./baresip": library "libre.so" not found: needed by main executable
    ```
    The translated linker doesn't take `LD_LIBRARY_PATH`, and CMake's `BUILD_RPATH` never reached the binary (the
    NDK toolchain drops it), so `CMakeLists.txt` passes `-rpath,$ORIGIN` to the linker for the test CLI only
    (`RUNPATH [$ORIGIN]`; the libraries' hashes didn't change). Then the same two calls:

    | Call | Codec | Panel sent | Panel received | Lost | Errors |
    |---|---|---|---|---|---|
    | Panel dials door | Opus 48 kHz mono | 1540 | 1537 | 0 | 0 |
    | Door dials panel | G.711 µ-law 8 kHz | 1288 | 1284 | 0 | 1 received |

    Translated, the Opus call's playback buffer struggled (`aubuf: … [overrun=35 underrun=13]`, against none on
    x86_64), which is what translating a real-time audio thread costs on an emulator and says nothing about a real
    ARM CPU. The S1 run is still the test that counts.

13. **One API 26 build, AAudio on 34 and OpenSL ES on 26** (2026-12-13, verified, two dead ends). The weak-linked
    API 26 build from item 3, on two fresh emulators with the same isolated adb setup.

    On **API 34** with the AAudio config, the weak calls resolve and AAudio opens as before (`input preset 7, usage
    2`):

    | ABI | Call | Codec | Panel sent | Panel received | Lost |
    |---|---|---|---|---|---|
    | x86_64 | Panel dials door | Opus | 1538 | 1534 | 0 |
    | x86_64 | Door dials panel | G.711 | 1264 | 1293 | 0 |
    | arm64-v8a (translated) | Panel dials door | Opus | 1537 | 1532 | 0 |
    | arm64-v8a (translated) | Door dials panel | G.711 | 1294 | 1290 | 0 |

    The x86_64 G.711 call logged 34 `tx aubuf underrun`s, likely the host (METIS was running another lane's
    emulator), and sent fewer packets than it got.

    On **API 26** (`google_apis` x86_64, Android 8.0) with the OpenSL ES config, the library loads, registers and
    plays. Two things went wrong first:

    - **The network changed under baresip.** Calls both ways failed with `ua: no laddr for 10.0.2.2` and
      `call_alloc: Invalid argument [22]`, though registration had worked. baresip reads its local addresses once,
      at start (`Local network addresses: radio0: 192.168.200.2`), and the emulator's Wi-Fi only got its address
      later. A test program that does what re does (bind, `connect()` a UDP socket, `getsockname()`) showed every
      destination leaving through Wi-Fi:
      ```
      dst 10.0.2.2 -> src 192.168.232.2
      ```
      So `net_laddr_for()` found no address of its own on that route. Waiting for `wlan0`'s address before starting
      fixed the test. A panel whose Wi-Fi joins or changes after the shard starts has the same problem; see Next
      steps.
    - **The shell can't record on Android 8.** The OpenSL ES recorder failed (`start_source failed (opensles.): No
      such device [19]`), and logcat says why:
      ```
      W ServiceManager: Permission failure: android.permission.RECORD_AUDIO from uid=2000 pid=3909
      E AudioFlinger: openRecord() permission denied: recording not allowed
      E libOpenSLES: android_audioRecorder_realize(0x…) error creating AudioRecord object; status -1
      ```
      API 34 lets the shell (uid 2000) record and API 26 doesn't. In the app, which holds `RECORD_AUDIO`, this
      doesn't apply, so recording through OpenSL ES on API 26 is untested here. The calls below use `ausine` as the
      source and OpenSL ES as the player:

    | Call | Codec | Panel sent | Panel received | Lost | Errors |
    |---|---|---|---|---|---|
    | Panel dials door | Opus | 1550 | 1545 | 0 | 0 |
    | Door dials panel | G.711 | 1301 | 1298 | 0 | 0 |

    ```
    opensles: opening player 48000Hz, 1channels
    audio rx pipeline:    opensles <--- aubuf <--- auconv <--- auresamp <--- vumeter <--- opus
    rtprecv: incoming rtp for 'audio' established, receiving from 10.0.2.2:10036
    auresamp: resample decoder 48000/1 (S16LE) --> 48000/1 (S16LE)
           aubuf: wish_sz=1920 cur_sz=3840 fill_sz=0 [overrun=0 underrun=1] (cur 40.00ms, max 160.00ms)
           player: opensles, S16LE
    ```

14. **The shard in the app** (2026-12-13, verified on emulators, three dead ends). Step 7b's shard (`shards/intercom`)
    in a debug build of Glassworks for generic Android on the same two images, installed with the debug hook. Calls
    were driven by an `aioesphomeapi` client acting as the panel's Home Assistant (a throwaway API key from the
    `api_key` launch extra) and by the far end. Three things the CLI never showed:

    - **Nothing accepts the call.** INVITEs reached the app's socket (the kernel's UDP counters rose, the receive
      queue stayed empty) and baresip matched them to the account (`selected for panel`), then sent nothing back.
      `sipsess_conn_handler` in baresip's `ua.c` accepts only with `call_accept` set; otherwise it raises
      `BEVENT_SIPSESS_CONN` for an app module to accept, which the CLI's `menu` module does and the shard doesn't
      load. The shard's config sets `call_accept yes` (and `call_max_calls 1`).
    - **Registering again on the same address can unregister the panel.** At start the shard hands baresip the default
      network's addresses, and baresip's `uag_reset_transp` registered again. `reg_register` frees the old
      registration, which sends `REGISTER … expires=0` for the same contact; it landed after the new one's 200 OK
      and Asterisk dropped the panel (`pjsip set logger` showed three REGISTERs, then `expires=0`). The bridge now
      leaves baresip's network alone unless the panel gained an address baresip doesn't have: then the contact is
      new, so the old registration's unregister can't remove it.
    - **A NAT between panel and server forgets the way in.** On API 26 the emulator's Wi-Fi sits behind a virtual
      router (192.168.232.x) as well as the emulator's own NAT. Registered every ten minutes, the panel got no
      INVITE a few minutes later; right after a registration, the call came through. It now registers every 60 s
      (Asterisk's minimum), and a call after 150 s idle rang.

    Then, with the panel's settings written as the settings page saves them (the password path is the JVM tests'):

    | Image | Audio | Call | Home Assistant's states | Far end sent / received | Lost |
    |---|---|---|---|---|---|
    | API 34 | AAudio (`inputPreset = 7`) | incoming, answered and hung up by HA | `ringing` → `in_call` → `idle` | 302 / 292 | 0 |
    | API 34 | AAudio | outgoing (`call` `door`), hung up by the far end | `in_call` → `idle` | 776 / 758 | 0 |
    | API 26 | OpenSL ES, recording in the app | outgoing, hung up by the far end | `in_call` → `idle` | 771 / 747 | 0 |
    | API 26 | OpenSL ES, recording in the app | incoming after 150 s idle, answered by HA | `ringing` → `in_call` → `idle` | 668 / 658 | 0 |

    The app holds `RECORD_AUDIO`, so OpenSL ES records on Android 8 there (`AudioRecord: AUDIO_INPUT_FLAG_FAST
    denied by server; frameCount 0 -> 2160`, an ordinary non-fast record track). The overlay can't be seen on these
    runs: the app sat on its first-run setup screen, which shard overlays stay below by design. The S1 run shows it.

## Result

| Question | Answer | Confidence |
|---|---|---|
| Builds for armeabi-v7a and arm64-v8a, API 26+? | Yes, both, plus x86_64, as one API 26 build: AAudio's API 28 calls are weak, used on 28+, OpenSL ES below | verified |
| Reproducible? | Yes: byte-identical from two build directories on one host, sources and NDK pinned | verified |
| Licences | BSD-3-Clause (re, baresip, Opus) and Apache-2.0 (OpenSSL); nothing GPL or LGPL compiled in | verified (licence files, and `grep` for GPL/LGPL text in every source the build compiles) |
| Size per ABI, both libraries, stripped | armeabi-v7a 5.6 MB, arm64-v8a 8.0 MB | verified |
| Registers and calls? | Yes: registration, calls in and out, Opus and G.711, AAudio on API 34 and OpenSL ES on API 26, RTP both ways on emulators | verified |
| On an S1 (armeabi-v7a, Android 10)? | G.711 and H.264 calls beside Vitro, including 720p30 | verified |

### Licences of what the build ships

Recorded here, not yet in `THIRD-PARTY-NOTICES.md`, as asked:

| Component | Where it ends up | Licence | Notes |
|---|---|---|---|
| baresip 4.14.0 | `libbaresip.so` | BSD-3-Clause | Copyright Baresip Foundation, Alfred E. Heggestad, Richard Aas, Creytiv.com |
| re (libre) 4.14.0 | `libre.so` | BSD-3-Clause | Same copyright holders |
| OpenSSL 3.5.10 | inside `libre.so` | Apache-2.0 | No NOTICE file in 3.x; ship the licence text |
| Opus 1.5.2 | inside `libbaresip.so` | BSD-3-Clause | Under the royalty-free patent licences listed in its `COPYING` (IETF IPR disclosures 1524, 1914, 1526) |
| LLVM runtime pieces the NDK links in (compiler-rt builtins, libunwind) | both | Apache-2.0 WITH LLVM-exception | read: the exception waives attribution for this object code in binaries |
| zlib, AAudio, OpenSL ES, libc | Android, not shipped | system | Linked dynamically from the platform |

The 22 modules compiled in: `account contact menu cons stdio debug_cmd g711 opus aaudio opensles ausine aufile auconv
auresamp ice stun turn srtp dtls_srtp in_band_dtmf rtcpsummary vumeter`. Left out on purpose: `g722` (spandsp,
LGPL-2.1), `avcodec` (FFmpeg), `gst` (GStreamer, LGPL), `sndfile` (libsndfile, LGPL), and every module for desktop
audio, video or UI. A shard would drop `menu`, `cons`, `stdio`, `debug_cmd`, `ausine`, `aufile` and `vumeter`, which
are only here to drive and observe the test.

### Video: H.264 from a door station without FFmpeg

**What door stations send** (read, from vendor manuals and datasheets; not checked against a device):

- **2N** (IP Verso and others): H.264 over SIP, in Baseline, Main, High and Constrained Baseline profiles, each in
  packetization mode 0 or 1. The IP Verso 2.0's defaults are Baseline mode 1 on payload 123 and mode 0 on 124, and
  2N's own FAQ recommends putting H.264 first. Newer models also list H.265; the original Verso also offered H.263,
  H.263+ and MPEG-4. MJPEG is offered, but for HTTP and RTSP streams.
- **Akuvox**: every door phone lists H.264; older ones add H.263 and some newer ones H.265. MJPEG is for the web
  live view, snapshots and RTSP, not SIP calls.
- **DoorBird**: SIP video is H.264 only, one H.264 stream at a time (720p at about 10–12 fps). DoorBird says
  Asterisk's `chan_pjsip` can't carry its video and only `chan_sip` works.

So the panel needs **H.264 Baseline/Constrained Baseline, packetization mode 1**, and should offer mode 0 too. MJPEG
over SIP isn't worth supporting; MJPEG over HTTP is the camera pane's business, not the intercom's. Audio-wise all of
them offer G.711, which is enough; G.722 is common too, but stays out (see Next steps).

**How it receives video** ([#2358](https://github.com/GlassworksHQ/glassworks/issues/2358)):

- baresip's video path is `vidsrc → vidcodec → (RTP) → vidcodec → vidisp`. A decoder is a `struct vidcodec` with
  `decupdh` and `dech`; `dech` is `int (*)(struct viddec_state *, struct vidframe *frame, struct viddec_packet *pkt)`,
  called once per RTP packet with the marker bit and timestamp.
- re already has the H.264 pieces a decoder needs short of decoding: `re_h264.h` parses NAL headers and FU-A
  fragments (`h264_fu_hdr_decode`), finds start codes and decodes the SPS for the resolution
  (`h264_sps_decode`, `h264_sps_resolution`).
- The shard's `mediacodec` receiver reassembles RTP payloads (single NAL,
  STAP-A, FU-A) into access units with start codes, and queues each into an NDK `AMediaCodec` H.264 decoder
  (`video/avc`, API 21+), configured with the SPS/PPS from the stream or from `sprop-parameter-sets` in the SDP.
- The decoder renders straight to an `ANativeWindow` from the call overlay's `TextureView`. `dech` returns without
  a frame. We register a no-op `vidisp` because baresip otherwise disables reception. Both the offer and the answer
  restrict video to `recvonly` unless this panel's camera is on for the call ([below](#video-the-panels-camera)).
- It needs a keyframe to start: on loss, send RTCP PLI/FIR and wait for the next IDR. baresip's video stream already
  sends one whenever the decoder's `dech` returns an error (`request_picture_update` in `src/video.c`).
- The shard ships no H.264 decoder. Android supplies the device's decoder.

**Verified on Linux** with baresip and re 4.14.0. The intercom CI job runs
[`video_loopback.py`](../../shards/intercom/native/test/video_loopback.py) against the same receiver as Android,
with a byte sink in place of MediaCodec. FFmpeg generates a 720p Baseline picture on the host. A real SIP call
delivered the 19,043-byte IDR intact as a single mode 0 packet with parameter sets in SDP. Mode 1 delivered the
same bytes with in-band STAP-A and FU-A. An orphan fragment triggered an RTCP PLI. A payload switch selected
the second H.264 format and its SDP-only parameter sets. Three re-INVITEs added, paused and resumed video on
the same call. The test also checks the outgoing offer and audio fallback. No generated stream or host codec goes into
the shard.

The default receive size in baresip's `stream.c` is 8,192 bytes. Raising the kernel socket buffer alone would
still truncate a large NAL. We call `udp_rxsz_set` on the video RTP socket before reception. The getter
`stream_rtp_sock` is exported but declared in baresip's internal `src/core.h`. A compile-time signature check,
the Android link and the large-packet loopback guard that dependency when the pin changes. Neither the display
nor the receive size needs a baresip patch.

**Verified on the Aqara S1 Plus, 2026-12-14** ([#2358](https://github.com/GlassworksHQ/glassworks/issues/2358)).
The S1 handles 720p30. Door stations commonly send 10–15 fps. The offer advertises H.264 level 3.1 and leaves
the rate to the station. The decoder was `OMX.allwinner.video.decoder.avc` on Android 10 beside a running Vitro
dashboard. We did not test GeckoView, the Pixel Tablet or a commercial door station in this run.

Each call lasted two minutes over the LAN. A baresip peer sent G.711 and a looped four-second Baseline clip.
For the first two calls a test-only shard counted `onSurfaceTextureUpdated` callbacks. The remaining calls added
jitter buffer, depacketizer and codec counters. First frame runs from creating the video area to its first update.
CPU is sampled app usage as a percentage of one core (about 18% idle). Memory is app PSS from
`adb shell dumpsys meminfo sh.edm.s1kiosk`. These are samples, not peaks.

| Stream | Mode | First frame | Texture updates / sent | Fewer updates than frames sent | PLIs | App CPU | App PSS, idle → call |
|---|---:|---:|---:|---:|---:|---:|---:|
| 1280×720, 30 fps | 1 | 1.159 s | 3,221 / 3,600 | 379 | 16 | ~62% | 137 → 148 MiB |
| 1280×720, 30 fps | 0 | 1.168 s | 3,225 / 3,600 | 375 | 18 | 57–60% | 129 → 143–145 MiB |
| 1280×720, 30 fps, extra counters | 1 | 1.179 s | 3,235 / 3,600 | 365 | 17 | 52% | 134 → 142 MiB |
| 1280×720, 15 fps | 1 | 1.202 s | 1,634 / 1,800 | 166 | 25 | 33% | 129 → 143–150 MiB |
| 848×480, 30 fps | 1 | 1.160 s | 3,129 / 3,600 | 471 | 27 | 50% | 137 → 131–144 MiB |

**Where frames went in the measured build.** In the instrumented 720p30 call, 21,012 of 21,030 RTP packets reached the depacketizer.
Baresip counted 16 sequence gaps (18 packets missing, including one too late), 567 out-of-order arrivals and
no jitter-buffer overflow. Of the 3,600 pictures, 15 were lost to damage, 168 waited for the next IDR and two
found no free decoder input buffer. No malformed payload or unterminated FU-A was reported. MediaCodec accepted
3,415 pictures and released 3,414 outputs for display, with no decoder errors or stalls. The TextureView reported
3,235 updates. It can combine several outputs into one update. A missing callback alone doesn't prove a decoder drop.

The sender kept a one-second keyframe interval even after a PLI. Baresip can repeat a request before that IDR,
so PLI count and packet loss differ. Door stations that answer PLI immediately can recover sooner. The receiver keeps
the last good picture until it gets a fresh IDR. The return audio had no RTP sequence gaps. Receiver reports
showed zero to three lost audio packets toward the panel per two-minute call. No audio errors were logged.
We checked transport and playback diagnostics, without recording room audio.

**Reproduction.** Build the signed test APK with the installed release's version (1.1.4 here), install with
`adb install -r`, and install the test shard through Manage. Only the test package set `minApp` to 1.1.4.
The host generated Annex B with `ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=30 -t 4 -c:v libx264 -profile:v baseline -level 3.1 -g 30 -f h264 door.h264`.
Send one NAL per packet in mode 0 or fragment at 1,200 bytes in mode 1. Count markers and RTCP PLIs at the relay
and sample process CPU over four seconds. Check `adb shell dumpsys media.resource_manager` before and after hang-up.

**Five short calls.** At 720p30, mode 1, each 12-second call had one active video codec. Every hang-up
destroyed the texture and returned the active codec count to zero. SurfaceFlinger showed three app layers
throughout. The view count went from 804 to 810 and back each time. PSS was 136.6 MiB before the sequence and
124.4, 129.0, 123.7, 123.4 and 122.6 MiB after hang-up. Each run ended with one more input than output.
There was no accumulation across calls. We removed the shard, restored the exact release APK (verified by
SHA-256), and checked Thread router mode and the original call and media volumes.

**Follow-up verified by host test.** The fifth short call had no RTP gaps but two input-buffer misses and
four PLIs. The measured build treated a busy input buffer as a lost picture. The final receiver waits up to
1 ms for a slot, then holds up to three compressed pictures in order and retries on the re timer. Overflow
breaks the reference chain and requests a fresh IDR. A fake codec in `native/test/video_test.c` withholds
input slots through both a short stall and overflow. We did not repeat the device measurements with this queue.

### Video: the panel's camera

**Status (2026-12-24): verified on loopback and an emulator, not on a panel yet.** The Linux tests below run the shard's
own native code on real calls, and an emulator ran Android's software encoder. A real camera, a panel's own hardware
encoder and a call between two real panels are untested.

**How it sends.** The panel's shared camera (`ShardContext.camera`) gives YUV frames at up to 15 fps. The shard turns
them upright and shrinks them if the other side's level asks for it (`native/jni/turn.c`), and Android's encoder makes
H.264 Baseline from them. baresip takes encoded pictures as they are: a `vidsrc` hands it a `struct vidpacket`, and the
codec's `packetizeh` splits it with re's `h264_packetize` (FU-A in mode 1; one whole NAL a packet in mode 0). When the
other side sends a PLI or FIR, baresip sets `picup` on the next picture, and the encoder is asked for a keyframe.

**Who may see it.** SDP says so: `sendrecv` only on a call placed or answered with the camera, `recvonly` otherwise.
Start and Stop video send a re-INVITE, which re retries by itself when both sides do it at once (491). The camera
opens once both sides agreed, and for a panel only after its answer is proven. baresip quietly sends nothing while an
earlier offer is still being answered, and nobody hears when an offer is refused, so the bridge looks after both: the
last tap is sent once it can be, and a camera the other side doesn't take goes back to off after about 4 seconds.

**What we found in baresip 4.14.0** (each has a pinned patch and a test that fails without it, except the first, which
is a race read in the source):

| Patch | What happened |
|---|---|
| `0003` | `vtx_thread` could miss its stop signal and wait for good, with re's loop waiting on it. Only a sender runs that thread. |
| `0004` | A stream started when its RTCP handshake ended, even if RTP's hadn't. The SRTP layer comes with RTP's keys, so the first packets went out unencrypted. |
| `0005` | A stream that only sends dropped all RTCP, so a lost picture was never asked for again once the other side stopped its own camera. |
| `0006` | A finished DTLS handshake is compared with whatever the SDP says at that moment, even one the application refused. |

**Whose keys a panel call has** (in the shard since 1.0). SIP between panels is plain UDP, so someone on the network
path can change it. The proof signs one fingerprint, but it was compared with the SDP, and so was the handshake, each at
its own time. Three ways around it: a media line's own `a=fingerprint`, which baresip takes first; a change with another
fingerprint, which counted even when refused; and an early answer (183), which started the call before any proof. Now a
panel call is bound to the first fingerprint it's given (`native/jni/fingerprint.c`): the proof is checked against that
one, every handshake must match it (`0006`), and any SDP with another is refused, in every state. The microphone on a
placed call is muted from the start until the answer is proven.

**One call to a Call-ID** (in the shard since 1.0). Kotlin knows a call by its Call-ID, and baresip accepts a second
call with one that's taken if its From tag differs. Refusing the newcomer then ended the first call's card while that
call, and its microphone, went on. The newcomer now gets a 482 before Kotlin hears of it (`native/jni/calls.c`).

**Verified on Linux** (`native/test/run.sh`, also in CI):

- A plain SIP peer gets the camera in both packetization modes, byte for byte, and a fresh keyframe when it sends a PLI.
- Two panels on a DTLS-SRTP call see each other. One stops its camera and starts it again while the other's keeps
  coming. The test holds RTP's handshake back until RTCP's is done, and checks that no picture leaves before RTP has
  its keys.
- A panel on Intercom 1.0, whose panel account has no video, still gets the call, with sound.
- Someone between two panels sends on an INVITE with the real panel's fingerprint, then a change with their own, and
  holds the handshakes back until that change was refused. They don't get the call. Without `0006`'s check they do.
- Someone answers a placed panel call early with their own keys, then sends on the real answer. The microphone stays
  muted and the call ends.
- Two taps before the first is answered end on the last one, on both sides. A refused camera goes back to off, and one
  that clashed with the other side's change goes out on the retry.
- A second call with the first one's Call-ID is refused and the first goes on. Calls dropped before they ring leave
  nothing behind. A camera stopped while the other side has no video line stays off when the line comes back.
- Four runs in a row passed, and so did two with AddressSanitizer and UBSan.

**Verified on an emulator** (x86_64, API 29, `VideoOnDeviceTest`, run by hand): `OMX.google.h264.encoder` took frames
with interleaved chroma and padded rows at 1280×720, 640×352, 640×480, 720×1280 and 480×640, for all four turns. The
device's decoder gave back the right color in each corner. Every stream was Baseline, had its parameter sets before each
keyframe, and had a keyframe right after one was asked for.

**A stop that never ended** (found by the same test, in the bridge since 1.0). `nativeStop` called `re_cancel` between
`re_thread_enter` and `re_thread_leave`, and `re_thread_leave` returns without unlocking once the loop is cancelled
(`re/src/main/main.c`), so the loop waited for its own lock for good. The stack showed `intercom-sip` in `mtx_lock` under
`re_main`, and the caller in `pthread_join`. On a panel, turning the shard off ends the process, which hid it. The loop
now cancels itself from a timer. It also says itself when it's running, as `re_thread_enter` doesn't lock before that.

**Next on hardware:** two panels, one with a camera, for the encoder's own quirks, the time to the first picture, and
CPU and memory during a call each way.

### Microphone and speaker: what the shard needs from Core

What baresip does (verified, from the call logs): it opens the microphone when the call's media starts, after the
call is answered, not when it rings; it opens it through AAudio with `input preset 7` (VOICE_COMMUNICATION) and
`usage 2` (USAGE_VOICE_COMMUNICATION), at the codec's rate (48 kHz for Opus, 8 kHz for G.711); and it closes it at
hangup (`aaudio: recorder: closing stream`). The player uses the same usage, so call audio plays on Android's voice
call stream and volume, not the media stream.

What voice does today (read, `libs/voice/.../Microphone.kt`): the wake word's `Microphone` holds an `AudioRecord` at
16 kHz with `VOICE_RECOGNITION` all the time. `stop()` clears its flag and joins the thread for up to 2 s; the
recorder is released in the thread's `finally`.

So the claim in the SDK's `Claim` (`ShardContext.microphone`, `take()`/`release()`) needs:

1. **`take()` returns true only once voice's `AudioRecord` is released**, not when the flag flips. A join that times
   out has to keep `take()` waiting, or fail. Android doesn't share one microphone between two captures cleanly
   (read, Android's "Sharing audio input" guide): before Android 10 the second open fails, and from 10 on one of two
   concurrent captures gets silence by priority rules. Voice's `VOICE_RECOGNITION` and the call's
   `VOICE_COMMUNICATION` also want different processing (the call wants echo cancellation, the wake word doesn't),
   so teeing one stream to both is no good either.
2. **The shard takes the claim when a call starts ringing or is placed**, before baresip opens AAudio, and releases
   it after baresip has closed the recorder, at hangup or on a failed call. `take()` returning false (a voice
   conversation has the microphone) means the shard rejects or delays the call; it mustn't open the microphone
   anyway.
3. **While a shard holds it, voice doesn't start a conversation** and the wake word stays off; on release voice opens
   its microphone again (`Microphone.start()`), the way it does after a mute.
4. **Core releases it for the shard** when the shard stops or crashes (the sentinel), so a dead call can't keep the
   wake word deaf.
5. **The speaker claim during calls**, which voice and video already use, quiets other panel audio while a call
   plays. Call audio is on the voice-call stream, so the panel's volume control needs to set that stream's volume
   during calls (untested). Some devices only apply their echo canceller in `MODE_IN_COMMUNICATION`; whether the S1
   does is untested.

## How to reproduce

All of it runs on a build host and an emulator; nothing touches a panel or the repo's other files.

1. Build (writes only to `~/.cache/glassworks-intercom` and `shards/intercom/native/build/`, which git ignores):
   ```
   $ ANDROID_NDK_HOME=~/android-sdk/ndk/27.2.12479018 shards/intercom/native/build.sh            # API 26
   $ ANDROID_NDK_HOME=~/android-sdk/ndk/27.2.12479018 shards/intercom/native/build.sh x86_64     # for an emulator
   ```
   Each ABI's `sizes.txt` is next to its libraries. `rm -rf ~/.cache/glassworks-intercom shards/intercom/native/build`
   undoes it.
2. Registrar: Asterisk with the config directory in step 8 of What we tried (`asterisk -C <dir>/asterisk.conf`;
   stop it with `asterisk -C <dir>/asterisk.conf -rx "core stop now"`). Nothing outside `<dir>` is written.
3. Emulator: a fresh API 34 `google_apis` x86_64 AVD, `emulator -avd <name> -port 5720 -no-window -no-snapshot` with
   `QEMU_AUDIO_DRV=none` and an adb server of its own (`adb -P 5093`, `ADB_USB=0 ADB_MDNS=0`). Push `libre.so`,
   `baresip` and these two files to `/data/local/tmp/bs`, then start
   `cd /data/local/tmp/bs && LD_LIBRARY_PATH=/data/local/tmp/bs ./baresip -f /data/local/tmp/bs -v`
   (the arm64 CLI finds `libre.so` through its `$ORIGIN` runpath instead). Writes only `/data/local/tmp`; delete
   the AVD afterwards.
   ```
   # config
   poll_method		epoll
   sip_listen		0.0.0.0:5060
   audio_player		aaudio,
   audio_source		aaudio,
   audio_alert		aaudio,
   audio_srate		48000
   audio_channels		1
   rtp_stats		yes
   cons_listen		127.0.0.1:5562
   module			cons.so
   module			g711.so
   module			opus.so
   module			aaudio.so
   module			opensles.so
   module			ausine.so
   module			aufile.so
   module			auconv.so
   module			auresamp.so
   module			vumeter.so
   module			stun.so
   module			ice.so
   module			srtp.so
   module_app		account.so
   module_app		contact.so
   module_app		menu.so
   module_app		debug_cmd.so
   module_app		rtcpsummary.so
   # baresip's aaudio player opens mono only: play, record and send Opus in mono.
   auplay_channels		1
   ausrc_channels		1
   opus_stereo		no
   opus_sprop_stereo	no

   # accounts
   <sip:panel@10.0.2.2>;auth_pass=spike-panel;regint=60;answermode=auto
   ```
   On an API 26 or 27 image, the three `audio_*` lines say `opensles,` instead of `aaudio,` and the
   `module aaudio.so` line goes. Start baresip only once `ip -4 addr show wlan0` has an address (item 13).
4. Far end, on the build host: `baresip -f <dir>` (Ubuntu's `baresip-core` 1.0.0) with these two files. For the
   G.711 call its account line ends `;audio_codecs=PCMU/8000/1;audio_source=aufile,<dir>/tone8k.wav` instead, with
   an 8 kHz mono 16-bit WAV of a 440 Hz tone, since 1.0's `ausine` only runs at 48 kHz.
   ```
   # config
   poll_method		epoll
   sip_listen		0.0.0.0:5070
   audio_player		aufile,/tmp/door-rx.wav
   audio_source		ausine,440
   audio_alert		aufile,/dev/null
   audio_srate		48000
   audio_channels		1
   rtp_stats		yes
   module_path		/usr/lib/baresip/modules
   module_app		ctrl_tcp.so
   module			opus.so
   module			g711.so
   module			ausine.so
   module			aufile.so
   module			vumeter.so
   module_app		account.so
   module_app		menu.so
   module_app		rtcpsummary.so
   module_app		debug_cmd.so
   ctrl_tcp_listen		127.0.0.1:4444

   # accounts
   <sip:door@127.0.0.1>;auth_pass=spike-door;regint=60;answermode=auto
   ```
5. Calls: on the emulator, `echo '/dial door' | nc -u -w 1 127.0.0.1 5562` dials out, `/audio_debug` shows the
   buffers mid-call and `/hangup` ends it. The door dials in with the netstring
   `{"command":"dial","params":"sip:panel@127.0.0.1","token":"1"}` on `ctrl_tcp` (port 4444) and hangs up with
   `{"command":"hangup","params":"","token":"1"}`. The panel's RTP summary prints at hangup.

## Next steps for the shard PR

Decided by the maintainer (2026-12-13), to carry into the shard itself:

- **armeabi-v7a ran on the S1** in the video tests above. Echo cancellation with `VOICE_COMMUNICATION` and
  CPU during an Opus call next to GeckoView still need a separate check.
- **Re-measure the playback buffer on native arm64 hardware.** The overruns and underruns in item 12 were measured
  under translation.
- **Opus is forced mono** in the shard's config (item 10), and the config loads `aaudio` on SDK 28 and up, `opensles`
  below (item 3).
- **`THIRD-PARTY-NOTICES.md` and `LICENSES/` get the components above** when the libraries first ship.
- **Tell baresip when the network changes.** It reads its local addresses once, so after Wi-Fi joins, changes or
  comes back, calls fail with `no laddr` while registration still looks fine (item 13). The shard should listen to
  `ConnectivityManager` and update baresip's addresses (`net_flush_addresses`/`net_add_address`, then
  re-register), rather than baresip's own `netroam` module, which watches netlink (read, untested).
- **Record through OpenSL ES in the app on Android 8** once, since the spike couldn't from the shell (item 13). Done
  in item 14.
- **The microphone claim's contract** (`take()` returns only once voice's `AudioRecord` is released) goes to the
  step 5 work on voice.
- **G.722 stays out.** spandsp is LGPL, and every door station offers G.711, so negotiation falls back cleanly. Look
  again only if a permissively licensed G.722 implementation turns up.

## Open questions

- **Size.** Measure `--exclude-libs,ALL`, `--gc-sections` and a trimmed OpenSSL before the shard ships.
- **TLS and SRTP** were built but not exercised: the test used UDP and plain RTP. A door station on SIPS/SRTP is the
  next test. OpenSSL can probably read Android's system CAs as a hashed directory (`/system/etc/security/cacerts`,
  or the Conscrypt APEX's on Android 14+), but not CAs a user added; untested. A door station's own certificate is
  often self-signed, so pinning one per door may be the real answer (untested).
- **NAT keepalive and re-registration** over hours, and what the panel does when HA restarts or Wi-Fi drops mid-call.
- **Video** with a commercial door station that responds to picture updates, and on the Pixel Tablet.
