package com.happycodelucky.wake.internal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Hermetic tests of the JVM ARP resolver's pure text parsers. Feeds sample
 * `/proc/net/arp` and `arp`-command output directly to [parseProcNetArp] /
 * [parseArpCommandOutput] — no real ARP cache, no subprocess — so the suite is
 * deterministic on any host (Linux CI, macOS dev box, Android host JVM).
 *
 * Lives in `jvmTest` (not `jvmSharedTest`): the resolver is `jvmMain`-only, since
 * Android cannot read the ARP cache.
 */
class JvmArpResolverTest {
    private val expectedMac =
        byteArrayOf(
            0xAA.toByte(),
            0xBB.toByte(),
            0xCC.toByte(),
            0xDD.toByte(),
            0xEE.toByte(),
            0xFF.toByte(),
        )

    // --- /proc/net/arp (Linux) ------------------------------------------------

    @Test
    fun parses_proc_net_arp_row() {
        val content =
            """
            IP address       HW type     Flags       HW address            Mask     Device
            192.168.1.5      0x1         0x2         aa:bb:cc:dd:ee:ff     *        eth0
            """.trimIndent()

        val outcome = parseProcNetArp(content, "192.168.1.5")

        val resolved = assertIs<ArpLookupOutcome.Resolved>(outcome)
        assertContentEquals(expectedMac, resolved.mac)
    }

    @Test
    fun proc_net_arp_incomplete_flag_is_NotFound() {
        // Flags 0x0 => entry exists but is incomplete (no MAC resolved yet).
        val content =
            """
            IP address       HW type     Flags       HW address            Mask     Device
            192.168.1.9      0x1         0x0         00:00:00:00:00:00     *        eth0
            """.trimIndent()

        assertIs<ArpLookupOutcome.NotFound>(parseProcNetArp(content, "192.168.1.9"))
    }

    @Test
    fun proc_net_arp_missing_ip_is_NotFound() {
        val content =
            """
            IP address       HW type     Flags       HW address            Mask     Device
            192.168.1.5      0x1         0x2         aa:bb:cc:dd:ee:ff     *        eth0
            """.trimIndent()

        assertIs<ArpLookupOutcome.NotFound>(parseProcNetArp(content, "10.0.0.99"))
    }

    @Test
    fun proc_net_arp_picks_the_matching_row() {
        val content =
            """
            IP address       HW type     Flags       HW address            Mask     Device
            192.168.1.5      0x1         0x2         11:22:33:44:55:66     *        eth0
            192.168.1.6      0x1         0x2         aa:bb:cc:dd:ee:ff     *        eth0
            """.trimIndent()

        val resolved = assertIs<ArpLookupOutcome.Resolved>(parseProcNetArp(content, "192.168.1.6"))
        assertContentEquals(expectedMac, resolved.mac)
    }

    // --- arp command (macOS / Linux) -----------------------------------------

    @Test
    fun parses_macos_arp_output() {
        val output = "? (192.168.1.5) at aa:bb:cc:dd:ee:ff on en0 ifscope [ethernet]"

        val resolved = assertIs<ArpLookupOutcome.Resolved>(parseArpCommandOutput(output, "192.168.1.5"))
        assertContentEquals(expectedMac, resolved.mac)
    }

