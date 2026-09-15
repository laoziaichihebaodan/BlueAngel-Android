package com.bluebank.blueangel.ble.sel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import timber.log.Timber

/**
 * Serialized SEL command queue.
 *
 * The firmware (sel_protocol.c) has a single TX buffer and a single RX state
 * machine, so commands must be executed strictly one-at-a-time: write a CMD
 * frame, wait for the matching ACK/NACK on the Indicate characteristic, then
 * proceed to the next command.
 *
 * This class implements an actor: callers [send] commands into a [Channel];
 * a single consumer coroutine executes them sequentially. NOTIFY frames
 * (device-initiated sensor records pushed by the firmware ble_sync module on
 * the Notify characteristic) bypass the queue and are emitted on [events].
 */
class SelProtocol(
    private val channel: SelChannel,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    /** Asynchronous device-initiated events (NOTIFY frames). */
    sealed interface SelEvent {
        /**
         * A NOTIFY frame carrying one FCB record: [recordId] is the FCB record
         * ID (firmware fcb_ids.h, see [SelCommands] RECORD_*), [timestamp] the
         * record time in unix seconds, [data] the record body (the record
         * payload with its leading timestamp stripped, as sent by the firmware).
         */
        data class Notify(val recordId: Int, val timestamp: Long, val data: ByteArray) : SelEvent {
            override fun equals(other: Any?) = other is Notify && recordId == other.recordId &&
                timestamp == other.timestamp && data.contentEquals(other.data)
            override fun hashCode() = 31 * (31 * recordId + timestamp.hashCode()) + data.contentHashCode()
        }

        /** The link dropped; all queued commands failed. */
        data object Disconnected : SelEvent
    }

    private class Envelope(
        val frame: LuxFrame,
        val result: CompletableDeferred<ByteArray>,
        val timeoutMs: Long,
    )

    private val queue = Channel<Envelope>(capacity = QUEUE_CAPACITY)

    private val _events = MutableSharedFlow<SelEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<SelEvent> = _events

    /** The command currently awaiting its ACK/NACK (at most one). */
    @Volatile
    private var pending: Envelope? = null

    private val writeLock = Mutex()

    private var started = false

    /** Start the receive loop and the queue consumer. Idempotent. */
    fun start() {
        if (started) return
        started = true
        scope.launch { collectIncoming() }
        scope.launch { consumeQueue() }
    }

    /**
     * Enqueue a command and suspend until the device answers.
     *
     * @return ACK payload after the echoed [group][cmd] bytes.
     * @throws SelNackException device rejected the command.
     * @throws SelTimeoutException no answer within [timeoutMs].
     * @throws SelDisconnectedException link lost while queued or in flight.
     */
    suspend fun send(
        group: Int,
        command: Int,
        params: ByteArray = byteArrayOf(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): ByteArray {
        val envelope = Envelope(
            frame = LuxFrame.command(group, command, params),
            result = CompletableDeferred(),
            timeoutMs = timeoutMs,
        )
        queue.send(envelope) // suspends when the queue is full -> backpressure
        return envelope.result.await()
    }

    /** Fail every queued/in-flight command and release resources. */
    fun close() {
        queue.close()
        failAll(SelDisconnectedException())
        scope.launch { _events.emit(SelEvent.Disconnected) }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private suspend fun collectIncoming() {
        try {
            channel.incoming.collect { bytes ->
                val frame = LuxFrame.parse(bytes)
                if (frame == null) {
                    Timber.w("SEL: dropping malformed frame (%d bytes)", bytes.size)
                    return@collect
                }
                dispatch(frame)
            }
        } catch (t: Throwable) {
            Timber.e(t, "SEL: receive loop failed")
            failAll(SelDisconnectedException())
        }
    }

    private fun dispatch(frame: LuxFrame) {
        when (frame.type) {
            LuxFrame.Type.ACK -> {
                val env = pending ?: run {
                    Timber.w("SEL: unexpected ACK, no pending command")
                    return
                }
                // ACK payload: [group][cmd][...data] (echo of the command).
                if (frame.payload.size < 2) {
                    Timber.w("SEL: malformed ACK payload (%d bytes)", frame.payload.size)
                    return
                }
                if (frame.group != env.frame.group || frame.command != env.frame.command) {
                    Timber.w(
                        "SEL: ACK echo mismatch (got %d/%d, expected %d/%d)",
                        frame.group, frame.command, env.frame.group, env.frame.command,
                    )
                    return
                }
                val data = if (frame.payload.size > 2) {
                    frame.payload.copyOfRange(2, frame.payload.size)
                } else {
                    byteArrayOf()
                }
                env.result.complete(data)
            }

            LuxFrame.Type.NACK -> {
                val env = pending ?: return
                val reason = frame.payload.firstOrNull()?.toInt()?.and(0xFF) ?: -1
                env.result.completeExceptionally(SelNackException(reason))
            }

            LuxFrame.Type.NOTIFY -> {
                // NOTIFY payload: [record_id][ts(4 LE)][record body]
                if (frame.payload.size < 5) {
                    Timber.w("SEL: malformed NOTIFY payload (%d bytes)", frame.payload.size)
                    return
                }
                _events.tryEmit(
                    SelEvent.Notify(
                        recordId = frame.recordId,
                        timestamp = frame.recordTimestamp,
                        data = frame.recordBody,
                    )
                )
            }

            LuxFrame.Type.CMD -> Timber.w("SEL: device sent a CMD frame, ignoring")
        }
    }

    private suspend fun consumeQueue() {
        for (envelope in queue) {
            execute(envelope)
        }
        // Channel closed: fail anything still waiting.
        failAll(SelDisconnectedException())
    }

    private suspend fun execute(envelope: Envelope) {
        if (envelope.result.isCompleted) return // already failed (e.g. disconnect)
        pending = envelope
        try {
            writeLock.withLock {
                channel.write(envelope.frame.encode())
            }
            withTimeout(envelope.timeoutMs) { envelope.result.await() }
        } catch (e: TimeoutCancellationException) {
            envelope.result.completeExceptionally(SelTimeoutException())
        } catch (t: Throwable) {
            envelope.result.completeExceptionally(
                if (t is SelException) t else SelProtocolException("write failed", t)
            )
        } finally {
            pending = null
        }
    }

    private fun failAll(error: SelException) {
        pending?.result?.completeExceptionally(error)
        pending = null
        while (true) {
            val env = queue.tryReceive().getOrNull() ?: break
            env.result.completeExceptionally(error)
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 5_000L
        const val QUEUE_CAPACITY = 32
    }
}
