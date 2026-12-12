package com.anapocket.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Entries are local source reads only, not a new ledger. VERIFY never disables future scanning. */
internal object FixedSweepEvidence {
    data class LoginAttempt(val runId:String,val startedAt:Long)
    fun historyAttempt(day:String,row:JSONObject?):LoginAttempt? =
        row?.takeIf{LoginHistoryPolicy.eligible(it,day)}?.let{LoginAttempt(it.optString("runId"),it.optLong("startedAt"))}

    data class Facts(val complete:Boolean,val historyEligible:Boolean,val adsDone:Boolean,val loginDone:Boolean,
        val scan:List<Cat>,val reason:String,val originalLogin:LoginAttempt?=null){
        fun state()=when{complete->FixedSweepPlan.State.COMPLETE;else->FixedSweepPlan.State.VERIFY}

        /** A successful history lookup may refresh only the login prerequisite for this free join.
         * The receipt belongs to the original sign-in, not to the FX that verified it. */
        fun permitsPlainJoin(rail:FixedSweepPlan.Rail,day:String,historyConfirmed:Boolean,
            live:()->Boolean,readLogin:(String)->JSONObject?,independent:()->Boolean):Boolean {
            if(loginDone)return adsDone||independent()
            if(rail!=FixedSweepPlan.Rail.TODAY||!historyEligible||!historyConfirmed)return false
            val original=originalLogin?:return false
            if(!live())return false
            val confirmed=try{
                val row=readLogin(day)?:return false
                row.optString("runId")==original.runId&&row.optLong("startedAt")==original.startedAt&&
                    row.optString("evidence")==LoginHistoryPolicy.SOURCE&&goodLogin(day,row)&&
                    TokyoDate.of(row.optLong("historyCheckedAt"))==day
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
             catch(_:Exception){false}
            if(!confirmed||!live())return false
            return adsDone||(independent()&&live())
        }
    }
    fun travelRow(c:Context,date:String,key:String):JSONObject?{
        val a=ReliableLedger.challengesForDisplay(c,date)
        val rows=(0 until a.length()).map{a.getJSONObject(it)}.filter{it.optString("key")==key}
        check(rows.size<=1){"travel_identity_ambiguous"}
        return rows.singleOrNull()
    }
    fun goodCounter(date:String,o:JSONObject?,closed:Boolean):Boolean=closed&&
        DayReceiptFacts.counter(date,o).let{it.complete&&it.source==DayReceiptFacts.CountSource.OFFICIAL_NATIVE}
    /** Shared official quota is not a receipt for an individual local viewing. */
    fun dayQuota(date:String,o:JSONObject?):Boolean=DayReceiptFacts.counter(date,o).complete
    fun goodLogin(day:String,row:JSONObject?):Boolean=
        DayReceiptFacts.login(day,row)==DayReceiptFacts.LoginSource.CONFIRMED_NATIVE_OR_HISTORY
    fun carryover(state:String,rows:List<JSONObject>,prior:()->Boolean):Boolean {
        if(state=="COMPLETED")return true
        if(state!="NO_ELIGIBLE_TASK"||rows.isEmpty())return false
        return rows.all{r->val o=FixedTomorrowAudit.origin(r)
            r.optString("reserveSource")==ReserveDay.SOURCE&&r.optString("reserveRunDay").let{it.isNotBlank()&&
                runCatching{TomorrowReservePolicy.target(it)==r.optString("date")}.getOrDefault(false)}&&
                !o.conflict&&(o.mission?:0L)>0L&&(o.participant?:0L)>0L
        }&&prior()
    }
    fun today(c:Context,day:String,s:AppSettings):Facts{
        val ads=!s.adEnabled||dayQuota(day,OfficialAdStore.observation(c,day))
        val login=LoginBonusStore.readForDisplay(c,day)
        val sign=goodLogin(day,login)
        val scope=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,s)
        val todo=scope.filterNot{cat->ChallengeScanStore.todayMenuComplete(day,cat,s.kmOf(cat)*1000)}
        val original=if(sign)null else historyAttempt(day,login)
        return Facts(ads&&sign&&todo.isEmpty(),original!=null,ads,sign,todo,"source_flags",original)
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
