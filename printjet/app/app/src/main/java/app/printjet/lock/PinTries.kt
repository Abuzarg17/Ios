package app.printjet.lock

/**
 * Wrong PINs in a row. From the fifth on there is a wait before the next try, never longer than a
 * quarter of an hour. [since] is in milliseconds since the phone was started, not the time of day:
 * whoever holds the phone could set that forward and go on guessing.
 */
data class PinTries(val count: Int, val since: Long) {

    private val wait: Long get() = if (count < 5) 0 else (WAITS.getOrNull(count - 5) ?: LONGEST) * 1000L

    fun failed(now: Long) = PinTries(count + 1, now)

    /**
     * After a restart of the phone the wait begins again. If the phone has been on for longer than it
     * was then, that can't be told, but it only makes the wait longer.
     */
    fun begunAgain(now: Long) = if (since > now) copy(since = now) else this

    /** Milliseconds until the next try. */
    fun left(now: Long): Long = begunAgain(now).let { maxOf(0, wait - (now - it.since)) }

    /** Nothing of it matters any more. */
    fun isOver(now: Long) = now - since > DAY

    private companion object {
        /** In seconds, after the fifth wrong one, the sixth and the seventh. */
        val WAITS = listOf(30, 60, 300)
        const val LONGEST = 900
        const val DAY = 24 * 60 * 60 * 1000L
    }
}
