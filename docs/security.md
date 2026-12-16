# Server authentication, secrets and automation (2026-12 audit follow-up)

What changed in the client after the December 2026 audit, and what is still
open. The audit itself lives in the private repository
(`docs/2026-12-12-zigether-audit.md`); this page is the public, device-facing
description of the behaviour a user can rely on.

## 1. The server is a profile setting (T1)

TLS without a check proves that *somebody* speaks TLS, not that the right
server answered. A profile therefore carries a server-authentication policy
(`Extended parameters → Server authentication`):

| Setting | Meaning |
|---|---|
| `No check` | Encrypted, but any peer is accepted. This is the historical behaviour and the default for profiles created before the audit, so an existing setup does not silently change its trust model. The status card and the notification say when a profile relies on it. |
| `Certificate` | The chain must lead to a trusted CA and the certificate must name the host/IP from the profile. The app ships the Mozilla CA bundle (`assets/ca-bundle.pem`) because an app's OpenSSL cannot see Android's system store. New profiles start here. |
| `Fingerprint` | The SHA-256 of the server certificate is pinned in the profile. This is the right choice for a self-signed home hub: the pin is the trust anchor, and a different certificate fails the connect. |

The check runs inside the TLS handshake, i.e. **before** the hub credentials
are sent. A rejected certificate stops the connect; there is no fallback to an
unverified transport.

Getting the fingerprint of your own server, from a machine that can reach it:

```bash
openssl s_client -connect <server>:443 -servername <server> </dev/null 2>/dev/null \
  | openssl x509 -outform der | sha256sum
```

Paste the 64 hex characters (colons are fine, they are stripped) into the
profile.

The two enforcement modes require an engine with the checked trust configuration
entry point. Without it the attempt stops before connecting; it is not retried.
New profiles require verification even on older engines. Existing profiles keep
their saved policy. Only choose `No check` if you intend to accept any peer.

## 2. Secrets stay out of diagnostics (T2)

The QR URL and the MCP session key are bearer credentials: whoever has the URL
can write the profile. They are no longer written to logcat or to the in-app
log — the session is named by a counter (`#3`) and its port, nothing else. The
export masking stays as a second line of defence, not as the primary one.

Agent/MCP users: the session key is delivered by the pairing step on the
device, never by reading the log. `zigether_state` reports only whether a
window is open.

## 3. The page cannot move secrets over HTTP (T3)

The QR page can do everything except carry the hub password or a client
certificate: those fields are disabled and the request is refused on the device
side as well (an old page or a hand-made POST does not get through either).

For the case the page exists for — configuring a TV does not work with a remote
— the QR screen has an explicit switch:

> Allow sending the hub password from the phone (unencrypted HTTP, local network only)

It is off by default, it is a per-session decision, and changing it starts a new
session with a new port and token. A private address is not proof that the
Wi-Fi is trusted.

## 4. Automation hooks are debug-only (T4)

The exported launcher cannot grant itself permission. QR, diagnostic and network
test extras are ignored in release builds, including when a legacy automation
preference exists. Use the local UI instead.

Each local HTTP listener owns a bounded pool (four workers and eight pending
sockets). Overflow closes immediately without waiting for a client to read a
response. Stopping a listener also closes its queued and active sockets.

The Prometheus endpoint (port 9710) can be switched on and off from an open MCP
session with `zigether_metrics`, using the same preference as *Settings →
Metrics*. That does not add authentication to the endpoint itself: while it is
up it answers any loopback or RFC 1918 client, exactly as documented in the
listener table of the README.

## 5. Nothing is freed under a live JNI call (A1/A2/A3/A4)

* The connect watchdog no longer drops the thread reference before tearing the
  client down. A stalled `softether_connect` keeps its handle until the call
  returns; only then is the client destroyed, and a late publish from the
  abandoned attempt cannot become the live client (attempt generation).
* The data loop releases the client and the tun in both branches. With
  reconnect switched off the old code left a dead handle behind an established
  tun: the UI said ERROR while every packet still went into the dead interface
  and the next manual Connect was refused.
* Teardown never runs on the UI thread — the joins (10 s + 5 s) froze the app
  on every Disconnect.
* Routes are canonicalised before `Builder.addRoute()`. From API 24 LinkAddress
  rejects host bits, so a fallback route built from the assigned address
  (192.0.2.37/24) crash-looped the service; `/32` stays `/32`.
* UDP acceleration is refused while the engine cannot guarantee confidentiality
  and integrity per frame: the profile switch keeps its meaning, the connect
  path logs the refusal, and the tunnel uses the protected TCP channel.

## 6. Release inputs and the signing key (T5/T6/C1/C2)

* `engine-assets/<tag>.sha256` pins the four libraries **and** `softether.h`
  by digest. `scripts/fetch_engine_libs.sh` refuses to run without a reviewed
  list for the tag, cross-checks the release's own `SHA256SUMS` against it, and
  verifies that every library is the ELF machine its slot expects.
  A new engine release means `scripts/pin_engine_assets.sh <tag>` plus a review
  of the output.
* The release pipeline is four jobs: `version` (tag validation, versionCode,
  "tag is on main", clean tree), `build` (no key, unsigned APKs),
  `sign` (protected environment `release-signing`, apksigner, signer
  fingerprint compared with `EXPECTED_SIGNER_SHA256`), `publish`. A manual
  dispatch stops after `build` with unsigned artifacts.
* The version is computed once (`scripts/release_version.sh`) and passed to
  Gradle as environment values, never interpolated into a command. The tag is
  matched against a strict pattern; anything else aborts.
* `scripts/verify_apk.sh` compares versionName/versionCode/native ABIs inside
  the APK with the manifest of the release before anything is published, and
  the workflow checks the Gradle wrapper's digest.
