---
title: Harden MAC parsing, Apple POSIX transport, FakeWake atomics, and Android deps
change: patch
description: Enforce strict MAC separator placement, move Apple POSIX/sysctl I/O to Dispatchers.IO with EINTR/errno/short-write guards, unify FakeWake's atomic state, and drop unused kotlinx-coroutines-android.
---

- **Strict MAC parsing (`MacAddressParsing`):** Reject mixed, stray, leading, trailing, and mispositioned separators (e.g. `AA:BB-CC:DD-EE:FF`, `:::AABBCCDDEEFF---`) while preserving the three documented formats (colon-separated, hyphen-separated, bare 12-digit hex).
- **Apple POSIX / sysctl hardening (`PosixUdpBroadcaster`, `SysctlArpResolver`):** Run blocking POSIX/sysctl syscalls on `Dispatchers.IO` instead of `Dispatchers.Default`; capture `errno` immediately after failing syscalls; retry `sendto` on `EINTR`; verify full datagram length written; use `IntVar` for `SO_BROADCAST`; set `addr.sin_len`.
- **Testing & build hygiene (`FakeWake`, `ArpResolver`, `wake/build.gradle.kts`, `LookupMac.jvm.kt`):** Derive `FakeWake.callCount` and `wasCalled` from `_calls` (single atomic, eliminating concurrent desync); add structural `equals`/`hashCode` to `ArpLookupOutcome.Resolved`; remove the unused `kotlinx-coroutines-android` dependency from `:wake`'s `androidMain`; fix the `LookupMac.jvm.kt` KDoc snippet to avoid `mapCatching` around a suspending call.
