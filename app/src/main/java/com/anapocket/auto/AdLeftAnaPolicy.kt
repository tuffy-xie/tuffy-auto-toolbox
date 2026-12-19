package com.anapocket.auto

/**
 * 12/18 14:43: a Pangle ad opened Chrome, then the Xiaomi store, and the Boost waited 300 s outside ANA.
 * An ad that jumped straight from ANA to a known ad destination (browser, app store, Google's page) and stays there
 * [DWELL_MS] gets ANA's task brought back; at most [MAX_RETURNS] times per ad. Anything else in between (launcher, a
 * call, a system dialog, any other app) means the user or the system has the phone: nothing is done until ANA is back.
 */
class AdLeftAnaPolicy {
    /** PASSING: the system "open with" chooser (package android) seen 14:43:35 between Chrome and the store; it neither
     *  stops nor fires the return, so the 3 s keep running and ANA is brought back only over the ad destination. */
    enum class Front { ANA, AD_DESTINATION, PASSING, OTHER }
    private var armed = true
    private var since: Long? = null
    var returns = 0
        private set
    fun shouldReturn(now: Long, front: Front, live: Boolean): Boolean {
        if (!live) { since = null; return false }
        when (front) {
            Front.ANA -> { armed = true; since = null; return false }
            Front.OTHER -> { armed = false; since = null; return false }
            Front.PASSING -> return false
            Front.AD_DESTINATION -> {}
        }
        if (!armed || returns >= MAX_RETURNS) return false
        val start = since ?: now.also { since = it }
        if (now - start < DWELL_MS) return false
        returns++; since = null
        return true
    }
    companion object {
        const val DWELL_MS = 3_000L
        const val MAX_RETURNS = 3
        private val DESTINATIONS = setOf(
            "com.android.chrome", "com.android.browser", "com.mi.globalbrowser",
            "com.android.vending", "com.xiaomi.mipicks", "com.xiaomi.market",
            GoogleAdPageReturnPolicy.PKG)
        fun front(pkg: String?, ana: String, locked: Boolean) = when {
            pkg == ana -> Front.ANA
            !locked && pkg in DESTINATIONS -> Front.AD_DESTINATION
            !locked && pkg == "android" -> Front.PASSING
            else -> Front.OTHER
        }
        /**
         * 12/19 12:40: a timed-out Boost ad had moved on to the Xiaomi store's chooser when the stuck-ad restart looked for it,
         * so it saw no ANA ad window and skipped; the next step brought ANA back with the ad still in it. Before deciding an ad
         * is gone, ANA's task is brought back once when an ad destination (or the system chooser) is what covers it.
         */
        fun lookAtAnaFirst(pkg: String?, ana: String, locked: Boolean) =
            front(pkg, ana, locked).let { it == Front.AD_DESTINATION || it == Front.PASSING }
    }
}
