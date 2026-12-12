---
title: Fix ARP safety, subprocess timeout, cancellation propagation, and input validation
change: patch
description: Harden macOS sysctl ARP bounds checks, fix JVM ARP timeout/IP-matching/Windows parsing and cancellation propagation, and validate UDP ports and IPv4 broadcast addresses consistently across all targets.
---

- **macOS ARP (`arp.def`):** Validate `out`, `rtm_msglen`, `rtm_addrs`, address families (`AF_INET`/`AF_LINK`), and `LLADDR(sdl)` bounds inside `wake_arp_lookup`, and retry `sysctl` on `ENOMEM` if the ARP table grows concurrently.
- **JVM ARP (`JvmArpResolver`):** Drain `arp` stdout concurrently so the process timeout actually bounds hung commands and destroys the child on timeout or cancellation; match IPs as whole tokens instead of substrings (`192.168.1.1` no longer matches `192.168.1.10`); support Windows `arp -a` and hyphen-separated MACs; check the Linux `ATF_COM` (`0x2`) flag bit in `/proc/net/arp`; rethrow `CancellationException`.
- **Cross-platform validation & cancellation (`DefaultWake`, `DefaultLookup`, `JvmUdpBroadcaster`, `PosixUdpBroadcaster`, `Ipv4`):** Validate `port` (`1..65535`; port 0 could never be sent) and dotted-quad IPv4 `broadcastAddress` before opening a socket (preventing silent port truncation on Apple and empty-string loopback sends via `InetAddress.getByName("")` on JVM/Android), reject leading-zero IPv4 octets, pass canonical IPv4 strings to resolvers, and rethrow `CancellationException` in `JvmUdpBroadcaster`.
- **Stricter `broadcastAddress` on Android and JVM:** hostnames (e.g. `nas-broadcast.local`) and IPv6 literals used to be resolved and sent; `Wake.up` now fails them with `WakeException.NetworkError`. Pass a dotted-quad IPv4 address, resolving any hostname yourself first. Apple targets already required this.
