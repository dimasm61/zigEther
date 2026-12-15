# Third-party notices

zigEther embeds the **SoftEtherZig** VPN engine as a shared library
(`libsoftether.so`, built by [dimasm61/SoftEtherZig](https://github.com/dimasm61/SoftEtherZig),
a vendored fork of devstroop/SoftEtherZig, commit `cb46381`).

The engine is licensed under the Apache License, Version 2.0. Its `LICENSE`
and `NOTICE` files are preserved in the engine repository and reproduced here.

## NOTICE (SoftEtherZig)

```
SoftEtherZig
Copyright 2025-2026 Devstroop Technologies (https://devstroop.com)

This product implements the SoftEther VPN protocol in Zig. The SoftEther VPN
protocol specification is the work of the SoftEther VPN Project
(https://www.softether.org/); this implementation is independent and shares
no source code with the original.

The WorxVPN client application that embeds this library is a separate,
proprietary product and is not covered by the Apache License 2.0 governing
this library.
```

## Modifications

The Android build of the engine in this fork carries zigEther's compatibility
patches (API 17/21 shims, build-script adjustments) — see
`patches/softetherzig-android.patch` history in the engine repository.

## License

The engine is distributed under the Apache License, Version 2.0:
https://www.apache.org/licenses/LICENSE-2.0 — a copy is also available in the
engine repository (`LICENSE`).

## CA certificate bundle

`app/src/main/assets/ca-bundle.pem` is the Mozilla CA root bundle as published
by the curl project (<https://curl.se/ca/cacert.pem>), used as the trust store
for server certificate verification. The bundle is distributed under the
Mozilla Public License 2.0; the individual certificates are subject to the
terms stated inside the file itself.
