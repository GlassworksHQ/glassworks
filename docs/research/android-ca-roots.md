---
topic: android
evidence: verified
---

# Android CA roots: which roots Android 6 and 7.0 lack for the hosts the app fetches from

**Status (2026-11-17): working.** Android 6.0.1 and 7.0 lack **ISRG Root X1**. GitHub serves its download
hosts (`raw.githubusercontent.com`, its release assets) on a chain to that root, so the wake word models and
update APKs failed there. Below Android 7.1 the app now trusts the system store plus a bundled ISRG Root X1
(#456). Verified on the API 23 emulator, whose store is AOSP's. Not yet tested on the Mirror.

Device: lululemon Mirror, Android 6.0.1 (API 23), `dev.glassworks.generic_android.legacy`. Tools: OpenSSL
3.1.0, AOSP's CA stores at the tags below, `tools/legacy/ca-roots.sh`.

## Question

On 2026-11-17 the Mirror logged:

```
S1Voice: Downloading the wake word model alexa.tflite failed: java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.
```

Which roots does Android's store lack for the hosts the app fetches from, and from which Android version on is
each one there?

## What we tried

1. **The chains the hosts serve** (2026-11-16, verified)
   ```
   $ echo | openssl s_client -connect raw.githubusercontent.com:443 -servername raw.githubusercontent.com -showcerts
    0 s:CN = *.github.io                       i:C = US, O = Let's Encrypt, CN = YR1
    1 s:C = US, O = Let's Encrypt, CN = YR1     i:C = US, O = ISRG, CN = Root YR
    2 s:C = US, O = ISRG, CN = Root YR          i:C = US, O = Internet Security Research Group, CN = ISRG Root X1
   $ echo | openssl s_client -connect github.com:443 -servername github.com -showcerts
    0 s:CN = github.com                        i:... CN = Sectigo Public Server Authentication CA DV E36
    1 s:... CA DV E36                          i:... CN = Sectigo Public Server Authentication Root E46
    2 s:... Root E46                           i:... CN = USERTrust ECC Certification Authority
   ```
   `release-assets.githubusercontent.com` and `objects.githubusercontent.com` serve the same chain as `raw`
   (one `*.github.io` certificate). `api.github.com` serves the Sectigo chain, like `github.com`.

2. **AOSP's CA stores** (2026-11-16, read). Android 6.0.1 kept the store in libcore, not in
   `system/ca-certificates` (that project has no Android 6 tags):

   | Android | Source | Commit | Roots | ISRG Root X1 | USERTrust ECC |
   |---|---|---|---|---|---|
   | 6.0.1 (API 23) | `platform/libcore` `android-6.0.1_r81`, `luni/src/main/files/cacerts` | `5bfcb25` | 158 | no | yes |
   | 7.0 (API 24) | `platform/system/ca-certificates` `android-7.0.0_r1`, `files` | `c36d8eb` | 148 | no | yes |
   | 7.1 (API 25) | `platform/system/ca-certificates` `android-7.1.0_r1`, `files` | `465b0d8` | 156 | yes (`6187b673.0`) | yes |

3. **Each chain against each store** (2026-11-16, verified, `tools/legacy/ca-roots.sh`): `openssl verify` with
   only that store as its CA file (`-no-CAfile -no-CApath -no-CAstore`, so the computer's own roots don't count).

   | Host | Root it chains to | 6.0.1 (API 23) | 7.0 (API 24) | 7.1 (API 25) |
   |---|---|---|---|---|
   | github.com | USERTrust ECC Certification Authority | OK | OK | OK |
   | api.github.com | USERTrust ECC Certification Authority | OK | OK | OK |
   | release-assets.githubusercontent.com | ISRG Root X1 | **fails** | **fails** | OK |
   | raw.githubusercontent.com | ISRG Root X1 | **fails** | **fails** | OK |
   | objects.githubusercontent.com | ISRG Root X1 | **fails** | **fails** | OK |

   With `--with isrgrootx1.pem` (ISRG Root X1 added to every store), every row is OK.

4. **The downloads on the API 23 emulator** (2026-11-17, verified). `system-images;android-23;default;arm64-v8a`,
   whose CA store is AOSP's. An instrumentation test, `tools/legacy/https-trust-device-check.kt` (copied into the
   core's androidTest for the run; CI doesn't run it because it reaches the internet), fetched each URL with a socket factory over the system trust manager alone ("without"), then with
   `HttpsTrust.socketFactory` ("with"), and hashed the body:
   ```
   $ ./gradlew --init-script tools/legacy/api23-emulator.gradle :glassworks-core:connectedDebugAndroidTest \
       -Pandroid.testInstrumentationRunnerArguments.class=dev.glassworks.platform.HttpsTrustDeviceCheck
   API 23, hasIsrgRootX1=false
   WITHOUT .../micro-wake-word-models/40ff33f…/models/v2/alexa.tflite -> SSLHandshakeException: CertPathValidatorException: Trust anchor for certification path not found.
   WITH    .../micro-wake-word-models/40ff33f…/models/v2/alexa.tflite -> HTTP 200 from raw.githubusercontent.com, 55856 bytes, sha256 9011a815…a723b
   WITHOUT github.com/dscripka/openWakeWord/releases/download/v0.5.1/alexa_v0.1.tflite -> SSLHandshakeException: … Trust anchor for certification path not found.
   WITH    github.com/dscripka/openWakeWord/releases/download/v0.5.1/alexa_v0.1.tflite -> HTTP 200 from release-assets.githubusercontent.com, 855312 bytes, sha256 7333a317…48397
   WITHOUT api.github.com/repos/GlassworksHQ/glassworks/releases?per_page=1 -> HTTP 200 from api.github.com
   WITH    api.github.com/repos/GlassworksHQ/glassworks/releases?per_page=1 -> HTTP 200 from api.github.com
   WITH    https://<raw.githubusercontent.com's IP address>/ (a chain to X1, a name that doesn't match) -> SSLPeerUnverifiedException: Hostname … not verified
   WITH    https://untrusted-root.badssl.com/ -> SSLHandshakeException: … Trust anchor for certification path not found.
   install()=true, then the default factory -> HTTP 200 from raw.githubusercontent.com, 55856 bytes, sha256 9011a815…a723b
   ```
   Both hashes match the ones `ModelFetcher` pins. The openWakeWord download fails on its redirect: github.com
   itself is trusted. With the root, a wrong hostname and an unknown root are still refused.

