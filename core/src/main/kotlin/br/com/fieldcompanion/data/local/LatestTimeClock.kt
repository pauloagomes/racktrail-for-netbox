package br.com.fieldcompanion.data.local

/**
 * The phone's clock for site package expiry (issue #16, RFC §8.2): never earlier than the latest
 * time already seen, so turning the clock back neither revives an expired package nor delays the
 * deletion of a copy. [load] and [save] keep that latest time across restarts (0 when unknown).
 */
class LatestTimeClock(
    private val load: () -> Long,
    private val save: (Long) -> Unit,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var latest: Long? = null

    fun now(): Long = synchronized(lock) {
        val seen = latest ?: runCatching(load).getOrDefault(0L).coerceAtLeast(0L)
        val current = maxOf(wallClock(), seen)
        latest = current
        // Saved only when it moves forward; a failed save keeps the time in memory.
        if (current > seen) runCatching { save(current) }
        current
    }
}
