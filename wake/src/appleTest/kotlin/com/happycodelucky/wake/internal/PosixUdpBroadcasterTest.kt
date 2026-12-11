@file:OptIn(ExperimentalForeignApi::class)

package com.happycodelucky.wake.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.test.runTest
import platform.posix.AF_INET
import platform.posix.IPPROTO_UDP
import platform.posix.SOCK_DGRAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_RCVTIMEO
import platform.posix.bind
import platform.posix.close
import platform.posix.getsockname
import platform.posix.recvfrom
import platform.posix.setsockopt
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.timeval
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Live loopback verification of [PosixUdpBroadcaster] on Apple targets
 * (`macosArm64Test` and `iosSimulatorArm64Test`), mirroring
 * `JvmUdpBroadcasterTest`.
 */
class PosixUdpBroadcasterTest {
    @Test
    fun send_delivers_the_exact_packet_to_a_loopback_receiver() =
        runTest {
            val packet =
                buildMagicPacket(
                    byteArrayOf(
                        0xAA.toByte(),
                        0xBB.toByte(),
                        0xCC.toByte(),
                        0xDD.toByte(),
                        0xEE.toByte(),
                        0xFF.toByte(),
                    ),
                )

            withLoopbackReceiver { fd, port ->
                val outcome = PosixUdpBroadcaster().send(packet, "127.0.0.1", port)
                assertEquals(WakeSendOutcome.Sent, outcome)

                val received = receiveDatagram(fd)
                assertEquals(MAGIC_PACKET_LENGTH, received.size)
                assertContentEquals(packet, received)
            }
        }

    @Test
    fun invalid_address_and_port_return_Failed() =
        runTest {
            val packet = buildMagicPacket(ByteArray(MAC_LENGTH) { 0xFF.toByte() })
            val broadcaster = PosixUdpBroadcaster()

            assertIs<WakeSendOutcome.Failed>(broadcaster.send(packet, "", 9))
            assertIs<WakeSendOutcome.Failed>(broadcaster.send(packet, "not-an-ip", 9))
            assertIs<WakeSendOutcome.Failed>(broadcaster.send(packet, "127.0.0.1", -1))
            assertIs<WakeSendOutcome.Failed>(broadcaster.send(packet, "127.0.0.1", 65536))
        }

    @Test
    fun full_wake_through_performWake_succeeds_over_loopback() =
        runTest {
            withLoopbackReceiver { fd, port ->
                val result =
                    performWake(
                        broadcaster = PosixUdpBroadcaster(),
                        mac = "AABBCCDDEEFF",
                        broadcastAddress = "127.0.0.1",
                        port = port,
                    )

                assertTrue(result.isSuccess)
                val received = receiveDatagram(fd)
                assertEquals(MAGIC_PACKET_LENGTH, received.size)
                assertEquals(0xFF.toByte(), received[0])
            }
        }

    private suspend fun withLoopbackReceiver(block: suspend (fd: Int, port: Int) -> Unit) {
        val fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
        assertTrue(fd >= 0, "failed to create loopback receiver socket")
        try {
            val port =
                memScoped {
                    val timeout = alloc<timeval>()
                    timeout.tv_sec = 2
                    timeout.tv_usec = 0
                    assertEquals(
                        0,
                        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, timeout.ptr, sizeOf<timeval>().convert()),
                    )

                    val bindAddr = alloc<sockaddr_in>()
                    bindAddr.sin_len = sizeOf<sockaddr_in>().convert()
                    bindAddr.sin_family = AF_INET.convert()
                    bindAddr.sin_port = 0u
                    bindAddr.sin_addr.s_addr = hostToNetworkOrder(checkNotNull(parseIpv4("127.0.0.1")))
                    assertEquals(
                        0,
                        bind(fd, bindAddr.ptr.reinterpret<sockaddr>(), sizeOf<sockaddr_in>().convert()),
                    )

                    val bound = alloc<sockaddr_in>()
                    val len = alloc<socklen_tVar>()
                    len.value = sizeOf<sockaddr_in>().convert()
                    assertEquals(
                        0,
                        getsockname(fd, bound.ptr.reinterpret<sockaddr>(), len.ptr),
                    )
                    portToNetworkOrder(bound.sin_port.toInt()).toInt()
                }
            block(fd, port)
        } finally {
            close(fd)
        }
    }

    private fun receiveDatagram(fd: Int): ByteArray {
        val buffer = ByteArray(256)
        val count =
            buffer.usePinned { pinned ->
                recvfrom(fd, pinned.addressOf(0), buffer.size.convert(), 0, null, null)
            }
        assertTrue(count > 0, "expected datagram on loopback receiver, got $count")
        return buffer.copyOf(count.toInt())
    }
}