5. **A trust manager that extends `X509ExtendedTrustManager` doesn't load on Android 6** (2026-11-17, verified).
   The first version of the fix extended it, to pass the hostname-aware overloads through. The JVM tests passed;
   on the API 23 emulator it threw `NoClassDefFoundError: dev.glassworks.platform.SystemPlusRoots`, because the
   class arrived in Android 7.0 (API 24). In the app that would have crashed `GlassworksRuntime` on every start.
   The fix is a plain `X509TrustManager`, and `HttpsTrustTest` checks its supertypes.

6. **The same server through Java's two default socket factories** (2026-12-29, verified on a PC, untested on a
   device). Oracle JDK 17.0.1, with Android 6.0.1's store as the system's and ISRG Root X1 added as `install()` does it.
   The exception messages are shortened at `...`.
   ```
   $ git clone -q --depth 1 --branch android-6.0.1_r81 --filter=blob:none --sparse https://android.googlesource.com/platform/libcore
   $ git -C libcore sparse-checkout set luni/src/main/files/cacerts
   $ git -C libcore rev-parse --short HEAD
   5bfcb25
   $ curl -sfLO https://letsencrypt.org/certs/isrgrootx1.pem
   $ java TwoDefaults.java libcore/luni/src/main/files/cacerts isrgrootx1.pem letsencrypt.org github.com
   Java 17.0.1, store: 158 roots, ISRG Root X1: false
   letsencrypt.org  HttpsURLConnection.getDefaultSSLSocketFactory() -> accepted (CN=YE1, O=Let's Encrypt, C=US)
   letsencrypt.org  SSLSocketFactory.getDefault() -> refused: PKIX path building failed: ... unable to find valid certification path to requested target
   github.com  HttpsURLConnection.getDefaultSSLSocketFactory() -> accepted (CN=YE2, O=Let's Encrypt, C=US)
   github.com  SSLSocketFactory.getDefault() -> refused: PKIX path building failed: ... unable to find valid certification path to requested target
   ```
   `HttpsURLConnection` gets the added root, and `SSLSocketFactory.getDefault()`, which the websocket used, doesn't.
   Android 6.0.1 and 7.0 keep the two in separate fields as well (read: `SSLSocketFactory.java` and
   `HttpsURLConnection.java` in libcore `android-6.0.1_r81` and `android-7.0.0_r1`). The program is under
   [How to reproduce](#how-to-reproduce).

## Result

- **One root is missing: ISRG Root X1.** It is in AOSP from Android 7.1 (API 25). Android 7.0 lacks it too, so the
  threshold is API 25, not 24.
- **What failed on API 23–24:** the openWakeWord models (GitHub release assets, which redirect to
  `release-assets.githubusercontent.com`), the microWakeWord models (`raw.githubusercontent.com`), and an update's
  APK download (also a release asset). A Home Assistant on https with a Let's Encrypt certificate (DuckDNS, a
  reverse proxy) should fail the same way for the sign-in and notification pictures (untested: inferred from the
  same chain, as they use the same HttpsURLConnection).
