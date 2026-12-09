package com.anapocket.auto

/** No hidden migration during inspection: read failure propagates, never falls back to a writable path. */
internal object FixedReadPath {
    inline fun <T> choose(readOnly:Boolean,inspect:()->T,ordinary:()->T):T=if(readOnly)inspect() else ordinary()
}
