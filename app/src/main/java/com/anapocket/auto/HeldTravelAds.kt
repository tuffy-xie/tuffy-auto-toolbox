package com.anapocket.auto

import android.content.Context
import org.json.JSONObject

/**
 * #27 ① (user 12/19). From 11/09 to 12/16 one travel Boost ad whose result could not be confirmed stopped every later run
 * of its day the same way (existing_ad_receipt_not_confirmed, boost_not_confirmed_*, …): a retry meets the same record,
 * and of 20 manual reruns without a new build none finished the day. A Boost attempt still unconfirmed after two unfinished
 * runs in a row in which the travel step ran is set aside as result unknown, with the ledger mark the 12/06 resume-limit
 * rule writes: never confirmed, no receipt, no Boost counted; the card is left for today and stays open on the day (the late
 * official-panel settlement only takes another set-aside reason), and the other tasks go on. Before that, each run tries
 * the read-only isolation, which keeps the card. First joins are left to their own isolation rules.
 */
object HeldTravelAdPolicy {
    const val HOLD_RUNS=2
    const val REASON="held_two_runs"
    const val RESULT="held_two_runs_result_unknown"
    /** An attempt that holds the other tasks: the test of [ChallengeStore.unconfirmedAd], first joins excluded. */
    fun holds(ad:JSONObject)=!ad.optBoolean("initialJoin")&&!ad.optBoolean("confirmed")&&!ad.optBoolean("officialNoGain")&&
        !InitialRejoinPolicy.resolved(ad)&&!ad.optBoolean("resumeAbandoned")
    fun id(key:String,ad:JSONObject)=key+"#"+ad.optInt("index")+"@"+ad.optLong("startedAt")
    /**
     * In the run (user 12/19: an open record holds only its own task): a travel stop whose open attempts block the other
     * tasks ([ChallengeStore.blocksIndependentNavigation]) and no Max dialog tries the existing isolation once, unless the
     * other tasks may go on anyway. With nothing blocking there is nothing to isolate.
     */
    fun tryIsolation(maxBoost:Boolean,challengesOnly:Boolean,blocking:Boolean,othersAllowed:Boolean)=
        !maxBoost&&!challengesOnly&&blocking&&!othersAllowed
    /** A row the official detail already showed at 5/5 is settled; its open attempt is not held. */
    private val MAX=setOf("BOOST_MAX_OBSERVED","BOOST_MAX_CONFIRMED")
    /** [aside]: a row already isolated or held aside holds only its own card and is not counted. */
    fun holders(rows:List<JSONObject>,date:String,aside:(JSONObject)->Boolean={false}):Set<String> = rows.filterNot{ReserveDay.handedOver(it,date)||it.optString("state") in MAX||aside(it)}.flatMap{row->
        val ads=row.optJSONArray("ads")?:return@flatMap emptyList<String>()
        (0 until ads.length()).map{ads.getJSONObject(it)}.filter{holds(it)}.map{id(row.optString("key"),it)}
    }.toSet()
    /**
     * Only a run that ended unfinished after its travel step ran counts. A run that ended otherwise (done, partly done,
     * stopped) breaks the row and starts the counts again; a BLOCKED run that never reached travel leaves them as they are.
     */
    fun counts(state:String,travelRan:Boolean)=state=="BLOCKED"&&travelRan
    fun resets(state:String)=state!="BLOCKED"
    /** Runs in a row each attempt stayed open: one more for each one still open; one that is gone drops out. */
    fun counted(prev:Map<String,Int>,now:Set<String>)=now.associateWith{(prev[it]?:0)+1}
    fun due(counts:Map<String,Int>,now:Set<String>)=now.filter{(counts[it]?:0)>=HOLD_RUNS}.toSet()
    /**
     * Marks the [due] attempts of [row] set aside. Pure: true when one was marked. The row leaves the pending states the
     * way the resume-limit set-aside leaves them, so the travel step does not enter it again today.
     */
    fun markAside(row:JSONObject,due:Set<String>,run:String,now:Long):Boolean {
        val ads=row.optJSONArray("ads")?:return false
        if(row.optString("state") in MAX)return false
        var marked=false
        for(i in 0 until ads.length()){
            val ad=ads.getJSONObject(i)
            if(!holds(ad)||id(row.optString("key"),ad) !in due)continue
            ad.put("resumeAbandoned",true).put("resumeAbandonedAt",now).put("resumeAbandonRunId",run).put("resumeAbandonReason",REASON)
                .put("previousFailure",ad.optString("reason")).put("reason",RESULT)
            marked=true
        }
        if(marked&&row.optString("state") in setOf("AD_OPENING","UNCONFIRMED","JOINED"))row.put("state","AD_BUDGET_REACHED").put("error",RESULT)
        return marked
    }
}

object HeldTravelAds {
    private fun sp(c:Context)=c.getSharedPreferences("ana_held_travel_v1",Context.MODE_PRIVATE)
    private fun rows(c:Context,date:String)=ChallengeStore.rows(c,date).let{a->(0 until a.length()).map{a.getJSONObject(it)}}
    private fun aside(date:String):(JSONObject)->Boolean={PendingInitialJoinStore.isolated(it,date)||ResumeSetAsideMemory.has(date,it.optString("key"))}
    private fun read(c:Context,date:String):Map<String,Int> {
        val o=JSONObject(sp(c).getString("held_$date",null)?:return emptyMap())
        return o.keys().asSequence().associateWith{o.getInt(it)}
    }

    /** At the end of a routine run: one more run for every Boost attempt still open, when this run counts. */
    @Synchronized fun afterRun(c:Context,date:String,run:String,state:String,travelRan:Boolean){
        val p=sp(c)
        if(HeldTravelAdPolicy.resets(state)){if(p.contains("held_$date"))check(p.edit().remove("held_$date").commit());return}
        if(!HeldTravelAdPolicy.counts(state,travelRan))return
        if(p.getString("run_$date",null)==run)return
        val next=HeldTravelAdPolicy.counted(read(c,date),HeldTravelAdPolicy.holders(rows(c,date),date,aside(date)))
        val e=p.edit()
        p.all.keys.filter{!it.endsWith("_$date")}.forEach{e.remove(it)}
        check(e.putString("held_$date",JSONObject(next).toString()).putString("run_$date",run).commit())
        if(next.isNotEmpty())Logger.i("HELD","run=$run open_after_unfinished_run "+next.entries.joinToString(","){it.key.substringBefore('@')+"="+it.value})
    }

    /** Before a routine run's first step: sets aside what stayed open through [HeldTravelAdPolicy.HOLD_RUNS] runs. */
    @Synchronized fun release(c:Context,date:String,run:String):Int {
        if(TokyoDate.of()!=date)return 0
        val all=rows(c,date)
        val due=HeldTravelAdPolicy.due(read(c,date),HeldTravelAdPolicy.holders(all,date,aside(date)))
        if(due.isEmpty())return 0
        var released=0
        for(row in all){
            val key=row.optString("key")
            if(due.none{it.startsWith("$key#")})continue
            val saved=ReliableLedger.updateChallenge(c,date,key){current->
                if(AutoAccessibilityService.stopRequested||TokyoDate.of()!=date)return@updateChallenge null
                if(HeldTravelAdPolicy.markAside(current,due,run,System.currentTimeMillis()))current else null
            }
            if(saved!=null){released++
                Logger.w("HELD","run=$run set_aside result=UNKNOWN key=$key boost="+saved.optInt("boost")+" held_runs="+HeldTravelAdPolicy.HOLD_RUNS+" no_receipt")}
        }
        return released
    }
}
