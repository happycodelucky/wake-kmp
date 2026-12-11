/*
 * Wake — JVM/Android UDP broadcaster (java.net).
 *
 * Shared by both the JVM desktop and Android targets — this file lives in the
 * `jvmShared` intermediate source set. `java.net.DatagramSocket` is the standard
 * JVM/Android UDP primitive (no Android API in sight); the send blocks, so it
 * runs on Dispatchers.IO (available on both, unlike Apple Kotlin/Native). Any
 * send failure is folded into WakeSendOutcome.Failed so the public API never
 * throws.
 */
package com.happycodelucky.wake.internal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

internal class JvmUdpBroadcaster : UdpBroadcaster {
    @Suppress("ReturnCount") // Guard-clause validation before opening a socket.
    override suspend fun send(packet: ByteArray, broadcastAddress: String, port: Int): WakeSendOutcome {
        val hostOrderAddress =
            parseIpv4(broadcastAddress)
                ?: return WakeSendOutcome.Failed("invalid broadcast address: $broadcastAddress")
        if (port !in MIN_UDP_PORT..MAX_UDP_PORT) {
            return WakeSendOutcome.Failed("invalid UDP port: $port (must be in $MIN_UDP_PORT..$MAX_UDP_PORT)")
        }
        val ipv4Bytes = ipv4ToBytes(hostOrderAddress)

        return withContext(Dispatchers.IO) {
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    val address = InetAddress.getByAddress(ipv4Bytes)
                    socket.send(DatagramPacket(packet, packet.size, address, port))
                }
                WakeSendOutcome.Sent
            } catch (e: CancellationException) {
                throw e
            } catch (
                // Any non-cancellation send failure folds into NetworkError.
                @Suppress("TooGenericExceptionCaught")
                e: Exception,
            ) {
                WakeSendOutcome.Failed(e.message ?: e::class.simpleName ?: "UDP send failed", e)
            }
        }
    }
}
