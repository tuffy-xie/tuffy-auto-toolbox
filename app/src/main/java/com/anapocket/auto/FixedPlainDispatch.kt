package com.anapocket.auto

/** The last proof is read after persistence and any lock wait, never the earlier planning observation. */
internal object FixedPlainDispatch{
    data class Stamp(val proof:FixedPlainPolicy.Before,val seq:Long,val at:Long)
    suspend fun send(first:FixedPlainPolicy.Before, arm:()->Boolean, fresh:suspend()->Stamp?,
             live:()->Boolean, seq:()->Long, now:()->Long, click:suspend (()->Boolean)->Boolean):Boolean{
        if(!live()||!arm())return false
        val z=fresh()?:return false
        fun final()=live()&&FixedPlainPolicy.same(first,z.proof)&&seq()==z.seq&&now()-z.at in 0..500
        return final()&&click(::final)
    }
}
