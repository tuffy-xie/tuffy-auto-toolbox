package com.anapocket.auto

/** An ad flow that has left ANA for another app is brought back after [DWELL_MS]; at most [MAX_RETURNS] times per flow. */
class AdLeftAnaPolicy {
    private var since: Long? = null
    var returns = 0
        private set
    fun shouldReturn(now: Long, foreign: Boolean, live: Boolean): Boolean {
        if (!live || !foreign) { since = null; return false }
        if (returns >= MAX_RETURNS) return false
        val start = since ?: now.also { since = it }
        if (now - start < DWELL_MS) return false
        returns++; since = null
        return true
    }
    companion object {
        const val DWELL_MS = 3_000L
        const val MAX_RETURNS = 3
        /** Another app in front, not ours, not the system UI, not a locked screen. */
        fun foreign(front: String?, ana: String, locked: Boolean) =
            !locked && !front.isNullOrBlank() && front != ana && front != "com.anapocket.auto" && front != "com.android.systemui"
    }
}
