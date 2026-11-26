# Architecture

One engine, several thin platform hosts. The split is driven by platform rules, not
taste: on Android the "correct" shape differs from desktop systems.

## Layers

| Layer | Contains | OS-dependent |
|---|---|---|
| **Engine** | SoftEther protocol, TLS, sessions, compression, UDP accel, DHCP/ARP, tunnel logic (`softetherzig`) | no |
| **Platform host** | tunnel interface, routes, DNS, permissions, lifecycle, reconnect, log | yes |
| **UI** | profiles, status, speed, log, diagnostics, QR | yes, but the logic is shared |

The engine ↔ host boundary is the stable C API (`softether_*`). The host ↔ UI
boundary is a small contract: "connect", "disconnect", "state", "events/log".
Everything else is platform detail.

## Android: one process, two roles inside

- The tunnel is held by the app's single VPN service.
- The settings/status screens live in the same app.
- They talk directly, in-process.

Why **not** split into two apps:

1. The VPN permission is granted to the **package**; "always-on VPN" and per-app
   lists also reference the package.
2. Store review dislikes "invisible" VPN apps.
3. Double install, double signatures, double updates, and an IPC protocol to maintain.
4. Two processes cost more memory on a 1 GB-RAM TV.
5. One process can't be "UI up but service missing".

Instead the boundary is in **code**: the engine is a native library, the service is
the only place the tunnel lives, and the screens are a thin UI. There can be any
number of screens (TV / phone / tablet); the process stays one.

## macOS / Ubuntu: daemon + UI, two processes

The privileged daemon holds the tunnel (one-time authorization); a normal user app
shows the window/icon; they talk over a local channel. Reasons: route/interface
creation needs admin, the tunnel must survive UI restarts, and this is the industry
standard on desktop OSes.

## iOS / iPadOS: two processes by Apple's requirement

The system VPN extension and the app are separate processes. The "state + events"
contract must be process-independent from day one (a state file / local channel,
not shared memory).

## Rules for the code

1. The engine knows nothing about Android/iOS/desktop; platform hooks go through the
   narrow interface (logging, socket protect, clock/random if needed).
2. No shared mutable state across the process boundary, even if Android could get
   away with it.
3. Thin UI: screens read state and send commands; all logic lives in the host.
4. Do **not** split the APK into a service app + a UI app.
5. A headless build is a variant of the same app, not a second one.
6. Shared data (profiles, QR format, keys) is identical across platforms so one
   profile moves between devices.
