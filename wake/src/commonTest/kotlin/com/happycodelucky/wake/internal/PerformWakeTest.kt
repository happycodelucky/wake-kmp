package com.happycodelucky.wake.internal

import com.happycodelucky.wake.DEFAULT_BROADCAST_ADDRESS
import com.happycodelucky.wake.DEFAULT_WAKE_PORT
import com.happycodelucky.wake.WakeException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * White-box test of [performWake]'s orchestration. Uses an in-test recording
 * [UdpBroadcaster] (visible because it is `internal` to `:wake` and this is the
 * `:wake` test source set) to assert the parse → build → broadcast → map chain
 * without opening a real socket.
 *
 * This is the library's own coverage of the send seam. The public
 * [com.happycodelucky.wake.Wake.up] entry point simply calls [performWake] with
 * the platform broadcaster, so once this passes and `defaultBroadcaster()`
 * returns the right platform send, the static call is covered too. The
 * consumer-facing black-box fake is `FakeWake` in `:wake-testing`, which records
 * against the public [com.happycodelucky.wake.WakeSender] seam.
 */
class PerformWakeTest {
    /** Records the last send and returns a programmable outcome. */
    private class RecordingBroadcaster(private val outcome: WakeSendOutcome = WakeSendOutcome.Sent) : UdpBroadcaster {
        var sentPacket: ByteArray? = null
        var sentAddress: String? = null
        var sentPort: Int? = null
        var sendCount: Int = 0

        override suspend fun send(packet: ByteArray, broadcastAddress: String, port: Int): WakeSendOutcome {
            sendCount++
            sentPacket = packet
            sentAddress = broadcastAddress
            sentPort = port
            return outcome
        }
    }

    @Test
    fun valid_mac_builds_packet_and_succeeds() =
        runTest {
            val broadcaster = RecordingBroadcaster()

            val result =
                performWake(
                    broadcaster = broadcaster,
                    mac = "AA:BB:CC:DD:EE:FF",
                    broadcastAddress = DEFAULT_BROADCAST_ADDRESS,
                    port = DEFAULT_WAKE_PORT,
                )

            assertTrue(result.isSuccess)
            assertEquals(1, broadcaster.sendCount)
            assertEquals(MAGIC_PACKET_LENGTH, broadcaster.sentPacket?.size)
            // The packet is the real magic packet for the parsed MAC.
            val expectedPacket =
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
            assertContentEquals(expectedPacket, broadcaster.sentPacket)
        }

    @Test
    fun library_defaults_pass_through_to_the_broadcaster() =
        runTest {
            val broadcaster = RecordingBroadcaster()

            performWake(
                broadcaster = broadcaster,
                mac = "AABBCCDDEEFF",
                broadcastAddress = DEFAULT_BROADCAST_ADDRESS,
                port = DEFAULT_WAKE_PORT,
            )

            assertEquals(DEFAULT_BROADCAST_ADDRESS, broadcaster.sentAddress)
            assertEquals(DEFAULT_WAKE_PORT, broadcaster.sentPort)
        }

    @Test
    fun explicit_address_and_port_pass_through() =
        runTest {
            val broadcaster = RecordingBroadcaster()

            performWake(
                broadcaster = broadcaster,
                mac = "AABBCCDDEEFF",
                broadcastAddress = "192.168.1.255",
                port = 7,
            )

            assertEquals("192.168.1.255", broadcaster.sentAddress)
            assertEquals(7, broadcaster.sentPort)
        }

    @Test
    fun invalid_mac_fails_with_InvalidMacAddress_and_never_sends() =
        runTest {
            val broadcaster = RecordingBroadcaster()

            val result =
                performWake(
                    broadcaster = broadcaster,
                    mac = "not-a-mac",
                    broadcastAddress = DEFAULT_BROADCAST_ADDRESS,
                    port = DEFAULT_WAKE_PORT,
                )

            val error = assertIs<WakeException.InvalidMacAddress>(result.exceptionOrNull())
            assertEquals("not-a-mac", error.mac)
            assertEquals(0, broadcaster.sendCount)
            assertNull(broadcaster.sentPacket)
        }

