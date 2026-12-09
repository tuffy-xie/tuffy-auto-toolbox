package com.anapocket.auto

import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException

/** Tiny negative edge of the old 1005 under its existing fire + settings delivery ordering.
 * No start, account decision, quota adjustment, refund, new timer, re-arm or physical cancellation. */
internal object LegacyRetryServiceLoss {
    enum class Fact { RETIRED_LOCAL_NO_DEBIT, UNBOUND_SOURCE_OR_SELECTION, OTHER_DAY, CLOCK_ROLLED_BACK, STALE_SOURCE_OR_SELECTION,
        RECORDED_FUTURE_UNVERIFIED, INCONSISTENT_OR_CHANGED, STORAGE_UNVERIFIED }
    private val uuid by lazy { Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}") }
    private data class Original(val pending:String?,val epoch:String?,val indSource:String?,val indAt:Long?,
        val due:Long?,val armed:Long?,val timeoutSource:String?,val reviewSource:String?)
    private fun state(p:SharedPreferences,d:String):Original {
        fun text(k:String)=p.getString(k+"_"+d,null)
        fun time(k:String):Long?=if(p.contains(k+"_"+d))p.getLong(k+"_"+d,Long.MIN_VALUE) else null
        return Original(text("pending"),text("selection_epoch"),text("ind_source"),time("ind_at"),time("selection_due"),
            time("selection_armed"),text("selection_timeout"),text("selection_review"))
    }
    /** Null = original non-null service path, NO preference or clock reads. A non-null result ALWAYS stops this
     * particular delivery, including when a storage read/write fails. Caller must NOT keep this service pointer. */
    fun beforeDebit(missing:Boolean,p:SharedPreferences,day:String,source:String,receivedEpoch:String,enteredWall:Long,
        clock:()->Long={System.currentTimeMillis()},dayAt:(Long)->String={TokyoDate.of(it)}):Fact? {
        if(!missing)return null
        if(!source.startsWith("RT")||!uuid.matches(source.removePrefix("RT"))||
            receivedEpoch!=RetrySettings.INITIAL&&!uuid.matches(receivedEpoch))return Fact.UNBOUND_SOURCE_OR_SELECTION
        fun check(v:Original,now:Long):Fact? {
            if(v.pending!=source||(v.epoch?:RetrySettings.INITIAL)!=receivedEpoch)return Fact.STALE_SOURCE_OR_SELECTION
            if((v.indSource==null)!=(v.indAt==null)||v.indSource!=null&&v.indSource!=source||
                (v.due==null)!=(v.armed==null)||v.timeoutSource!=null&&v.timeoutSource!=source||
                v.reviewSource!=null&&(v.reviewSource!=source||v.timeoutSource!=source))return Fact.INCONSISTENT_OR_CHANGED
            val times=listOfNotNull(v.indAt,v.due,v.armed)
            if(times.any{it<=0||dayAt(it)!=day}||v.due!=null&&v.armed!=null&&v.due<v.armed)return Fact.INCONSISTENT_OR_CHANGED
            if(v.armed!=null&&v.armed>now)return Fact.CLOCK_ROLLED_BACK
            // The marker is not OS proof. Do not touch a future marker even if it conflicts with the other due.
            if(listOfNotNull(v.indAt,v.due).any{it>now})return Fact.RECORDED_FUTURE_UNVERIFIED
            return null
        }
        return try{
            val now=clock()
            if(dayAt(now)!=day||dayAt(enteredWall)!=day)return Fact.OTHER_DAY
            if(now<enteredWall)return Fact.CLOCK_ROLLED_BACK
            val first=state(p,day);check(first,now)?.let{return it}
            val second=state(p,day);val edge=clock()
            if(dayAt(edge)!=day)return Fact.OTHER_DAY
            if(edge<now)return Fact.CLOCK_ROLLED_BACK
            check(second,edge)?.let{return it}
            if(first!=second)return Fact.INCONSISTENT_OR_CHANGED
            // clearExact rechecks source; the caller already owns RoutineRetry.fire and the selection delivery fence.
            // Never interpret a false/exceptional commit or same-process reflected data as durable retirement.
            if(RegularRetrySelection.clearExact(p,day,source))Fact.RETIRED_LOCAL_NO_DEBIT else Fact.STORAGE_UNVERIFIED
        }catch(c:CancellationException){throw c}
        catch(e:java.io.IOException){Fact.STORAGE_UNVERIFIED}
        catch(e:SecurityException){Fact.STORAGE_UNVERIFIED}
        catch(e:ClassCastException){Fact.STORAGE_UNVERIFIED}
        catch(e:IllegalStateException){Fact.STORAGE_UNVERIFIED}
    }
}
