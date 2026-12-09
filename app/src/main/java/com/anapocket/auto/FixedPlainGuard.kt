package com.anapocket.auto
import android.content.Context
import kotlinx.coroutines.delay
import org.json.JSONObject

/** Shared by both writing candidate and independent B209-compat rollback. No CTA/ads, no optimistic clearance. */
internal object FixedPlainGuard{
    const val AREA="fixed_plain_native_enrolment_v1"
    fun key(day:String,card:ChallengeCard)=DayReviewFacts.sha(day+"|"+card.key)
    private fun book(c:Context,day:String)=ReliableLedger.readForDisplay(c,AREA,day,"items"){null}?.let{JSONObject(it)}
    internal fun blockKey(j:JSONObject?,date:String,card:ChallengeCard):Boolean{
        val h=key(date,card);if(j==null||!j.has(h))return false
        return j.optJSONObject(h)?.optString("state")!="no_dispatch" // malformed existing entry never enables another join
    }
    fun held(c:Context,date:String,card:ChallengeCard)=blockKey(book(c,date),date,card)
    data class Debt(val key:String,val mission:Long,val run:String,val card:ChallengeCard)
    fun outstanding(c:Context,day:String,selector:Long=0):Debt?{
        val j=book(c,day)?:return null
        val keys=j.keys().asSequence().filter{it!="open"&&j.optJSONObject(it)?.optString("state")=="armed_unknown"}.sorted().toList()
        if(keys.isEmpty())return null
        val h=keys[Math.floorMod(selector,keys.size.toLong()).toInt()]
        val r=j.optJSONObject(h)?:return null
        val cat=Cat.ofName(r.optString("cat"))?:return null;val title=r.optString("title")
        val cc=ChallengeCard(cat,title,r.optInt("meters"),title)
        return Debt(h,r.optLong("mission"),r.optString("run"),cc).takeIf{h==key(day,cc)&&it.mission>0&&it.run.startsWith("FX")}
    }
    /** Passive reconciliation called only from B209's existing travel audit, never a new run or a re-submit. */
    suspend fun reconcileAtOrdinaryAudit(s:AutoAccessibilityService,e:AutomationEngine,day:String){
        val owner=AutoAccessibilityService.currentRunId
        if(!owner.startsWith("RT")&&!owner.startsWith("CH"))return
        val d=outstanding(s,day,System.currentTimeMillis()/60_000)?:return
        fun live()=AutoAccessibilityService.instance===s&&AutoAccessibilityService.currentRunId==owner&&AutoAccessibilityService.isRunning&&
            !AutoAccessibilityService.stopRequested&&TokyoDate.of()==day&&AccountSafetyStore.safeEpoch(s)!=null&&
            !MaxBoostCoordinator.visible(s)&&!MaxBoostCoordinator.hasPending(s,day,readOnly=true)
        if(!live()||ManualTomorrow.navigationFrame(s)==null)return
        fun safeFrame()=live()&&(ManualTomorrow.navigationFrame(s)!=null||ManualTomorrow.nativeShape(s,true)!=null)
        e.manualNative(::safeFrame){e.auditBoundParticipating(owner,setOf(d.card.key),true){card->
            if(card.key==d.card.key&&safeFrame())verifyOpen(s,e,day,d,::live)
        }}
    }
    suspend fun verifyOpen(s:AutoAccessibilityService,e:AutomationEngine,day:String,d:Debt,live:()->Boolean):Boolean{
        fun certain():Boolean{
            if(!live()||TokyoDate.of()!=day||AccountSafetyStore.safeEpoch(s)==null||ManualTomorrow.nativeShape(s,true)==null)return false
            val sheet=e.limitedDetail()
            return sheet.title?.let{Cards.sameListTitle(it,d.card.title)}==true&&TomorrowReservePolicy.day(sheet.period)==day&&sheet.attended
        }
        if(!certain())return false
        val u=Ui(s);val a=u.officialChallengeIdentity()?:return false
        if(!certain()||a.missionId!=d.mission||a.participationId==null||a.participationId<=0)return false
        delay(300)
        val b=u.officialChallengeIdentity()?:return false
        if(!certain()||!a.sameParticipation(b))return false
        return ReliableLedger.confirmFixedPlain(s,day,d,a.participationId)
    }
}
