package com.anapocket.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Entries are local source reads only, not a new ledger. VERIFY never disables future scanning. */
internal object FixedSweepEvidence {
    data class Facts(val complete:Boolean,val historyEligible:Boolean,val adsDone:Boolean,val loginDone:Boolean,
        val scan:List<Cat>,val reason:String){
        fun state()=when{complete->FixedSweepPlan.State.COMPLETE;else->FixedSweepPlan.State.VERIFY}
    }
    fun travelRow(c:Context,date:String,key:String):JSONObject?{
        val a=ReliableLedger.challengesForDisplay(c,date)
        val rows=(0 until a.length()).map{a.getJSONObject(it)}.filter{it.optString("key")==key}
        check(rows.size<=1){"travel_identity_ambiguous"}
        return rows.singleOrNull()
    }
    fun goodCounter(date:String,o:JSONObject?,closed:Boolean):Boolean=o!=null&&o.opt("watched")==25&&o.optString("date")==date&&
        UnifiedSweepFacts.id(o.optString("runId"),"AD")&&o.optString("source") in setOf("fresh_native_reopened_entry_stable_4samples_3seconds","new_reserved_ad_fresh_receipt_and_exact_plus_one","same_original_ad_fresh_reward_receipt_and_exact_plus_one_after_recovery","original_durable_receipt_fresh_exact_counter_no_new_start","uncounted_receipt_counted_after_ana_restart_no_new_start","reviewed_uncounted_receipt_counted_late_before_next_start")&&
        o.optLong("checkedAt")>0&&TokyoDate.of(o.getLong("checkedAt"))==date&&closed
    fun goodLogin(day:String,row:JSONObject?):Boolean=row!=null&&row.optString("date")==day&&row.optString("state")=="REWARD_CONFIRMED"&&
        row.optString("runId").isNotBlank()&&row.optString("dispatchPhase")=="DISPATCHED"&&
        (row.optString("evidence") in setOf("fresh_foreground_ANA_reward_receipt_after_reserved_login_ad","same_bound_login_fresh_native_reward_receipt_after_blank_return")||
            row.optString("evidence")==LoginHistoryPolicy.SOURCE&&row.optInt("historyPoints")>0&&row.optLong("historyCheckedAt")>=row.optLong("startedAt"))&&
        row.opt("rewardConfirmed")==true&&row.opt("completed")==true&&row.optLong("startedAt")>0&&TokyoDate.of(row.getLong("startedAt"))==day
    fun today(c:Context,day:String,s:AppSettings):Facts{
        val ads=!s.adEnabled||goodCounter(day,OfficialAdStore.observation(c,day),
            OfficialAdStore.allResolved(c,day,readOnly=true))
        val login=LoginBonusStore.readForDisplay(c,day)
        val sign=goodLogin(day,login)
        val rows=ReliableLedger.challengesForDisplay(c,day)
        val scope=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,s)
        val pendingHandover=HomeStatusPolicy.handoverOpen((0 until rows.length()).map{rows.getJSONObject(it)},day)
        val todo=scope.filter{cat->
            val km=s.kmOf(cat)
            val scan=ChallengeScanStore.read(c,day,cat)
            val inScope=(0 until rows.length()).map{rows.getJSONObject(it)}.filter{
                it.optString("cat")==cat.name&&it.optInt("meters") in 1..km*1000}
            // Empty lists alone cannot certify the previous day's reservations or previously joined cards.
            scan==null||scan.optString("date")!=day||scan.optString("cat")!=cat.name||scan.optInt("maxKm")!=km||
            !ChallengeScanStore.fullSweep(scan)||!ChallengeScanStore.sourceComplete(scan)||scan.optString("state")!="COMPLETED"||
            inScope.isEmpty()||pendingHandover.any{it.optString("cat")==cat.name}||ChallengeScanStore.journalOpen(c,day,cat,km)||
            !ChallengeScanStore.confirmedRows(rows,day,cat,km*1000)||
            inScope.any{it.optString("date")!=day||it.opt("joined")!=true||it.optInt("boost")!=5||
                it.optString("state")!="BOOST_MAX_CONFIRMED"}
        }
        return Facts(ads&&sign&&todo.isEmpty(),!sign&&login!=null&&LoginHistoryPolicy.eligible(login,day),ads,sign,todo,"source_flags")
    }
    /** An old summary without the effective selection is not proof of a newly expanded scope. */
    fun tomorrow(c:Context,day:String,s:AppSettings):Facts {
        val scope=Cat.entries.filter{s.catOn(it)&&!it.longDistance}
        val target=TomorrowReservePolicy.target(day)
        val r=TomorrowReserveLog.displaySnapshot(c)?.get(day)?.let{JSONObject(it)}
        val run=r?.optString("run").orEmpty()
        fun pending(reason:String)=Facts(false,false,false,false,scope,reason)
        if(r==null||!UnifiedSweepFacts.id(run,"TM")||r.optString("target")!=target||r.opt("complete")!=true)
            return pending("no_complete_source")
        val dir=File(c.getExternalFilesDir(null)?:c.filesDir,"evidence")
        val pref="tomorrow_"+run+"_"
        val f=dir.listFiles{_,n->n.startsWith(pref)&&n.endsWith(".json")}?.singleOrNull()?:return pending("terminal_missing")
        if(f.length() !in 1..196608L)return pending("terminal_size")
        val j=JSONObject(f.readText(Charsets.UTF_8))
        if(j.optString("fixedSweepScope")!=DayReviewFacts.sha(DayReviewFacts.scope(s))||
            j.optString("run")!=run||j.optString("day")!=day||j.optString("target")!=target||
            listOf("ran","complete","logSaved","logFirstCommit").any{j.opt(it)!=true})return pending("terminal_scope_or_flags")
        val pages=j.getJSONArray("pages")
        val seen=(0 until pages.length()).map{pages.getJSONObject(it)}
        if(seen.size!=scope.size||seen.map{it.optString("cat")}.toSet()!=scope.map{it.name}.toSet()||
            seen.any{it.optString("result") !in setOf("DONE","NOTHING_TO_RESERVE")})return pending("coverage_incomplete")
        val rows=ReliableLedger.challengesForDisplay(c,target)
        val inScope=(0 until rows.length()).map{rows.getJSONObject(it)}.filter{
            val cat=Cat.ofName(it.optString("cat"));cat in scope&&cat!=null&&it.optInt("meters") in 1..s.kmOf(cat)*1000
        }
        val outcomes=j.getJSONArray("outcomes")
        // Never collapse unseen or already-marked cards to a boost receipt.
        val expected=mutableListOf<String?>()
        for(i in 0 until outcomes.length()){
            val o=outcomes.getJSONObject(i)
            if(o.optString("result") !in setOf("RESERVED","ALREADY_HANDLED","ALREADY_RESERVED"))return pending("outcome_unsettled")
            val cat=Cat.ofName(o.optString("page"))?:return pending("category_unread")
            val card=Cards.fromTitle(o.optString("title"))?:return pending("identity_unread")
            val key=FixedCardCoverage.key(target,cat,card,o.optString("period"))?:return pending("period_unverified")
            if(key!=o.optString("fixedCardPeriodKey"))return pending("terminal_identity_missing")
            expected+=key
        }
        if(!FixedCardCoverage.paired(expected,inScope.map{it.optString("fixedListPeriodKey").takeIf{v->v.isNotBlank()}?:it.optString("fixedCardPeriodKey").takeIf{v->v.isNotBlank()}}))
            return pending("cards_not_bijective")
        if(inScope.isEmpty()&&scope.isNotEmpty())return pending("no_verified_cards")
        if(inScope.any{it.optString("date")!=target||it.optInt("boost")!=5||it.opt("joined")!=true||
            it.optString("state")!="BOOST_MAX_CONFIRMED"||MaxBoostCompletionStore.phase(c,target,it.optString("key"),readOnly=true)!="ROUTED"})
            return pending("per_card_receipt_missing")
        if(TomorrowReserveStore.of(c).openCards(target)!=0)return pending("open_cards")
        return Facts(true,false,false,false,emptyList(),"all_source_flags")
    }
}