- **What worked:** the update check itself. `api.github.com` chains to USERTrust ECC, which Android 6 has. The
  Mirror's "latest none" means the check got an answer and found no usable release, not a TLS failure. The
  dashboard is not affected: GeckoView brings its own CA store.
- **The fix** (`pane-api/.../dev/glassworks/platform/HttpsTrust.kt`): below API 25, `GlassworksRuntime` sets
  `HttpsURLConnection`'s default `SSLSocketFactory` before any component connects. `install()` never throws:
  if the device's KeyStore or TrustManagerFactory refuses, it logs a warning and HTTPS stays as the system has it. Its trust manager accepts a
  chain the system trusts, else one that reaches a bundled root. It refuses everything else with the system's
  error. Hostname verification is Android's `HostnameVerifier`, unchanged (step 4). It is a plain `X509TrustManager`
  (step 5). Android 7.0's Network Security Config accepts the plain overload because neither app sets a
  per-domain config.
- **Update, 2026-12-29: all of GitHub is on Let's Encrypt now** (verified, `openssl s_client` as in step 1). `github.com`
  and `api.github.com` left Sectigo: they serve `YE2` → `Root YE` → `ISRG Root X2` → `ISRG Root X1`. So on Android 6 and
  7.0 the update check needs the bundled root as well, and has it. The tables above are from November.
