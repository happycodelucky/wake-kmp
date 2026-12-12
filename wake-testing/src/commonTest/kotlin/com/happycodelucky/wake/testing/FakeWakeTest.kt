package com.happycodelucky.wake.testing

import com.happycodelucky.kotlinresult.Result
import com.happycodelucky.wake.DEFAULT_BROADCAST_ADDRESS
import com.happycodelucky.wake.DEFAULT_WAKE_PORT
import com.happycodelucky.wake.WakeException
import com.happycodelucky.wake.WakeSender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FakeWakeTest {
    @Test
    fun defaults_to_success_and_records_the_call() =
        runTest {
            val fake = FakeWake()

            val result = fake.up("AA:BB:CC:DD:EE:FF")

            assertTrue(result.isSuccess)
            assertTrue(fake.wasCalled)
            assertEquals(1, fake.callCount)
            assertEquals("AA:BB:CC:DD:EE:FF", fake.lastCall?.mac)
            assertEquals(DEFAULT_BROADCAST_ADDRESS, fake.lastCall?.broadcastAddress)
            assertEquals(DEFAULT_WAKE_PORT, fake.lastCall?.port)
        }

    @Test
    fun returns_the_programmed_result() =
        runTest {
            val fake = FakeWake(result = Result.failure(WakeException.NetworkError("no route to host")))

            val result = fake.up("AABBCCDDEEFF")

            val error = assertIs<WakeException.NetworkError>(result.exceptionOrNull())
            assertEquals("no route to host", error.message)
        }

    @Test
    fun records_every_call_in_order() =
        runTest {
            val fake = FakeWake()

            fake.up("AA:BB:CC:DD:EE:01", broadcastAddress = "192.168.1.255", port = 7)
            fake.up("AA:BB:CC:DD:EE:02")

            assertEquals(2, fake.callCount)
            assertEquals(
                listOf(
                    WakeCall("AA:BB:CC:DD:EE:01", "192.168.1.255", 7),
                    WakeCall("AA:BB:CC:DD:EE:02", DEFAULT_BROADCAST_ADDRESS, DEFAULT_WAKE_PORT),
                ),
                fake.calls,
            )
        }

    @Test
    fun starts_empty() {
        val fake = FakeWake()
        assertFalse(fake.wasCalled)
        assertEquals(0, fake.callCount)
        assertNull(fake.lastCall)
        assertTrue(fake.calls.isEmpty())
    }

    @Test
    fun reset_clears_recorded_calls() =
        runTest {
            val fake = FakeWake()
            fake.up("AABBCCDDEEFF")

            fake.reset()

            assertFalse(fake.wasCalled)
            assertEquals(0, fake.callCount)
            assertNull(fake.lastCall)
        }

    @Test
    fun is_injectable_as_a_WakeSender() =
        runTest {
            // The point of the new shape: a feature depends on WakeSender and
            // the fake satisfies it, so it can be injected by constructor.
            val sender: WakeSender = FakeWake()

            val result = sender.up("AA:BB:CC:DD:EE:FF")

            assertTrue(result.isSuccess)
        }

    @Test
    fun callCount_and_calls_stay_consistent_under_concurrent_updates() =
        runTest {
            val fake = FakeWake()
            val jobs =
                List(50) { index ->
                    launch(Dispatchers.Default) {
                        val hex = index.toString(16).padStart(2, '0').uppercase()
                        fake.up("AA:BB:CC:DD:EE:$hex")
                    }
                }
            jobs.joinAll()

            assertEquals(50, fake.callCount)
            assertEquals(50, fake.calls.size)
            assertTrue(fake.wasCalled)
        }
}
