/*
 * Wake — Apple UDP broadcaster (POSIX sockets via cinterop).
 *
 * CLAUDE.md §5/§6: the platform primitive is genuinely simple here, and Ktor's
 * UDP path crashes on Apple (KTOR-6489), so we use raw POSIX sockets directly:
 * socket → setsockopt(SO_BROADCAST) → sendto → close. The socket primitives
 * come from `platform.posix`, which Kotlin/Native exposes 1:1 across iOS and
 * macOS, so this single appleMain implementation serves every Apple target.
 *
 * Two C helpers we deliberately do NOT use from cinterop:
 *   - `htons` is a macro on Darwin and cannot be bound; we compute network byte
 *     order in pure Kotlin ([portToNetworkOrder]).
 *   - `inet_pton` is not exported by `platform.posix` on Darwin (arpa/inet.h is
 *     not in the platform def's header set); we build the 32-bit address with
 *     [parseIpv4] + [hostToNetworkOrder] and assign `sin_addr.s_addr` directly.
 *
 * Verified against Kotlin 2.3.21 `platform.posix` (macos_arm64 platform def),
 * and still compiling on every Apple target with Kotlin 2.4.10:
 * socket / setsockopt / sendto / close are present, as are `sockaddr_in` with
 * `sin_family` / `sin_port` / `sin_addr` (a nested `in_addr` with `s_addr`).
 */
@file:OptIn(ExperimentalForeignApi::class)

package com.happycodelucky.wake.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.posix.AF_INET
import platform.posix.EINTR
import platform.posix.IPPROTO_UDP
import platform.posix.SOCK_DGRAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_BROADCAST
import platform.posix.close
import platform.posix.errno
import platform.posix.sendto
import platform.posix.setsockopt
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.socket

internal class PosixUdpBroadcaster : UdpBroadcaster {
    @Suppress("ReturnCount") // Guard-clause validation before entering socket memScoped block.
    override suspend fun send(packet: ByteArray, broadcastAddress: String, port: Int): WakeSendOutcome {
        val hostOrderAddress =
            parseIpv4(broadcastAddress)
                ?: return WakeSendOutcome.Failed("invalid broadcast address: $broadcastAddress")
        if (port !in MIN_UDP_PORT..MAX_UDP_PORT) {
            return WakeSendOutcome.Failed("invalid UDP port: $port (must be in $MIN_UDP_PORT..$MAX_UDP_PORT)")
        }
        val networkOrderAddress = hostToNetworkOrder(hostOrderAddress)

        return withContext(Dispatchers.IO) {
            sendDatagram(packet, networkOrderAddress, port)
        }
    }

    @Suppress("ReturnCount")
    private fun sendDatagram(packet: ByteArray, networkOrderAddress: UInt, port: Int): WakeSendOutcome =
        memScoped {
            val fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
            if (fd < 0) {
                val err = errno
                return@memScoped WakeSendOutcome.Failed("socket() failed, errno=$err")
            }
            try {
                // Enable broadcast on the socket (POSIX SO_BROADCAST takes an `int`).
                val enable = alloc<IntVar>()
                enable.value = 1
                val optResult =
                    setsockopt(
                        fd,
                        SOL_SOCKET,
                        SO_BROADCAST,
                        enable.ptr,
                        sizeOf<IntVar>().convert(),
                    )
                if (optResult != 0) {
                    val err = errno
                    return@memScoped WakeSendOutcome.Failed("setsockopt(SO_BROADCAST) failed, errno=$err")
                }

                // Destination address — fields are assigned in network byte
                // order, computed in pure Kotlin (see file header).
                val addr = alloc<sockaddr_in>()
                addr.sin_len = sizeOf<sockaddr_in>().convert()
                addr.sin_family = AF_INET.convert()
                addr.sin_port = portToNetworkOrder(port)
                addr.sin_addr.s_addr = networkOrderAddress

                sendWithRetry(fd, packet, addr)
            } finally {
                close(fd)
            }
        }

    private fun sendWithRetry(fd: Int, packet: ByteArray, addr: sockaddr_in): WakeSendOutcome {
        var sent = -1L
        var err = 0
        packet.usePinned { pinned ->
            do {
                sent =
                    sendto(
                        fd,
                        pinned.addressOf(0),
                        packet.size.convert(),
                        0,
                        addr.ptr.reinterpret<sockaddr>(),
                        sizeOf<sockaddr_in>().convert(),
                    )
                if (sent < 0) {
                    err = errno
                }
            } while (sent < 0 && err == EINTR)
        }

        return when {
            sent < 0 -> WakeSendOutcome.Failed("sendto() failed, errno=$err")
            sent != packet.size.toLong() -> WakeSendOutcome.Failed("sendto() short write: sent $sent of ${packet.size} bytes")
            else -> WakeSendOutcome.Sent
        }
    }
}
