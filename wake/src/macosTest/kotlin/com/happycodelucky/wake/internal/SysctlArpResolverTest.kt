package com.happycodelucky.wake.internal

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertIs

/**
 * Exercises [SysctlArpResolver] and its `arp.def` C shim (`wake_arp_lookup`) on
 * macOS arm64.
 */
class SysctlArpResolverTest {
    @Test
    fun invalid_ip_returns_Failed() =
        runTest {
            assertIs<ArpLookupOutcome.Failed>(SysctlArpResolver().resolve("not-an-ip"))
            assertIs<ArpLookupOutcome.Failed>(SysctlArpResolver().resolve("192.168.01.1"))
        }

    @Test
    fun unroutable_test_net_ip_walks_sysctl_table_and_returns_NotFound() =
        runTest {
            // RFC 5737 TEST-NET-1 documentation IP — never present in a LAN ARP table,
            // exercising the full sysctl routing-table walk in wake_arp_lookup.
            val outcome = SysctlArpResolver().resolve("192.0.2.1")
            assertIs<ArpLookupOutcome.NotFound>(outcome)
        }
}