    @Test
    fun broadcaster_failure_fails_with_NetworkError() =
        runTest {
            val cause = IllegalStateException("boom")
            val broadcaster = RecordingBroadcaster(WakeSendOutcome.Failed("sendto errno=49", cause))

            val result =
                performWake(
                    broadcaster = broadcaster,
                    mac = "AA:BB:CC:DD:EE:FF",
                    broadcastAddress = DEFAULT_BROADCAST_ADDRESS,
                    port = DEFAULT_WAKE_PORT,
                )

            val error = assertIs<WakeException.NetworkError>(result.exceptionOrNull())
            assertEquals("sendto errno=49", error.message)
            assertSame(cause, error.cause)
        }

    @Test
    fun cancellation_propagates_instead_of_becoming_a_failure() =
        runTest {
            // A send that suspends until cancelled, like a real socket op would.
            var sendEntered = false
            val suspendingBroadcaster =
                object : UdpBroadcaster {
                    override suspend fun send(packet: ByteArray, broadcastAddress: String, port: Int): WakeSendOutcome {
                        sendEntered = true
                        awaitCancellation()
                    }
                }
            var returned: Result<Unit>? = null

            val job =
                launch {
                    returned =
                        performWake(
                            broadcaster = suspendingBroadcaster,
                            mac = "AA:BB:CC:DD:EE:FF",
                            broadcastAddress = DEFAULT_BROADCAST_ADDRESS,
                            port = DEFAULT_WAKE_PORT,
                        )
                }
            yield() // let the launched wake start and suspend in the send
            assertTrue(sendEntered, "the wake must be suspended in the send when cancelled")
            job.cancelAndJoin()

            // Cancelled, not "completed with a failed result": structured
            // concurrency (and SKIE's Swift CancellationError) depend on it.
            assertTrue(job.isCancelled)
            assertNull(returned)
            assertFalse(job.isActive)
        }

    @Test
    fun invalid_broadcast_address_fails_with_NetworkError_and_never_sends() =
        runTest {
            for (bad in listOf("", "   ", "999.1.1.1", "example.com", "192.168.01.255")) {
                val broadcaster = RecordingBroadcaster()
                val result =
                    performWake(
                        broadcaster = broadcaster,
                        mac = "AA:BB:CC:DD:EE:FF",
                        broadcastAddress = bad,
                        port = DEFAULT_WAKE_PORT,
                    )

                assertIs<WakeException.NetworkError>(result.exceptionOrNull(), "expected NetworkError for \"$bad\"")
                assertEquals(0, broadcaster.sendCount, "broadcaster must not be invoked for \"$bad\"")
            }
        }

    @Test
    fun out_of_range_port_fails_with_NetworkError_and_never_sends() =
        runTest {
            for (badPort in listOf(-1, -100, 0, 65536, 70000)) {
                val broadcaster = RecordingBroadcaster()
                val result =
                    performWake(
                        broadcaster = broadcaster,
                        mac = "AA:BB:CC:DD:EE:FF",
                        broadcastAddress = DEFAULT_BROADCAST_ADDRESS,
                        port = badPort,
                    )

                assertIs<WakeException.NetworkError>(result.exceptionOrNull(), "expected NetworkError for port $badPort")
                assertEquals(0, broadcaster.sendCount, "broadcaster must not be invoked for port $badPort")
            }
        }

    @Test
    fun boundary_ports_and_padded_broadcast_address_are_canonicalized() =
        runTest {
            for (validPort in listOf(1, 65535)) {
                val broadcaster = RecordingBroadcaster()
                val result =
                    performWake(
                        broadcaster = broadcaster,
                        mac = "AA:BB:CC:DD:EE:FF",
                        broadcastAddress = "  192.168.1.255  ",
                        port = validPort,
                    )

                assertTrue(result.isSuccess)
                assertEquals("192.168.1.255", broadcaster.sentAddress)
                assertEquals(validPort, broadcaster.sentPort)
            }
        }
}
