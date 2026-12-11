package com.anapocket.auto

import android.content.Context
import org.json.JSONObject

/** Current physical Today MAX exclusivity, not a per-card outcome or historical source of authority. */
internal object TodayMaxInput {
    private const val AREA="today_max_physical_v1"
    data class Key private constructor(val day:String,val mission:Long,val participant:Long){
        val identity get()="$mission|$participant"
        companion object {
            fun of(day:String,mission:Long?,participant:Long?):Key? =
                if(mission!=null&&mission>0&&participant!=null&&participant>0&&
                    runCatching{java.time.LocalDate.parse(day)}.getOrNull()?.toString()==day)Key(day,mission,participant) else null
        }
    }
    enum class Result { KNOWN_ZERO, HELD_OR_UNCERTAIN, ACCEPTED }
    internal fun fire(key:Key,live:()->Boolean,acquire:(Key)->Boolean,cancelZero:(Key)->Boolean,emit:()->Boolean):Result {
        if(!live())return Result.KNOWN_ZERO
        if(!acquire(key))return Result.HELD_OR_UNCERTAIN
        if(!live())return if(cancelZero(key))Result.KNOWN_ZERO else Result.HELD_OR_UNCERTAIN
        return try{if(emit())Result.ACCEPTED else Result.HELD_OR_UNCERTAIN}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:RuntimeException){Result.HELD_OR_UNCERTAIN}
    }
    fun send(c:Context,key:Key,live:()->Boolean,emit:()->Boolean):Result {
        val nonce=java.util.UUID.randomUUID().toString()
        fun current()=TokyoDate.of()==key.day&&ReserveDay.active==null&&live()
        fun update(block:(JSONObject?)->JSONObject?):Boolean=
            runCatching{ReliableLedger.mutate(c,AREA,key.day,key.identity,block)?.optString("nonce")==nonce}
                .getOrElse{if(it is kotlinx.coroutines.CancellationException)throw it else false}
        return fire(key,::current,{
            update{old->if(current()&&(old==null||old.optString("state")=="KNOWN_ZERO"))
                JSONObject().put("state","EDGE").put("nonce",nonce) else null}
        },{
            update{old->old?.takeIf{it.optString("nonce")==nonce&&it.optString("state")=="EDGE"}
                ?.put("state","KNOWN_ZERO")}
        },emit)
    }
}
