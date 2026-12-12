# Changelog

Every release of Wake, newest first. Each entry is assembled from the
changesets merged since the previous release, when its release PR is opened
(`.changeset/README.md`). Releases before the changeset flow (`v0.1`,
`v1.0.0-rc.1`) are described on their GitHub Releases pages.

<!-- changesets: the Release PR workflow inserts each new release below this line. Keep it. -->

## 1.2.1 — 2026-12-12

### Fixes

#### Fix ARP safety, subprocess timeout, cancellation propagation, and input validation ([#19](https://github.com/happycodelucky/wake-kmp/pull/19))

Harden macOS sysctl ARP bounds checks, fix JVM ARP timeout/IP-matching/Windows parsing and cancellation propagation, and validate UDP ports and IPv4 broadcast addresses consistently across all targets.

- **macOS ARP (`arp.def`):** Validate `out`, `rtm_msglen`, `rtm_addrs`, address families (`AF_INET`/`AF_LINK`), and `LLADDR(sdl)` bounds inside `wake_arp_lookup`, and retry `sysctl` on `ENOMEM` if the ARP table grows concurrently.
- **JVM ARP (`JvmArpResolver`):** Drain `arp` stdout concurrently so the process timeout actually bounds hung commands and destroys the child on timeout or cancellation; match IPs as whole tokens instead of substrings (`192.168.1.1` no longer matches `192.168.1.10`); support Windows `arp -a` and hyphen-separated MACs; check the Linux `ATF_COM` (`0x2`) flag bit in `/proc/net/arp`; rethrow `CancellationException`.
- **Cross-platform validation & cancellation (`DefaultWake`, `DefaultLookup`, `JvmUdpBroadcaster`, `PosixUdpBroadcaster`, `Ipv4`):** Validate `port` (`1..65535`; port 0 could never be sent) and dotted-quad IPv4 `broadcastAddress` before opening a socket (preventing silent port truncation on Apple and empty-string loopback sends via `InetAddress.getByName("")` on JVM/Android), reject leading-zero IPv4 octets, pass canonical IPv4 strings to resolvers, and rethrow `CancellationException` in `JvmUdpBroadcaster`.
- **Stricter `broadcastAddress` on Android and JVM:** hostnames (e.g. `nas-broadcast.local`) and IPv6 literals used to be resolved and sent; `Wake.up` now fails them with `WakeException.NetworkError`. Pass a dotted-quad IPv4 address, resolving any hostname yourself first. Apple targets already required this.

#### Harden MAC parsing, Apple POSIX transport, FakeWake atomics, and Android deps ([#20](https://github.com/happycodelucky/wake-kmp/pull/20))

Enforce strict MAC separator placement, move Apple POSIX/sysctl I/O to Dispatchers.IO with EINTR/errno/short-write guards, unify FakeWake's atomic state, and drop unused kotlinx-coroutines-android.

- **Strict MAC parsing (`MacAddressParsing`):** Reject mixed, stray, leading, trailing, and mispositioned separators (e.g. `AA:BB-CC:DD-EE:FF`, `:::AABBCCDDEEFF---`) while preserving the three documented formats (colon-separated, hyphen-separated, bare 12-digit hex).
- **Apple POSIX / sysctl hardening (`PosixUdpBroadcaster`, `SysctlArpResolver`):** Run blocking POSIX/sysctl syscalls on `Dispatchers.IO` instead of `Dispatchers.Default`; capture `errno` immediately after failing syscalls; retry `sendto` on `EINTR`; verify full datagram length written; use `IntVar` for `SO_BROADCAST`; set `addr.sin_len`.
- **Testing & build hygiene (`FakeWake`, `ArpResolver`, `wake/build.gradle.kts`, `LookupMac.jvm.kt`):** Derive `FakeWake.callCount` and `wasCalled` from `_calls` (single atomic, eliminating concurrent desync); add structural `equals`/`hashCode` to `ArpLookupOutcome.Resolved`; remove the unused `kotlinx-coroutines-android` dependency from `:wake`'s `androidMain`; fix the `LookupMac.jvm.kt` KDoc snippet to avoid `mapCatching` around a suspending call.

#### Bump build toolchain and prune automated dependency-update tooling ([#24](https://github.com/happycodelucky/wake-kmp/pull/24))

Build-only toolchain refresh from kmp-template; no change to Wake's public API.

Routine toolchain sync from `kmp-template`, no public-API change:

- Kotlin 2.4.10 → 2.4.21, AGP 9.4.1 → 9.5.3, SKIE 0.10.14 → 0.10.16, Dokka
  2.2.0 → 2.3.1 (fixes CVE-2026-84939 and CVE-2026-110879), ktlint-gradle
  14.2.0 → 15.0.1, ktlint-cli 1.8.0 → 2.0.0 (moved to
  `io.github.ktlint.core:ktlint-cli`), Gradle wrapper 9.7.1 → 9.9.4,
  `jdx/mise-action` v4 → v5.
