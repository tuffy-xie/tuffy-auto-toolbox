package com.anapocket.auto

/** Observations only, inside the existing single wake session. A missing root or our
 * outgoing Activity is never a sample of the restored app. No remembered screen is proof. */
internal object FixedRestoreSamples {
    data class Frame(val native:Int?, val home:FixedHomeGate.Result?)

    suspend fun read(
        today:Boolean, live:()->Boolean, sequence:()->Long, handingOff:()->Boolean,
        native:()->Int?, home:()->FixedHomeGate.Result, homeCurrent:(FixedHomeGate.Result)->Boolean,
        pause:suspend ()->Unit, finalOwner:()->Boolean=live
    ):Frame? {
        var previous:Frame?=null
        var previousSeq=-1L
        repeat(12) { index ->
            // finish() was posted to the main thread. For fixed TODAY, spend the trailing
            // pause BEFORE sampling and wait out only the initial handoff, never a later gap.
            if(!live())return null
            if(today) {
                do {
                    pause()
                    if(!live())return null
                } while(index==0 && handingOff())
                if(index==0 && !live())return null
            }
            val seq=sequence()
            val window=native()
            val launcher=if(window==null)home() else null
            val frame=Frame(window,launcher)
            if(seq==sequence() && seq==previousSeq) {
                val sameAna=window!=null && window==previous?.native
                val sameHome=launcher?.why==FixedHomeGate.Why.READY && launcher.key!=null &&
                    previous?.home?.why==FixedHomeGate.Why.READY && launcher.key==previous?.home?.key &&
                    homeCurrent(launcher)
                if((sameAna||sameHome) && finalOwner() && (!today||seq==sequence()))return frame
            }
            previous=frame
            previousSeq=seq
            if(!today)pause()
        }
        return null
    }
}
