package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject

/** The typed Settings worker owns only its new canonical tail, not migrations or historical review. */
internal class StandaloneAdsJournal(
    private val day:String,
    private val run:String,
    private val activeLease:()->Boolean,
    private val dayNow:()->String,
    private val now:()->Long,
    private val readRaw:()->String?,
    private val readLegacy:()->List<AdAttempt>,
    private val readLocal:()->List<AdAttempt>,
    private val compareAndPut:(String?,String,()->Boolean)->Boolean,
    private val historicalCounter:()->Int?,
    private val policyAllows:(Int,List<AdAttempt>)->Boolean
) {
    data class Snapshot(val raw:String?,val rows:List<AdAttempt>,val localRows:List<AdAttempt>)

    fun snapshot():Snapshot? {
        if(dayNow()!=day)return null
        val raw=readRaw()
        // Never bring unsupported legacy-only data into the canonical ledger as a side effect.
        if(raw==null&&readLegacy().isNotEmpty())return null
        val array=JSONArray(raw?:"[]")
        val rows=(0 until array.length()).map{AdAttempt.fromJson(array.getJSONObject(it))}
        val local=readLocal()
        if(rows.size>DAILY_AD_LIMIT+OfficialLoadFailurePolicy.MAX_REVIEWS||
            rows.map{it.index}.toSet().size!=rows.size||rows.any{it.date!=day||it.runId.isBlank()||it.index<=0}||
            local.any{it.date!=day||!it.terminal||!it.completed||!it.rewardConfirmed||it.state!=AdState.REWARD_CONFIRMED})
            return null
        return Snapshot(raw,rows,local)
    }

    fun reserve(before:Int,enabled:()->Boolean):AdAttempt? {
        if(!activeLease()||!enabled()||before !in 0 until DAILY_AD_LIMIT||
            historicalCounter()?.let{before<it}==true)return null
        val have=snapshot()?:return null
        if(have.rows.any{!it.terminal}||!policyAllows(before,have.rows)||!activeLease()||!enabled())return null
        val index=(have.rows.maxOfOrNull{it.index}?:have.localRows.size)+1
        val started=now().takeIf{it>0}?:return null
        val binding=JSONObject().put("source","ANA_native_daily_counter_v1").put("date",day).put("runId",run)
            .put("index",index).put("startedAt",started).put("controllerRun",run).put("officialBefore",before).put("observedAt",started)
        val attempt=AdAttempt(run,day,index,started,officialBefore=before,startState="OFFICIAL_QUOTA_RESERVED",
            dispatchPhase="RESERVED",officialBinding=binding.toString())
        val previous=have.raw?:"[]"
        val close=tailBoundary(previous)?.second?:return null
        val raw=previous.substring(0,close)+(if(have.rows.isEmpty())"" else ",")+attempt.toJson()+previous.substring(close)
        if(!activeLease()||!enabled()||dayNow()!=day||!compareAndPut(have.raw,raw){activeLease()&&enabled()&&dayNow()==day}||readRaw()!=raw)return null
        return attempt
    }

    private fun ownsRow(original:AdAttempt,current:AdAttempt)=original.date==day&&current.date==day&&
        original.runId==run&&current.runId==run&&original.index==current.index&&original.startedAt==current.startedAt&&
        original.officialBefore==current.officialBefore&&original.officialBinding==current.officialBinding&&
        OfficialAdQuota.exactNativeBinding(current,requireController=true)&&
        JSONObject(current.officialBinding).optString("controllerRun")==run

    private fun update(original:AdAttempt,live:()->Boolean={true},change:(AdAttempt)->AdAttempt?):Boolean {
        if(!activeLease()||dayNow()!=day||!live())return false
        val raw=readRaw()?:return false
        val array=JSONArray(raw)
        val tail=array.optJSONObject(array.length()-1)?.let{AdAttempt.fromJson(it)}?:return false
        if(!ownsRow(original,tail)||tail.terminal)return false
        val next=change(tail)?:return false
        if(!ownsRow(original,next))return false
        val (start,close)=tailBoundary(raw)?:return false
        val replaced=raw.substring(0,start)+next.toJson()+raw.substring(close)
        return activeLease()&&dayNow()==day&&compareAndPut(raw,replaced){activeLease()&&dayNow()==day&&live()}&&readRaw()==replaced
    }

    fun fence(a:AdAttempt,phase:String)=update(a){last->
        when{
            phase=="ARMED"&&last.dispatchPhase=="RESERVED"->last.copy(dispatchPhase=phase,dispatchArmedAt=now())
            phase=="DISPATCHED"&&last.dispatchPhase=="ARMED"->last.copy(dispatchPhase=phase,dispatchCompletedAt=now())
            else->null
        }
    }

    fun notDispatched(a:AdAttempt,entered:Boolean)=!entered&&update(a){last->
        last.takeIf{it.dispatchPhase in setOf("RESERVED","ARMED")&&!it.adDepartureObserved&&it.dispatchCompletedAt==0L}
            ?.copy(dispatchPhase="NOT_DISPATCHED",state=AdState.UNCONFIRMED,finishedAt=now(),
                failureReason=OfficialLoadFailurePolicy.FRESH_GUARD_NO_INPUT)
    }

    fun transition(a:AdAttempt,state:AdState,departed:Boolean)=update(a){last->
        last.takeIf{it.dispatchPhase=="DISPATCHED"}?.copy(state=state,
            adDepartureObserved=last.adDepartureObserved||state==AdState.AD_PLAYING&&departed)
    }

    fun finish(a:AdAttempt,state:AdState,before:Int,after:Int,reason:String,evidence:String):Boolean=update(a){last->
        last.copy(state=if(state==AdState.REWARD_CONFIRMED)AdState.UNCONFIRMED else state,completed=false,rewardConfirmed=false,
            officialBefore=if(before>=0)before else last.officialBefore,officialAfter=after,finishedAt=now(),failureReason=reason,
            evidence=evidence)
    }

    fun recordUnattributedAdvance(a:AdAttempt,after:Int,live:()->Boolean):Boolean=live()&&update(a,live){last->
        if(live()&&DailyNativePosition.preservesOriginal(last,day,a,run,after)&&historicalCounter()?.let{it>after}!=true)
            DailyNativePosition.uncreditedPosition(last,now(),after) else null
    }

    fun commitReceipt(a:AdAttempt,before:Int,after:Int,boundReturn:()->Boolean,receipt:()->String?):Boolean =
        before==a.officialBefore&&after==before+1&&boundReturn()&&update(a,boundReturn){last->
            val p=receipt()?.let(::JSONObject)?:return@update null
            if(!boundReturn()||last.dispatchPhase!="DISPATCHED"||!last.adDepartureObserved||last.dispatchCompletedAt<=0||
                p.optString("date")!=day||p.optString("runId")!=run||p.optInt("index")!=a.index||
                p.optLong("startedAt")!=a.startedAt||p.optInt("before")!=before||
                p.optLong("observedAt") !in last.dispatchCompletedAt..now())return@update null
            last.copy(state=AdState.REWARD_CONFIRMED,completed=true,rewardConfirmed=true,officialAfter=after,
                finishedAt=now(),failureReason="",evidence="durable_native_receipt_and_exact_counter")
        }

    companion object {
        /** Locate the last top-level element without serializing any existing historical row. */
        internal fun tailBoundary(raw:String):Pair<Int,Int>? {
            val first=raw.indexOfFirst{!it.isWhitespace()}
            if(first<0||raw[first]!='[')return null
            var depth=1
            var string=false
            var escape=false
            var start=first+1
            for(i in first+1 until raw.length){
                val ch=raw[i]
                if(string){
                    if(escape)escape=false else if(ch=='\\')escape=true else if(ch=='"')string=false
                    continue
                }
                when(ch){
                    '"'->string=true
                    '[','{'->depth++
                    ']'->if(depth==1)return (start until i).firstOrNull{!raw[it].isWhitespace()}?.let{it to i}
                        ?: (start to i) else depth--
                    '}'->depth--
                    ','->if(depth==1)start=i+1
                    '\''->return null // Noncanonical single-quoted JSON is not an authority to rewrite the record.
                }
                if(depth<1)return null
            }
            return null
        }
    }
}