- **Websockets need it separately** (step 6). `HttpsTrust.install()` sets `HttpsURLConnection`'s default, and `WsClient`
  used `SSLSocketFactory.getDefault()`. So signing in worked, and everything over Home Assistant's websocket failed
  (#5241). The websockets now take `HttpsTrust.sockets`. Not run on an Android 6 or 7.0 device.
- **A factory with our trust manager has to check the name itself** (read: conscrypt `android-7.0.0_r1`,
  `Platform.checkServerTrusted`). Setting `endpointIdentificationAlgorithm` does nothing there with a plain
  `X509TrustManager`: only Android's own reads it. `WsClient` therefore verifies the host name after the handshake.
- **Android 7.0's Network Security Config** could add the root from XML (`<trust-anchors>`), but not on Android 6.
  One code path for both is simpler.

### The bundled roots

| Root | Expires | SHA-256 | Source | Licence |
|---|---|---|---|---|
| ISRG Root X1 | 2035-06-04 | `96bcec06264976f37460779acf28c5a7cfe8a3c0aae11a8ffcee05c0bddf08c6` | https://letsencrypt.org/certs/isrgrootx1.pem, the same file as AOSP's `6187b673.0` | A public CA certificate; no licence terms attached (THIRD-PARTY-NOTICES.md) |

`HttpsTrustTest` fails when a bundled root is within a year of expiry, and when the fingerprints differ from this
table. To refresh or add a root:

1. Run `tools/legacy/ca-roots.sh` to see which hosts fail on which Android.
2. Take the new root from its CA's site, and check that it matches the copy in AOSP's `system/ca-certificates`.
3. Paste it into `HttpsTrust.ROOTS`, update the fingerprint in `HttpsTrustTest`, and update this table.
4. If the new root is missing on Android 7.1 or later too, move the gate: `PlatformApi.hasIsrgRootX1` becomes a
   query for the first Android that has every bundled root, `PlatformTest` gets its new boundary, and
   `ca-roots.sh` gets that Android's store (add its tag to `STORES`).
5. Run `tools/legacy/ca-roots.sh --with <the roots>.pem`: every row should be OK.

The next likely one is **ISRG Root X2** (ECDSA). Let's Encrypt signs its ECDSA chains with it, but GitHub served
RSA chains on 2026-11-16. Android has it only from Android 14, so if GitHub moves, newer Androids would fail too.

## How to reproduce

1. `tools/legacy/ca-roots.sh` (read-only: network and a temporary directory).
2. The same on Android 6's own store, from a clean checkout and an Android SDK. It touches only the emulator and
   the internet, and the last two steps put everything back:
   ```sh
   sdkmanager "system-images;android-23;default;arm64-v8a"            # ~3.5 GB
   echo no | avdmanager create avd -n ca-roots-api23 -k "system-images;android-23;default;arm64-v8a"
   emulator -avd ca-roots-api23 -no-snapshot &
   adb -s emulator-5554 wait-for-device
   until [ "$(adb -s emulator-5554 shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 3; done
   cp tools/legacy/https-trust-device-check.kt core/src/androidTest/java/dev/glassworks/platform/HttpsTrustDeviceCheck.kt
   ANDROID_SERIAL=emulator-5554 ./gradlew --init-script tools/legacy/api23-emulator.gradle \
     :glassworks-core:connectedDebugAndroidTest \
     -Pandroid.testInstrumentationRunnerArguments.class=dev.glassworks.platform.HttpsTrustDeviceCheck
   adb -s emulator-5554 logcat -d -s HttpsScratch:I                    # the lines in step 4 above
   rm core/src/androidTest/java/dev/glassworks/platform/HttpsTrustDeviceCheck.kt
   adb -s emulator-5554 emu kill; avdmanager delete avd -n ca-roots-api23
   ```
   The test passes when every "WITH" download matches its pinned SHA-256 and the wrong-name and unknown-root
   fetches are refused. The app itself could not be started there: agent-device's `open` and `snapshot` fail on
   this image (2026-11-17).
3. Java's two defaults (step 6), on a computer with Git and Java 17. It reads from the internet and writes only to the
   folder it runs in: delete that to undo it. Save this as `TwoDefaults.java`, then run the commands in step 6.
   ```java
   import java.io.*; import java.nio.file.*; import java.security.KeyStore; import java.security.cert.*; import javax.net.ssl.*;

   /** args: Android's cacerts folder, isrgrootx1.pem, hosts... Android's store is the system's; X1 is added as HttpsTrust.install() does. */
   class TwoDefaults {
       static X509Certificate read(Path p) throws Exception {
           String s = Files.readString(p, java.nio.charset.StandardCharsets.ISO_8859_1);
           return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(s.substring(s.indexOf("-----BEGIN")).getBytes()));
       }
       static X509TrustManager trust(KeyStore k) throws Exception {
           TrustManagerFactory f = TrustManagerFactory.getInstance("PKIX"); f.init(k); return (X509TrustManager) f.getTrustManagers()[0];
       }
       static KeyStore empty() throws Exception { KeyStore k = KeyStore.getInstance("PKCS12"); k.load(null, null); return k; }

       public static void main(String[] a) throws Exception {
           KeyStore store = empty(), added = empty(); boolean x1 = false;
           for (File f : new File(a[0]).listFiles()) { X509Certificate c = read(f.toPath()); store.setCertificateEntry(f.getName(), c); x1 |= c.getSubjectX500Principal().getName().contains("ISRG Root X1"); }
           added.setCertificateEntry("x1", read(Path.of(a[1])));
           System.out.println("Java " + System.getProperty("java.version") + ", store: " + store.size() + " roots, ISRG Root X1: " + x1);
           X509TrustManager system = trust(store), extra = trust(added);
           SSLContext plain = SSLContext.getInstance("TLS"); plain.init(null, new TrustManager[]{system}, null); SSLContext.setDefault(plain);
           SSLContext both = SSLContext.getInstance("TLS"); both.init(null, new TrustManager[]{new X509TrustManager() {
               public void checkClientTrusted(X509Certificate[] c, String t) throws CertificateException { system.checkClientTrusted(c, t); }
               public void checkServerTrusted(X509Certificate[] c, String t) throws CertificateException { try { system.checkServerTrusted(c, t); } catch (CertificateException e) { extra.checkServerTrusted(c, t); } }
               public X509Certificate[] getAcceptedIssuers() { return system.getAcceptedIssuers(); }
           }}, null);
           HttpsURLConnection.setDefaultSSLSocketFactory(both.getSocketFactory());
           for (int i = 2; i < a.length; i++) {
               ask("HttpsURLConnection.getDefaultSSLSocketFactory()", HttpsURLConnection.getDefaultSSLSocketFactory(), a[i]);
               ask("SSLSocketFactory.getDefault()", (SSLSocketFactory) SSLSocketFactory.getDefault(), a[i]);
           }
       }
       static void ask(String which, SSLSocketFactory f, String host) {
           String r;
           try (SSLSocket s = (SSLSocket) f.createSocket(host, 443)) { s.setSoTimeout(8000); s.startHandshake(); r = "accepted (" + ((X509Certificate) s.getSession().getPeerCertificates()[0]).getIssuerX500Principal() + ")"; }
           catch (IOException e) { r = "refused: " + e.getMessage(); }
           System.out.println(host + "  " + which + " -> " + r);
       }
   }
   ```

## Open questions

- Home Assistant's websocket on a real Android 6 or 7.0 device, against a server with a Let's Encrypt certificate. Next
  test: on the Mirror, sign in, open a Vitro dashboard and see its states change.
- Not yet tested on the Mirror. The root confirms it there, with the app itself: the emulator ran the trust code
  in a test process, not the app's start.
- `SisdkZigbeed` downloads from GitHub too, but it runs only on the S1 (Android 10), so this doesn't affect it.