    @Test
    fun parses_macos_arp_short_octets_with_zero_pad() {
        // BSD arp can emit non-zero-padded octets; they must normalize to bytes.
        val output = "? (192.168.1.5) at 1:2:3:4:5:6 on en0 ifscope [ethernet]"

        val resolved = assertIs<ArpLookupOutcome.Resolved>(parseArpCommandOutput(output, "192.168.1.5"))
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5, 6), resolved.mac)
    }

    @Test
    fun parses_linux_arp_n_output() {
        val output = "192.168.1.5              ether   aa:bb:cc:dd:ee:ff   C                     eth0"

        val resolved = assertIs<ArpLookupOutcome.Resolved>(parseArpCommandOutput(output, "192.168.1.5"))
        assertContentEquals(expectedMac, resolved.mac)
    }

    @Test
    fun macos_no_entry_is_NotFound() {
        val output = "192.168.1.5 (192.168.1.5) -- no entry"

        assertIs<ArpLookupOutcome.NotFound>(parseArpCommandOutput(output, "192.168.1.5"))
    }

    @Test
    fun linux_incomplete_is_NotFound() {
        val output = "192.168.1.5              (incomplete)                              eth0"

        assertIs<ArpLookupOutcome.NotFound>(parseArpCommandOutput(output, "192.168.1.5"))
    }

    @Test
    fun arp_output_without_matching_ip_is_NotFound() {
        val output = "? (192.168.1.99) at aa:bb:cc:dd:ee:ff on en0 ifscope [ethernet]"

        assertIs<ArpLookupOutcome.NotFound>(parseArpCommandOutput(output, "192.168.1.5"))
    }

    @Test
    fun arp_output_does_not_match_prefix_colliding_ip() {
        val output =
            """
            ? (192.168.1.10) at 11:22:33:44:55:66 on en0 ifscope [ethernet]
            ? (192.168.1.100) at 66:55:44:33:22:11 on en0 ifscope [ethernet]
            """.trimIndent()

        assertIs<ArpLookupOutcome.NotFound>(parseArpCommandOutput(output, "192.168.1.1"))
    }

    @Test
    fun arp_output_picks_exact_ip_even_when_prefix_collision_appears_first() {
        val output =
            """
            ? (192.168.1.10) at 11:22:33:44:55:66 on en0 ifscope [ethernet]
            ? (192.168.1.1) at aa:bb:cc:dd:ee:ff on en0 ifscope [ethernet]
            """.trimIndent()

        val resolved = assertIs<ArpLookupOutcome.Resolved>(parseArpCommandOutput(output, "192.168.1.1"))
        assertContentEquals(expectedMac, resolved.mac)
    }

    @Test
    fun parses_windows_arp_a_output_with_hyphen_mac() {
        val output =
            """
            Interface: 192.168.1.2 --- 0x6
              Internet Address      Physical Address      Type
              192.168.1.5           aa-bb-cc-dd-ee-ff     dynamic
            """.trimIndent()

        val resolved = assertIs<ArpLookupOutcome.Resolved>(parseArpCommandOutput(output, "192.168.1.5"))
        assertContentEquals(expectedMac, resolved.mac)
    }

    @Test
    fun arp_command_uses_dash_a_on_windows_and_dash_n_elsewhere() {
        assertEquals(listOf("arp", "-a", "192.168.1.5"), arpCommandForOs("Windows 11", "192.168.1.5"))
        assertEquals(listOf("arp", "-n", "192.168.1.5"), arpCommandForOs("Mac OS X", "192.168.1.5"))
        assertEquals(listOf("arp", "-n", "192.168.1.5"), arpCommandForOs("Linux", "192.168.1.5"))
    }

    @Test
    fun proc_net_arp_checks_complete_flag_bit() {
        val content =
            """
            IP address       HW type     Flags       HW address            Mask     Device
            192.168.1.5      0x1         0x6         aa:bb:cc:dd:ee:ff     *        eth0
            192.168.1.6      0x1         0x4         11:22:33:44:55:66     *        eth0
            """.trimIndent()

        val permComplete = assertIs<ArpLookupOutcome.Resolved>(parseProcNetArp(content, "192.168.1.5"))
        assertContentEquals(expectedMac, permComplete.mac)
        assertIs<ArpLookupOutcome.NotFound>(parseProcNetArp(content, "192.168.1.6"))
    }

    @Test
    fun hung_arp_command_times_out_and_returns_Failed() =
        runTest {
            val resolver =
                JvmArpResolver(
                    procArpPath = "/nonexistent/proc/net/arp",
                    commandTimeoutMillis = 150L,
                    commandBuilder = { listOf("sleep", "5") },
                )

            val outcome = resolver.resolve("192.168.1.5")

            val failed = assertIs<ArpLookupOutcome.Failed>(outcome)
            assertTrue(failed.message.contains("timed out", ignoreCase = true))
        }

    @Test
    fun cancelling_arp_command_propagates_cancellation() =
        runTest {
            val started = CompletableDeferred<Unit>()
            val resolver =
                JvmArpResolver(
                    procArpPath = "/nonexistent/proc/net/arp",
                    commandTimeoutMillis = 5_000L,
                    commandBuilder = {
                        started.complete(Unit)
                        listOf("sleep", "5")
                    },
                )
            var outcome: ArpLookupOutcome? = null

            val job = launch(Dispatchers.Default) { outcome = resolver.resolve("192.168.1.5") }
            withContext(Dispatchers.Default) { started.await() }
            job.cancelAndJoin()

            assertTrue(job.isCancelled)
            assertEquals(null, outcome)
        }

    @Test
    fun failed_output_read_is_Unreadable() {
        val output = CompletableFuture<String>().apply { completeExceptionally(IOException("stream closed")) }

        val unreadable = assertIs<ArpCommandOutcome.Unreadable>(awaitArpOutput(output))
        assertTrue("stream closed" in unreadable.reason)
    }

    @Test
    fun unfinished_output_read_is_Unreadable() {
        assertIs<ArpCommandOutcome.Unreadable>(awaitArpOutput(CompletableFuture(), timeoutMillis = 10L))
    }

    @Test
    fun arp_output_held_open_after_exit_neither_hangs_nor_resolves() =
        runTest {
            val resolver =
                JvmArpResolver(
                    procArpPath = "/nonexistent/proc/net/arp",
                    // The background child inherits stdout and keeps the pipe open after the shell exits.
                    commandBuilder = { listOf("sh", "-c", "sleep 2 & exit 0") },
                )

            // When a child exits, the JDK drains and closes its stdout pipe unless a read is already
            // blocked on it. Whether the reader thread gets there first is a race, so a pipe held open
            // by a descendant gives Failed (read timed out) or NotFound (drained to EOF) — Linux CI saw
            // both. What must hold either way: the lookup returns long before the descendant exits.
            val start = TimeSource.Monotonic.markNow()
            val outcome = resolver.resolve("192.168.1.5")

            assertTrue(start.elapsedNow() < 1500.milliseconds, "lookup waited on the held-open pipe")
            assertTrue(outcome is ArpLookupOutcome.Failed || outcome is ArpLookupOutcome.NotFound, "unexpected $outcome")
        }

    @Test
    fun incomplete_row_does_not_hide_a_later_complete_one() {
        val proc =
            """
            IP address       HW type     Flags       HW address            Mask     Device
            192.168.1.5      0x1         0x0         00:00:00:00:00:00     *        wlan0
            192.168.1.5      0x1         0x2         aa:bb:cc:dd:ee:ff     *        eth0
            """.trimIndent()
        val command =
            """
            ? (192.168.1.5) at (incomplete) on en0 ifscope [ethernet]
            ? (192.168.1.5) at aa:bb:cc:dd:ee:ff on en1 ifscope [ethernet]
            """.trimIndent()

        assertContentEquals(expectedMac, assertIs<ArpLookupOutcome.Resolved>(parseProcNetArp(proc, "192.168.1.5")).mac)
        assertContentEquals(expectedMac, assertIs<ArpLookupOutcome.Resolved>(parseArpCommandOutput(command, "192.168.1.5")).mac)
    }
}
