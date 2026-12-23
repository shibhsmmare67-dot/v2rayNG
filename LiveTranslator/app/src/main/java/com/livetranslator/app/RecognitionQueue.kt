package com.livetranslator.app

/**
 * Hands audio from the listening thread to the recognising thread so that captions stay current:
 * only the newest unfinished sentence is kept, and finished sentences are capped.
 */
class RecognitionQueue(private val nanoTime: () -> Long = System::nanoTime) {
    private val lock = Object()
    private val finals = ArrayDeque<Utterance>()
    private var partial: Utterance? = null
    private var busySince: Long? = null
    private var restUntil = Long.MIN_VALUE

    /** True when a partial sentence would be recognised at once rather than wait and go stale. */
    fun isIdle(): Boolean = synchronized(lock) {
        busySince == null && finals.isEmpty() && partial == null && nanoTime() >= restUntil
    }

    /** Whether finished sentences are waiting, so that the current one should not take long. */
    fun hasFinals(): Boolean = synchronized(lock) { finals.isNotEmpty() }

    fun put(utterance: Utterance) = synchronized(lock) {
        if (utterance.isFinal) {
            partial = null
            // Far behind: skipping the oldest sentence beats falling ever further behind.
            if (finals.size >= MAX_FINALS) finals.removeFirst()
            finals.addLast(utterance)
        } else {
            partial = utterance
        }
        lock.notifyAll()
    }

    /** Waits up to [timeoutMillis] for work. Call [done] once the result was used. */
    fun take(timeoutMillis: Long): Utterance? = synchronized(lock) {
        if (finals.isEmpty() && partial == null) lock.wait(timeoutMillis)
        val next = finals.removeFirstOrNull() ?: partial.also { partial = null }
        if (next != null) busySince = nanoTime()
        next
    }

    /** @param worked time that calls for a rest, or null for all of it */
    fun done(worked: Long? = null) = synchronized(lock) {
        val since = busySince ?: return@synchronized
        busySince = null
        // Resting between partials keeps the phone cool without delaying finished sentences.
        val now = nanoTime()
        restUntil = now + (worked ?: (now - since)).coerceAtLeast(MIN_REST)
    }

    fun clear() = synchronized(lock) {
        finals.clear()
        partial = null
    }

    private companion object {
        const val MAX_FINALS = 3
        const val MIN_REST = 300_000_000L
    }
}
