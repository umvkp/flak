package dev.flak.ai.domain.context

import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Raised by every clear of persistent context («Очистити пам'ять і контекст», «Видалити всі чати»,
 * «Очистити Web Learning»). Background work that read a conversation before a clear (memory
 * extraction, summary refresh, Web Learning, the after-answer state write) checks it before writing
 * and writes nothing once it changed: such work saved an old chat's quarrel again after a clear, and
 * a new chat knew it.
 */
@Singleton
class ContextGeneration @Inject constructor() {
    private val value = AtomicLong()

    fun current(): Long = value.get()

    fun bump() { value.incrementAndGet() }
}
