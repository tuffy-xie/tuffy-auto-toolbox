package com.anapocket.auto

import kotlinx.coroutines.delay

/** Observe the real reservation identity and entitlement; a video unlock is never substituted for a read. */
internal object FixedTomorrowAudit{
    enum class Kind{ORIGINAL_RESERVED,ORIGINAL_BOUND_NO_RESUME_PROOF,PAGE_RESERVED_UNATTRIBUTED,NEW_OFFICIAL_VIDEO_OPTION,UNKNOWN}
    data class Facts(val targetDay:Boolean,val exactIdentity:Boolean,val nativeMission:Long,val participant:Long?,
        val officialReservedDay:Boolean,val videoOption:Boolean,val prior:Boolean,val boundMission:Long?,val boundParticipant:Long?=null,val conflict:Boolean=false)
    fun classify(a:Facts):Kind=when{
        !a.targetDay||!a.exactIdentity||a.nativeMission<=0->Kind.UNKNOWN
        a.conflict||a.prior&&a.boundMission!=a.nativeMission||a.boundParticipant!=null&&a.boundParticipant!=a.participant->Kind.UNKNOWN
        a.officialReservedDay&&a.participant!=null&&a.participant>0->
            if(a.prior&&a.boundParticipant==a.participant)Kind.ORIGINAL_RESERVED else Kind.PAGE_RESERVED_UNATTRIBUTED
        a.prior->Kind.ORIGINAL_BOUND_NO_RESUME_PROOF
        !a.officialReservedDay&&a.participant==null&&a.videoOption->Kind.NEW_OFFICIAL_VIDEO_OPTION
        else->Kind.UNKNOWN
    }
    data class View(val kind:Kind,val key:String)
    data class Origin(val mission:Long?=null,val participant:Long?=null,val conflict:Boolean=false)
    /** Only the unique initial action can establish provenance. Other action identities may veto, never repair it. */
    fun origin(row:org.json.JSONObject):Origin{
        val ads=row.optJSONArray("ads")?:return Origin()
        val all=(0 until ads.length()).map{ads.optJSONObject(it)?:return Origin(conflict=true)}
        val initial=all.filter{it.opt("initialJoin")==true}.singleOrNull()?:return Origin(conflict=true)
        if(all.any{!OfficialChallengeBinding.valid(row,it)})return Origin(conflict=true)
        val mission=initial.getJSONObject("officialBinding").optLong("missionId")
        if(all.any{it.getJSONObject("officialBinding").optLong("missionId")!=mission})return Origin(conflict=true)
        val participants=all.filter{it.has("officialReceiptIdentity")||it.opt("initialJoin")!=true}.map{
            OfficialChallengeBinding.participation(row,it)?.participationId?:return Origin(conflict=true)}
        if(participants.distinct().size>1)return Origin(conflict=true)
        val receipt=initial.optJSONObject("officialReceiptIdentity")
        if(receipt!=null&&(receipt.optString("source")!=OfficialChallengeBinding.SOURCE||
            receipt.optLong("observedAt")<=initial.optLong("startedAt")||
            initial.optLong("receiptObservedAt")<receipt.optLong("observedAt")))return Origin(conflict=true)
        val recorded=if(initial.opt("confirmed")==true&&initial.optString("state")==AdState.REWARD_CONFIRMED.name&&receipt!=null)
            OfficialChallengeBinding.participation(row,initial)?.participationId else null
        // Even an unconfirmed historical identity can rule out a different current participant.
        return Origin(mission,recorded,recorded==null&&participants.isNotEmpty())
    }
    internal fun unreadableReservation(labels:List<String>,parsed:String?):Boolean=
        parsed==null&&labels.any{Dist.normalize(it).contains("参加予約日")}
    /** No input capability: inspect only an already-open ordinary ANA sheet. Never manufacture an opening/close. */
    suspend fun visible(s:AutoAccessibilityService,e:AutomationEngine,slot:FixedSweepPlan.Slot,st:AppSettings,live:()->Boolean):View?{
        val target=TomorrowReservePolicy.target(slot.day)
        val w=ManualTomorrow.nativeShape(s,true)?:return null
        if(!live()||s.checkSelfPermission("android.permission.DUMP")!=android.content.pm.PackageManager.PERMISSION_GRANTED)return null
        val seq=s.fixedEventSeq.get()
        val a=e.tomorrowDetail();val title=a.title?:return null;val parsed=Cards.fromTitle(title)?:return null
        val cc=parsed
        if(!st.catOn(cc.cat)||cc.cat.longDistance||cc.meters==null||cc.meters !in 1..st.kmOf(cc.cat)*1000)return null
        val ui=Ui(s)
        // Pure value for the date parser. Never sets ReserveDay.active or grants original/manual business ownership.
        val periodContext=ReserveDay.Pass(slot.day,target,"")
        fun sheetKey():String? {
            val nodes=ui.foregroundNodes().filter{it.windowId==w&&it.isVisibleToUser&&it.packageName?.toString()==StartupPolicy.ANA}
            val date=nodes.singleOrNull{it.viewIdResourceName==StartupPolicy.ANA+":id/text_date"}?.let{ui.label(it)}?:return null
            return FixedCardCoverage.nativeSheetKey(periodContext,cc,date,nodes.map{ui.label(it)})
        }
        val full=sheetKey()?:return null
        val card=TomorrowCard(cc.cat,title,target.replace('-','/')) // store's title|date lookup, after strict page proof
        fun unread()=unreadableReservation(ui.foregroundNodes().filter{it.windowId==w&&it.isVisibleToUser}.map{ui.label(it)},a.reservedDay)
        if(unread())return View(Kind.UNKNOWN,full.take(12))
        val first=ui.officialChallengeIdentity()?:return null
        delay(250)
        val second=ui.officialChallengeIdentity()?:return null
        if(!live()||first!=second||s.fixedEventSeq.get()!=seq||ManualTomorrow.nativeShape(s,true)!=w||a!=e.tomorrowDetail()||unread()||sheetKey()!=full)return null
        val store=TomorrowReserveStore.of(s)
        val row=FixedSweepEvidence.travelRow(s,target,cc.key)
        val previous=store.cardState(target,TomorrowReservePolicy.identity(card))!=null||row!=null
        val orig=if(row?.optString("date")==target&&row.optString("key")==cc.key&&row.optString("reserveRunDay")==slot.day&&
            row.optString("reserveSource")==ReserveDay.SOURCE&&(row.optString("fixedSheetDateKey")==full||row.optString("fixedCardPeriodKey")==full))origin(row) else Origin()
        val kind=if(a.reservedDay!=null&&a.reservedDay!=target)Kind.UNKNOWN else
            classify(Facts(true,true,first.missionId,first.participationId,a.reservedDay==target,a.videoReserve&&!a.attended&&a.reservedDay==null,previous,orig.mission,orig.participant,orig.conflict))
        return View(kind,full.take(12))
    }
}