- Removed the `ben-manes-versions`, `version-catalog-update`, and
  `com.autonomousapps.dependency-analysis` plugins and their
  `mise run dependencies:*` tasks — dependency bumps are web-searched against
  the real registries (CLAUDE.md §2), and dependency-analysis's AGP-version
  advisory warning fired on every build.
- Added `.github/dependabot.yml` for passive weekly Gradle + GitHub Actions
  update PRs (labelled `no-changeset`), holding the Kotlin version ref since
  it's SKIE-bound.

## 1.2.0 — 2026-09-29

### Features

#### Swift: WakeSender, Wake.asSender() and a FakeWake for tests ([#15](https://github.com/happycodelucky/wake-kmp/pull/15))

WakeSender is now visible to Swift, with Wake.asSender() for production and a bundled Swift FakeWake (recording, scriptable KotlinResult) for tests.

Swift code can now depend on the same test seam as Kotlin:

- **`WakeSender`** is exported as a Swift protocol. `wake.up(mac:)`,
  `up(mac:broadcastAddress:)` and `up(mac:broadcastAddress:port:)` return
  `KotlinResult<KotlinUnit>`.
- **`Wake.asSender()`** is the production sender, and behaves exactly like
  `Wake.up`.
- **`FakeWake`** (Swift, in WakeKit) is a recording fake for tests. It has
  `calls`, `lastCall`, `callCount`, `wasCalled` and `reset()`, and a settable
  `result`. Subclass it and override `respond(to:)` for per-call results.

```swift
let fake = FakeWake(result: KotlinResult(failure: WakeException.NetworkError(message: "no route", cause: nil)))
await #expect(throws: WakeException.NetworkError.self) { try await fake.up(mac: "AA:BB:CC:DD:EE:FF").get() }
```

Use `FakeWake` rather than conforming to `WakeSender` by hand: SKIE renames the
protocol's requirement to `__up(mac:broadcastAddress:port:)`.

Kotlin is unaffected: `:wake-testing`'s `FakeWake` is still the Kotlin fake.

### Fixes

#### KotlinResult 1.1.0; Android compileSdk 34 floor for consumers; llms.txt in every artifact ([#17](https://github.com/happycodelucky/wake-kmp/pull/17))

Wake now depends on KotlinResult 1.1.0. The AAR asks consumers for compileSdk 34 instead of 36, and every published jar and AAR carries llms.txt + llms-full.txt for AI tools.

Dependency and packaging changes, no API change:

