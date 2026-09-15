package com.bluebank.blueangel.ble.sel

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue

@OptIn(ExperimentalCoroutinesApi::class)
class SelProtocolTest {

    @Test
    fun `command returns ack payload after the echoed group and command`() = runTest {
        val protocol = SelProtocol(MockSelChannel(), backgroundScope)
        protocol.start()

        val version = protocol.send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_GET_FW_VERSION)
        assertEquals("1.0.0-mock", String(version))
    }

    @Test
    fun `unknown command throws nack`() = runTest {
        val protocol = SelProtocol(MockSelChannel(), backgroundScope)
        protocol.start()

        val error = runCatching { protocol.send(0x7F, 0x7F) }.exceptionOrNull()
        assertTrue(error is SelNackException)
        assertEquals(LuxFrame.NACK_INVALID_COMMAND, (error as SelNackException).reason)
    }

    @Test
    fun `commands are executed serially in fifo order`() = runTest {
        val channel = MockSelChannel()
        val executionOrder = ConcurrentLinkedQueue<Int>()
        // Record the order in which the mock actually processes commands.
        repeat(8) { i ->
            channel.respondWith(0x10, i) {
                executionOrder.add(i)
                byteArrayOf(i.toByte())
            }
        }
        val protocol = SelProtocol(channel, backgroundScope)
        protocol.start()

        // Fire 8 commands concurrently; the queue must serialize them.
        val results = (0 until 8).map { i ->
            async { protocol.send(0x10, i) }
        }.awaitAll()

        assertEquals((0 until 8).toList(), executionOrder.toList())
        results.forEachIndexed { i, data -> assertEquals(i.toByte(), data[0]) }
    }

    @Test
    fun `notify frames are emitted as record events without blocking the queue`() = runTest {
        val channel = MockSelChannel()
        val protocol = SelProtocol(channel, backgroundScope)
        protocol.start()

        // Subscribe first (first() suspends until the event arrives).
        val received = async { protocol.events.first() }
        advanceUntilIdle() // let the subscriber start

        channel.emitRecord(recordId = SelCommands.RECORD_WEAR_EVENT, timestamp = 1000, body = byteArrayOf(1))
        advanceUntilIdle() // deliver the frame

        val event = received.await() as SelProtocol.SelEvent.Notify
        assertEquals(SelCommands.RECORD_WEAR_EVENT, event.recordId)
        assertEquals(1000L, event.timestamp)
        assertEquals(1, event.data[0].toInt())
    }

    @Test
    fun `close fails pending and queued commands`() = runTest {
        val channel = MockSelChannel()
        // A command that never answers.
        channel.respondWith(0x20, 0x00) { throw SelDisconnectedException() }
        val protocol = SelProtocol(channel, backgroundScope)
        protocol.start()

        val hanging = async { runCatching { protocol.send(0x20, 0x00, timeoutMs = 60_000) } }
        advanceUntilIdle()
        protocol.close()
        advanceUntilIdle()

        assertTrue(hanging.await().exceptionOrNull() is SelException)
    }
}
