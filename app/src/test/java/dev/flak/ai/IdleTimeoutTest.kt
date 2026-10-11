package dev.flak.ai

import dev.flak.ai.domain.idleTimeout
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The stream's idle timeout hands on every event before the failure that follows it. `Flow.timeout` lost
 * such an event now and then: a provider error frame right after the first chunk cancelled the collector
 * before the chunk was handed on, the received text vanished and the fallback model was asked as if nothing
 * had arrived (AgentFallbackTest, 4 of 25 runs).
 */
class IdleTimeoutTest {
    private class ProviderError : Exception("502 upstream overloaded")

    private fun chunkThenError(): Flow<String> = flow { emit("chunk"); throw ProviderError() }

    @Test fun anEventBeforeAFailureIsAlwaysHandedOnFirst() = runBlocking {
        repeat(500) { run ->
            val got = mutableListOf<String>()
            // The collector suspends on each event, as the engine's does (a Room write).
            val failure = runCatching { chunkThenError().idleTimeout(10.seconds).collect { got += it; yield() } }.exceptionOrNull()
            assertEquals("run $run", listOf("chunk"), got)
            assertTrue("run $run: the provider's own failure, not a cancellation: $failure", failure is ProviderError)
        }
    }

    @Test fun aSilentStreamStillTimesOut() = runBlocking {
        val failure = runCatching { flow<String> { awaitCancellation() }.idleTimeout(50.milliseconds).collect {} }.exceptionOrNull()
        assertTrue("$failure", failure is TimeoutCancellationException)
    }

    @Test fun eventsArriveInOrderAndTheStreamCompletes() = runBlocking {
        val got = mutableListOf<Int>()
        flow { repeat(100) { emit(it) } }.idleTimeout(1.seconds).collect { got += it }
        assertEquals((0 until 100).toList(), got)
    }
}