- **KotlinResult 1.1.0.** `wake` now depends on
  [KotlinResult 1.1.0](https://github.com/happycodelucky/kotlinresult-kmp/releases/tag/v1.1.0).
  Its API and bundled Swift helpers are unchanged. It no longer ships a
  Swift package of its own, which never affected WakeKit: Swift gets
  `KotlinResult` through WakeKit, as before.

- **Lower Android compileSdk floor.** The `wake` AAR used to declare
  `minCompileSdk` 36 (the SDK it was built with), so an app compiling against
  an older SDK failed `checkDebugAarMetadata`. It now declares **34**
  (Android 14). `minSdk` is unchanged (30).
- **llms.txt for AI tools.** Every published jar and the AAR now carry
  `llms.txt` and `llms-full.txt` under
  `META-INF/com.happycodelucky.wake/<artifactId>/`. `llms-full.txt` holds the
  module's full public API with its KDoc, for exactly the version you depend
  on. The files are namespaced, so they can't collide with another library's,
  and they sit outside `classes.jar`, so they never reach your APK.

## 1.1.0 — 2026-09-27

### Features

#### Wake.up and lookupMac return KotlinResult, a Swift-friendly kotlin.Result ([#11](https://github.com/happycodelucky/wake-kmp/pull/11))

WakeResult and MacLookupResult are replaced by Result<T> from KotlinResult (com.happycodelucky.kotlinresult): the kotlin.Result API in Kotlin, KotlinResult with try get() / Swift.Result in Swift, with failures as sealed WakeException / MacLookupException.

> **Why `minor`, although this removes public API:** `WakeResult` and
> `MacLookupResult` shipped only in 1.0.0, which nobody depends on yet, so the
> author chose a minor bump over 2.0.0.


`WakeResult` and `MacLookupResult` are gone. `Wake.up` returns `Result<Unit>` and
`lookupMac` (macOS / JVM) returns `Result<String>`, from
[KotlinResult](https://github.com/happycodelucky/kotlinresult-kmp) 1.0.1
(`com.happycodelucky.kotlinresult:kotlinresult`, brought in transitively by
`wake`). It wraps and mirrors `kotlin.Result`; Swift sees it as `KotlinResult`. A failure always holds a sealed exception:
`WakeException` or `MacLookupException`.

| Before | After |
|---|---|
| `WakeResult.Success` | `result.isSuccess` |
| `WakeResult.InvalidMacAddress(reason)` | `WakeException.InvalidMacAddress(mac)`; `message` has the reason |
| `WakeResult.NetworkError(message)` | `WakeException.NetworkError(message, cause)` |
| `MacLookupResult.Found(macAddress)` | a success holding the MAC |
| `MacLookupResult.NotInCache` | `MacLookupException.NotInCache(ip)` |
| `MacLookupResult.Error(message)` | `MacLookupException.InvalidIpAddress(ip)` or `.LookupFailed(message)` |

###### Kotlin

`Result` has `kotlin.Result`'s API and semantics, as members: `isSuccess`,
`getOrNull`, `getOrThrow`, `exceptionOrNull`, `fold`, `map`, `mapCatching`,
`recover`, `onSuccess`, `onFailure`, `getOrElse` and `getOrDefault`. Import
`com.happycodelucky.kotlinresult.Result` where you name the type; use
`toStdlibResult()` / `toResult()` to convert to and from the stdlib type.

```kotlin
// Before
when (val r = Wake.up(mac)) {
    is WakeResult.Success -> …
    is WakeResult.InvalidMacAddress -> …
    is WakeResult.NetworkError -> …
}

// After
Wake.up(mac)
    .onSuccess { … }
    .onFailure { e ->
        when (e as WakeException) {
            is WakeException.InvalidMacAddress -> …
            is WakeException.NetworkError -> …
        }
    }
```

`WakeSender.up` and `FakeWake` follow suit:
`FakeWake(result = Result.failure(WakeException.NetworkError("…")))`, with KotlinResult's `Result` imported.

###### Swift

Unwrap with `get()`. It returns on success, or throws the Kotlin exception itself
as a Swift `Error`, so you catch it by class and switch exhaustively with
`onEnum(of:)`. For a value, name its type. `result(as:)` gives a `Swift.Result`.

```swift
// Before
switch try await Wake.up(mac: mac) {
case .success: …
case let .invalidMacAddress(reason): …
case let .networkError(message): …
}

// After
do {
    try await Wake.up(mac: mac).get()
} catch let e as WakeException {
    switch onEnum(of: e) {
    case let .invalidMacAddress(x): …   // x.mac
    case let .networkError(x): …        // x.message
    }
}

let mac: String = try await lookupMac(ip: "192.168.1.42").get()   // macOS
```

If you link `wake` into your own Apple framework (KMP), also `export`
`com.happycodelucky.kotlinresult:kotlinresult` into it: KotlinResult's bundled
Swift only compiles where the type keeps its plain `KotlinResult` name.

`WakeSender` and `FakeWake` are now Kotlin-only (hidden from the framework). A
Swift test seam is your own protocol over `Wake.up(mac:)`.

## 1.0.0 — 2026-09-25

### Features

#### Ship the Swift Wake.up(mac:) API; Kotlin 2.4.10 toolchain ([#8](https://github.com/happycodelucky/wake-kmp/pull/8))

Swift callers get the documented static Wake.up(mac:); Android bytecode is pinned to Java 21; built with Kotlin 2.4.10.

The first stable release after `1.0.0-rc.1`, and the first cut by the
changeset-driven release flow.

**Swift: `Wake.up(mac:)` now exists.** The README, KDoc and CLAUDE.md have always
shown `try await Wake.up(mac: "AA:BB:CC:DD:EE:FF")`, but the Swift extension that
provides it was never compiled into `WakeKit.xcframework` (SKIE's Swift bundling
was switched off). Earlier builds only offered
`Wake.shared.up(mac:broadcastAddress:port:)`. Both now work; nothing to migrate.

```swift
switch try await Wake.up(mac: "AA:BB:CC:DD:EE:FF") {
case .success: print("magic packet sent")
case let .invalidMacAddress(reason): print("bad MAC: \(reason)")
case let .networkError(message): print("send failed: \(message)")
}
```

**Android: bytecode pinned to Java 21.** The AAR's class files followed whatever
JDK built them; they are now explicitly Java 21 (class-file major 65), the same
as the JVM target. No change for current consumers.

**Toolchain.** Built with Kotlin 2.4.10, SKIE 0.10.14, AGP 9.4.1 and Gradle 9.7.1.
The public Kotlin API is unchanged (no ABI dump diff).
