package com.anapocket.auto

import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject

/** App-private, durable evidence for a physical ANA recovery. It never implies an official reward. */
internal object TaskRecoveryJournal {
    const val AREA="ana_private_task_recovery_v1"
    private const val OPEN="current_open"
    enum class Reason { RECENTS_RECOVERY, OPAQUE_REOPEN, AD_CANNOT_CLOSE, REWARD_STUCK, DAILY_LOADING,
        DAILY_UNCOUNTED, RESERVATION_RECOVERY, ERROR_BACK, STALLED_WATCH_BACK }
    enum class Action { OPEN_CARD, OFFICIAL_RESUME, WATCH_PROVIDER, CLOSE_PROVIDER, RECENTS, BACK }
    data class Subject(val title:String?=null,val meters:Int?=null,val cardCode:String?=null,val category:Cat?=null,
        val count:Int?=null,val points:Int?=null,val mission:Long?=null,val participant:Long?=null) {
        fun json()=JSONObject().put("title",title?.take(180)?:JSONObject.NULL)
            .put("meters",meters?.takeIf{it>0}?:JSONObject.NULL)
            .put("cardCode",cardCode?.takeIf{it.matches(Regex("[A-Za-z0-9_-]{1,48}"))}?:JSONObject.NULL)
            .put("category",category?.name?:JSONObject.NULL)
            .put("boostCount",count?.takeIf{it in 0..5}?:JSONObject.NULL)
            .put("offeredPoints",points?.takeIf{it>0}?:JSONObject.NULL)
            .put("mission",mission?.takeIf{it>0}?:JSONObject.NULL)
            .put("participant",participant?.takeIf{it>0}?:JSONObject.NULL)
    }
    data class ClosingTask(val worker:String?=null,val index:Int?=null,val started:Long?=null,val subject:Subject?=null,
        val cardKey:String?=null,val lastAction:Action?=null,val exactOpenId:String?=null,
        val dailyPositionBefore:Int?=null,val actionElapsed:Long?=null) {
        fun json()=JSONObject().put("worker",worker?.takeIf{
                UnifiedSweepFacts.id(it,"CH")||UnifiedSweepFacts.id(it,"AD")||UnifiedSweepFacts.id(it,"RT")
            }?:JSONObject.NULL)
            .put("index",index?.takeIf{it>0}?:JSONObject.NULL).put("started",started?.takeIf{it>0}?:JSONObject.NULL)
            .put("subject",subject?.json()?:JSONObject.NULL).put("cardKey",cardKey?.take(240)?:JSONObject.NULL)
            .put("lastAction",lastAction?.name?:JSONObject.NULL).put("exactOpenId",exactOpenId?:JSONObject.NULL)
             .put("dailyPositionBefore",dailyPositionBefore?.takeIf{it in 0..25}?:JSONObject.NULL)
             .put("actionElapsed",actionElapsed?.takeIf{it>0L}?:JSONObject.NULL)
    }
    /** Receipt of a successful FULL SQLite transaction and positive re-read; held only by its own recovery port. */
    class Ack internal constructor(internal val key:String,internal val scope:Owner,internal val original:Surface,
        internal val originalActivityOpen:String?,internal val challenge:ChallengeEdge?=null)
    internal data class ChallengeEdge(val category:Cat,val key:String,val worker:String,val index:Int,val started:Long){
        fun matches(row:JSONObject,ad:JSONObject)=row.optString("key")==key&&row.optString("cat")==category.name&&
            ad.optString("runId")==worker&&ad.optInt("index")==index&&ad.optLong("startedAt")==started
        fun matchesTerminal(row:JSONObject):Boolean {
            val ads=row.optJSONArray("ads")?:return false
            val latest=ads.optJSONObject(ads.length()-1)?:return false
            return matches(row,latest)&&row.optString("state")=="UNCONFIRMED"&&latest.optString("state")=="UNCONFIRMED"&&
                latest.optLong("finishedAt")>=started&&!latest.optBoolean("confirmed")&&
                latest.optString("dispatchPhase")=="DISPATCHED"&&latest.optBoolean("adDepartureObserved")
        }
        companion object{
            fun from(task:ClosingTask?):ChallengeEdge? {
                val source=task?:return null
                val cat=source.subject?.category?:return null
                val key=source.cardKey?.takeIf{it.isNotBlank()}?:return null
                val worker=source.worker?.takeIf{UnifiedSweepFacts.id(it,"CH")}?:return null
                val index=source.index?.takeIf{it>0}?:return null
                val started=source.started?.takeIf{it>0L}?:return null
                return ChallengeEdge(cat,key,worker,index,started).takeIf{source.lastAction==Action.WATCH_PROVIDER}
            }
        }
    }
    data class Owner(val token:UiOwnership.Token,val day:String,val target:String,val pass:ReserveDay.Pass?)
    data class Surface(val window:Int,val generation:Long,val activity:String,val risk:Long,val provider:Boolean)
    data class Opening(val id:String,val scope:Owner,val worker:String,val planned:Subject,val ordinaryNonce:String?=null)
    class OpenPanel internal constructor(val open:Opening,internal val surface:Surface,internal val card:CurrentOfficialResume.Card)
    class OrdinaryOpenPanel internal constructor(val open:Opening,val surface:Surface,val card:CurrentOfficialResume.Card,
        internal val edge:OrdinaryCardOpen.Edge)
    data class OpenPurpose(val worker:String,val expected:Subject,val live:()->Boolean)
    private data class LiveRecovery(val ack:Ack,val reopenedAt:Long,val nativeEvent:ForegroundActivityEvent,val foreign:Long,
        val attached:String?=null,val returned:CurrentOfficialResume.Card?=null)
    @Volatile private var liveRecovery:LiveRecovery?=null
    private data class RuntimeOpened(val opened:Opening,val card:CurrentOfficialResume.Card)
    @Volatile private var liveOpen:RuntimeOpened?=null
    private data class NoInputAck(val lease:UiOwnership.Token,val session:String,val exact:String)
    private val noInputAcks=java.util.concurrent.ConcurrentHashMap<String,NoInputAck>()
    fun liveOpenedForResume(svc:AutoAccessibilityService,scope:CurrentOfficialResume.Scope):CurrentOfficialResume.Card? =
        liveOpen?.takeIf{owned(svc,it.opened.scope)&&it.opened.scope.token.run==scope.owner&&
            it.opened.scope.day==scope.day&&it.card.validFor(scope)}?.card
    fun exactOpening(svc:AutoAccessibilityService,target:String,category:Cat,title:String,meters:Int):Opening? {
        val found=liveOpen?:return null
        if(!owned(svc,found.opened.scope)||found.card.day!=target||found.card.cat!=category||
            found.card.meters!=meters||!Cards.sameListTitle(found.card.title,title))return null
        return found.opened
    }
    /** Unlike a title/clock lookup, only a currently visible, authoritative M/P pair can carry an OPEN through recovery. */
    suspend fun exactOpenOnCurrentPanel(svc:AutoAccessibilityService,pass:ReserveDay.Pass,category:Cat):OpenPanel? {
        val found=liveOpen?:return null
        if(!owned(svc,found.opened.scope)||found.opened.scope.pass!==pass||found.card.cat!=category||
            found.card.mission==null||found.card.participant==null)return null
        val pin=surface(svc,found.opened.scope)?.takeUnless{it.provider}?:return null
        val ui=Ui(svc)
        val one=ui.officialChallengeIdentity()?:return null
        kotlinx.coroutines.delay(350)
        if(liveOpen!==found||!sameSurface(svc,found.opened.scope,pin))return null
        val two=ui.officialChallengeIdentity()?:return null
        return OpenPanel(found.opened,pin,found.card).takeIf{one==two&&two.missionId==found.card.mission&&
            two.participationId==found.card.participant&&liveOpen===found&&sameSurface(svc,found.opened.scope,pin)}
    }
    fun sameOpenPanel(svc:AutoAccessibilityService,pinned:OpenPanel)=liveOpen?.let{
        it.opened===pinned.open&&it.card==pinned.card
    }==true&&sameSurface(svc,pinned.open.scope,pinned.surface)

    internal fun promoteCurrentOpen(current:CurrentOfficialResume.Card,verified:OfficialChallengeIdentity,
        dispatchedMission:Long,verifiedNativeOrdinal:Int?):CurrentOfficialResume.Card? {
        val participant=verified.participationId?.takeIf{it>0}?:return null
        if(verified.missionId<=0||verified.missionId!=dispatchedMission||verifiedNativeOrdinal!=0||
            verified.boostCount?.let{it!=verifiedNativeOrdinal}==true||
            current.mission?.let{it!=verified.missionId}==true||
            current.participant?.let{it!=participant}==true)return null
        return current.copy(mission=verified.missionId,participant=participant)
    }
    /** One actual just-accepted initial join enriches only the exact live OPEN, never guessed past records. */
    fun confirmedCurrentJoin(svc:AutoAccessibilityService,open:Opening?,row:JSONObject,attempt:JSONObject,
        verified:OfficialChallengeIdentity,verifiedNativeOrdinal:Int?,live:()->Boolean) {
        if(open==null||!live())return
        val found=liveOpen?.takeIf{it.opened===open}?:return
        val fixed=attempt.optJSONObject("officialBinding")?:return
        val observed=attempt.optJSONObject("officialReceiptIdentity")?:return
        val worker=attempt.optString("runId")
        if(row.optString("date")!=open.scope.target||row.optString("cat")!=found.card.cat.name||
            row.optInt("meters")!=found.card.meters||!Cards.sameListTitle(row.optString("title"),found.card.title)||
            row.optString("runId")!=worker||fixed.optString("controllerRun")!=open.scope.token.run||
            (open.worker!=worker&&(open.scope.pass==null||open.worker!=open.scope.token.run))||
            !attempt.optBoolean("initialJoin")||!attempt.optBoolean("confirmed")||
            observed.optLong("missionId")!=verified.missionId||observed.optLong("participationId")!=verified.participationId||
            observed.optString("source")!=OfficialChallengeBinding.SOURCE)return
        val learned=promoteCurrentOpen(found.card,verified,fixed.optLong("missionId"),verifiedNativeOrdinal)?:return
        val pin=surface(svc,open.scope)?.takeUnless{it.provider}?:return
        if(open.ordinaryNonce!=null){
            // The official business receipt already passed its own checks above. Missing OPEN diagnostics do not veto live M/P.
            if(sameSurface(svc,open.scope,pin)&&liveOpen===found&&live())liveOpen=RuntimeOpened(open,learned)
            return
        }
        readSafely{
            val changed=ReliableLedger.mutate(svc,AREA,open.scope.day,open.id){prior->
                if(prior==null||prior.optString("state")!="OPENED"||prior.optString("controller")!=open.scope.token.run||
                    prior.optString("worker")!=open.worker||liveOpen!==found||!sameSurface(svc,open.scope,pin)||!live())null
                else {
                    val actual=Subject(learned.title,learned.meters,category=learned.cat,count=0,
                        mission=learned.mission,participant=learned.participant).json()
                    val nonce=open.ordinaryNonce
                    if(nonce==null)prior.put("actual",actual).put("initialReceiptAttempt",ResumeQuota.attemptOf(attempt))
                    else if(sameOrdinaryIntent(prior,open,OrdinaryCardOpen.OPENED))
                        OrdinaryCardOpen.addConfirmedJoin(prior,nonce,actual,ResumeQuota.attemptOf(attempt))
                    else null
                }
            }?:return@readSafely
            if(ReliableLedger.readForDisplay(svc,AREA,open.scope.day,open.id)==changed.toString()&&
                sameSurface(svc,open.scope,pin)&&liveOpen===found&&live())liveOpen=RuntimeOpened(open,learned)
        }
    }
    fun nativeScopeBeforeResume(svc:AutoAccessibilityService,scope:CurrentOfficialResume.Scope):CurrentOfficialResume.Card? {
        val current=liveOpen?:return null
        val link=liveRecovery?:return null
        if(!owned(svc,current.opened.scope)||current.opened.scope.token.run!=scope.owner||
            current.opened.scope.day!=scope.day||current.opened.scope.target!=scope.target||
            !current.card.validFor(scope)||link.ack.scope!=current.opened.scope||link.ack.originalActivityOpen!=current.opened.id||
            !hasLiveNormalReopen(svc,link.ack))return null
        val event=svc.activityEvent?:return null
        if(event.pkg!=StartupPolicy.ANA||!MaxBoostDialogPolicy.nativeHost(event.component)||
            (event!=link.nativeEvent&&(event.sequence!=link.nativeEvent.sequence+1||event.atUptime<=link.nativeEvent.atUptime)))return null
        return current.card
    }
    suspend fun bindGenuineOpen(svc:AutoAccessibilityService,t:Opening,live:()->Boolean) {
        if(!owned(svc,t.scope)||!live())return
        val pin=surface(svc,t.scope)?:return
        val item=evidence(svc,t.scope,pin)?.takeIf{it.second}?.first?:return
        val title=item.title?:return
        val meters=item.meters?:return
        val cat=item.category?:return
        if(t.planned.title?.let{Cards.sameListTitle(it,title)}!=true||t.planned.meters!=meters||t.planned.category!=cat)return
        val ui=Ui(svc)
        val snapshot=ui.foregroundNodes().filter{it.windowId==pin.window&&it.isVisibleToUser&&it.packageName?.toString()==StartupPolicy.ANA}
        val fields=snapshot.filter{it.viewIdResourceName==StartupPolicy.ANA+":id/text_date"}
        if(fields.size!=1||!ReserveDay.detailDate(ui.label(fields.single()),snapshot.map(ui::label),t.scope.target))return
        val id=ui.officialChallengeIdentity()
        if(!sameSurface(svc,t.scope,pin)||!live())return
        val enriched=item.copy(mission=id?.missionId,participant=id?.participationId)
        val changed=ReliableLedger.mutate(svc,AREA,t.scope.day,t.id){prior->
            if(prior==null||prior.optString("state")!="OPENED"||!sameSurface(svc,t.scope,pin)||!live())null
            else prior.put("actual",enriched.json()).put("identifiedAt",System.currentTimeMillis())
                .put("openWindow",pin.window).put("openActivity",pin.activity).put("openGeneration",pin.generation)
        }?:return
        if(ReliableLedger.readForDisplay(svc,AREA,t.scope.day,t.id)!=changed.toString()||!sameSurface(svc,t.scope,pin))return
        liveOpen=RuntimeOpened(t,CurrentOfficialResume.Card(t.scope.target,cat,title,meters,id?.missionId,id?.participationId))
    }

    /** No caller may infer an official result from launcher acceptance. This is one physical launch from
     * the exact verified Recents successor, followed by causal native foreground and durable readback. */
    suspend fun launchAfterVerifiedRemoval(svc:AutoAccessibilityService,ui:Ui,ack:Ack?,stillRemoved:(()->Boolean)?,
        live:()->Boolean):Boolean {
        if(ack==null||stillRemoved==null)return false
        val prepare=OrdinaryAndroidEntry.anaIntent(svc,OrdinaryAndroidEntry.Launch.ORIGINAL_DAILY)
            ?.takeIf{it.component?.packageName==StartupPolicy.ANA}?:return false
        val launch=afterVerifiedRemoval(
            alive={live()&&owned(svc,ack.scope)},removed=stillRemoved,
            send={current->ui.recoveryLaunch(ack.scope.token,prepare,current)},
            await={kotlinx.coroutines.delay(400);ui.refreshCache()},
            observed={edge->observeRecoveryLaunch(svc,ack,edge)})
        if(!launch)Logger.w("RECOVERY","incident="+ack.key+" verified_reopen_missing; kept_protected=true")
        return launch
    }

    private fun observeRecoveryLaunch(svc:AutoAccessibilityService,ack:Ack,edge:Long):Boolean? {
        val pin=surface(svc,ack.scope)?:return null
        val event=svc.activityEvent?:return null
        if(pin.provider||event.pkg!=StartupPolicy.ANA||event.component!=pin.activity||event.window!=pin.window||
            event.atUptime<=edge)return null
        return normalReopenObserved(svc,ack,edge)
    }
    /** The native-daily mode already owns a durable, launch-only ticket from a positively classified Home surface.
     * It uses the same observation/commit verifier, never a second physical launch. */
    suspend fun awaitVerifiedNativeLaunch(svc:AutoAccessibilityService,ui:Ui,ack:Ack?,edge:Long,live:()->Boolean):Boolean {
        if(ack==null||edge<=0L)return false
        repeat(12){
            if(!owned(svc,ack.scope)||!live())return false
            observeRecoveryLaunch(svc,ack,edge)?.let{return it}
            kotlinx.coroutines.delay(250);ui.refreshCache()
        }
        return false
    }

    /** Null = native event not observed yet. False = observed but failed verification or durable readback. */
    internal suspend fun afterVerifiedRemoval(alive:()->Boolean,removed:()->Boolean,
        send:(()->Boolean)->Long?,await:suspend ()->Unit,observed:(Long)->Boolean?,polls:Int=50):Boolean {
        fun valid()=alive()&&removed()&&alive()
        if(!valid())return false
        val edge=send(::valid)?.takeIf{it>0L}?:return false
        repeat(polls){
            if(!alive())return false
            observed(edge)?.let{return it}
            await()
        }
        return alive()&&observed(edge)==true
    }

    /** Called only by the managed executor after individually verified removal, actual launch and observed ANA.
     * Evidence prepared before Recents does not enter this state by itself. */
    fun normalReopenObserved(svc:AutoAccessibilityService,ack:Ack,launchEdgeUptime:Long):Boolean=readSafely{
        val foreign=svc.anaForeignWindowSequence.get()
        val pin=surface(svc,ack.scope)?:return@readSafely false
        val event=svc.activityEvent?:return@readSafely false
        if(pin.provider||event.pkg!=StartupPolicy.ANA||event.component!=pin.activity||event.window!=pin.window||
            launchEdgeUptime<=0L||event.atUptime<=launchEdgeUptime||event.atUptime>SystemClock.uptimeMillis())return@readSafely false
        val now=System.currentTimeMillis()
        val updated=ReliableLedger.mutate(svc,AREA,ack.scope.day,ack.key){old->
            if(old==null||old.optString("state")!="PROTECTED_PENDING"||old.has("normalReopenAt")||
                !sameSurface(svc,ack.scope,pin)||svc.activityEvent!=event)null else old.put("normalReopenAt",now)
                .put("nativeLaunchEdgeUptime",launchEdgeUptime).put("nativeReopenWindow",pin.window).put("nativeReopenEvent",event.sequence)
                .put("observationSession",svc.resumeObservationSession)
        }?:return@readSafely false
        if(ReliableLedger.readForDisplay(svc,AREA,ack.scope.day,ack.key)!=updated.toString()||
            !sameSurface(svc,ack.scope,pin))return@readSafely false
        if(svc.activityEvent!=event)return@readSafely false
        liveRecovery=LiveRecovery(ack,now,event,foreign)
        Logger.i("RECOVERY","incident="+ack.key+" normal_reopen_observed; official_result_pending")
        true
    }==true
    fun hasLiveNormalReopen(svc:AutoAccessibilityService,ack:Ack):Boolean {
        val state=liveRecovery?:return false
        return state.ack===ack&&owned(svc,ack.scope)&&System.currentTimeMillis()-state.reopenedAt in 0..60_000L
    }
    // The native event observed at the confirmed relaunch, not whichever event is now foreground.
    fun reopenedHomeAnchor(svc:AutoAccessibilityService,ack:Ack)=liveRecovery?.takeIf{
        it.ack===ack&&it.nativeEvent.component==MaxBoostDialogPolicy.ACTIVITY&&
            it.foreign==svc.anaForeignWindowSequence.get()&&ack.original.risk==AccountSafetyStore.changeSerial&&
            hasLiveNormalReopen(svc,ack)
    }?.nativeEvent

    /** Derive only from the same currently owned terminal watch read at the pre-removal edge.
     * Its negative anti-replay fact has no dependency on future diagnostic incident attachment. */
    internal fun physicalWatchFrontier(owner:Owner,edge:ChallengeEdge,original:JSONObject,
        ordinal:Int):CurrentOfficialResume.OwnedWatchFrontier? {
        if(owner.token.app!="ANA"||ordinal !in 1..5||!edge.matchesTerminal(original)||
            original.optString("date")!=owner.target||original.optInt("boost")!=ordinal-1)return null
        val ads=original.optJSONArray("ads")?:return null
        val ad=ads.optJSONObject(ads.length()-1)?:return null
        val binding=ad.optJSONObject("officialBinding")?:return null
        if(ad.optBoolean("initialJoin")||ad.optBoolean("officialNoGain")||ad.has("officialReceiptIdentity")||
            binding.optString("controllerRun")!=owner.token.run||binding.optInt("boostBefore",-1)!=ordinal-1)return null
        val exact=OfficialChallengeBinding.participation(original,ad)?:return null
        return CurrentOfficialResume.OwnedWatchFrontier(owner.day,owner.target,owner.token.run,edge.category,
            exact.missionId,exact.participationId?:return null,ordinal,ResumeQuota.attemptOf(ad))
    }
    /** Arm linkage at the real resumed native prompt before its next action; no attachment from later title resemblance. */
    fun attachCurrent(svc:AutoAccessibilityService,scope:CurrentOfficialResume.Scope,token:String,prompt:NativeResumeHandler.Scene):Ack?=readSafely{
        val link=liveRecovery?:return@readSafely null
        val observed=svc.activityEvent?:return@readSafely null
        if(link.attached!=null||!owned(svc,link.ack.scope)||!hasLiveNormalReopen(svc,link.ack)||
            link.ack.scope.token.run!=scope.owner||link.ack.scope.day!=scope.day||link.ack.scope.target!=scope.target||
            observed.pkg!=StartupPolicy.ANA||observed.window!=prompt.window||observed.component!=prompt.activity||
            (observed!=link.nativeEvent&&(observed.sequence!=link.nativeEvent.sequence+1||
                observed.atUptime<=link.nativeEvent.atUptime))||
            FocusedOwnedWindow.window(svc,StartupPolicy.ANA)!=prompt.window)return@readSafely null
        val saved=ReliableLedger.mutate(svc,AREA,scope.day,link.ack.key){old->
            if(old==null||old.optString("state")!="PROTECTED_PENDING"||old.optLong("normalReopenAt")!=link.reopenedAt||
                old.has("currentSession")||!owned(svc,link.ack.scope)||svc.activityEvent!=observed||
                DetailEvents.generation()!=prompt.generation)null
            else old.put("currentSession",token).put("currentAttachedAt",System.currentTimeMillis())
        }?:return@readSafely null
        if(saved.optString("currentSession")!=token)return@readSafely null
        liveRecovery=link.copy(attached=token)
        link.ack
    }
    fun withdrawUnsentLink(svc:AutoAccessibilityService,link:Ack,token:String) {
        val a=liveRecovery?:return
        if(a.ack!==link||a.attached!=token||a.returned!=null||!hasLiveNormalReopen(svc,link))return
        val reset=readSafely{ReliableLedger.mutate(svc,AREA,link.scope.day,link.key){old->
            if(old==null||old.optString("currentSession")!=token||old.has("verifiedMaxAndListAt")||!owned(svc,link.scope))null
            else{
                old.remove("currentSession")
                old.remove("currentAttachedAt")
                old.put("lastUnsentAttachment",token)
            }
        }}
        if(reset!=null&&liveRecovery===a)liveRecovery=a.copy(attached=null)
    }
    fun commitMeasuredRoute(svc:AutoAccessibilityService,link:Ack,ticket:CurrentOfficialResume.Ticket,card:CurrentOfficialResume.Card,
        list:CurrentOfficialResume.ListReturn,live:()->Boolean):Boolean=readSafely{
        val current=liveRecovery?:return@readSafely false
        if(current.ack!==link||current.attached!=ticket.token||current.returned!=null||!owned(svc,link.scope)||!live()||
            card.day!=link.scope.target||list.day!=card.day||list.cat!=card.cat||list.position.isBlank()||
            FocusedOwnedWindow.window(svc,StartupPolicy.ANA)!=list.id)return@readSafely false
        val now=System.currentTimeMillis()
        val committed=ReliableLedger.finishPrivateRecoveryPair(svc,link.scope.day,link.key){currentState,fault->
            if(!owned(svc,link.scope)||!live()||FocusedOwnedWindow.window(svc,StartupPolicy.ANA)!=list.id||
                fault.optString("state")!="PROTECTED_PENDING"||fault.optString("currentSession")!=ticket.token||
                fault.optString("incidentKey")!=link.key||fault.optLong("normalReopenAt")!=current.reopenedAt)
                return@finishPrivateRecoveryPair null
            measuredRouteRecords(currentState,fault,link.key,ticket,card,list,now)
        }
        if(!committed)return@readSafely false
        liveRecovery=current.copy(returned=card)
        true
    }==true

    internal fun measuredRouteRecords(currentState:JSONObject,fault:JSONObject,incident:String,
        ticket:CurrentOfficialResume.Ticket,card:CurrentOfficialResume.Card,list:CurrentOfficialResume.ListReturn,
        now:Long):Pair<JSONObject,JSONObject>? {
        if(fault.optString("incidentKey")!=incident||fault.optString("currentSession")!=ticket.token||
            fault.optString("state")!="PROTECTED_PENDING"||!list.matches(ticket.scope,card))return null
        val routed=CurrentOfficialResume.routeState(currentState,ticket,list,now)?:return null
        val active=routed.getJSONObject("active")
        if(active.optJSONObject("offer")?.optJSONObject("card")?.toString()!=card.json().toString())return null
        active.put("linkedIncident",incident)
        val measured=JSONObject(fault.toString()).put("currentOfficialCard",card.json()).put("verifiedMaxAndListAt",now)
            .put("verifiedListDay",list.day).put("verifiedListCategory",list.cat.name)
            .put("verifiedListWindow",list.id).put("verifiedListPosition",list.position)
        return routed to measured
    }

    fun hasLiveMeasuredReturn(svc:AutoAccessibilityService,ack:Ack,token:String):Boolean =
        liveRecovery?.let{it.ack===ack&&it.attached==token&&it.returned!=null&&owned(svc,ack.scope)}==true

    suspend fun adoptAfterMeasuredReturn(svc:AutoAccessibilityService,engine:AutomationEngine,
        limits:Map<Cat,Int>,live:()->Boolean):Boolean {
        val scope=owner(svc)?:return false
        if(!live()||limits.isEmpty())return false
        val previous=CurrentOfficialResumeStore.read(svc)?.optJSONObject("active")?:return false
        val typed=CurrentOfficialResume.Scope(scope.day,scope.target,scope.token.run,
            if(scope.pass==null)CurrentOfficialResume.Rail.TODAY else CurrentOfficialResume.Rail.TOMORROW,true,limits)
        if(previous.optString("phase")!=CurrentOfficialResume.Phase.ROUTED.name||
            previous.has("queueEvidence")||previous.optString("queueKey")!=typed.queueKey()||
            previous.optString("owner")==scope.token.run||previous.optString("adoptedBy")==scope.token.run)return false
        val cat=Cat.ofName(previous.optString("listCategory"))?:return false
        val measured=engine.observeSharedCategoryStamp(cat,scope.target,{live()&&owned(svc,scope)},scope.pass)?:return false
        val list=CurrentOfficialResume.ListReturn(measured.window,measured.day,measured.category,measured.position)
        if(list.position!=previous.optString("listPosition")||!live())return false
        return CurrentOfficialResumeStore.adoptQueue(svc,typed,previous.optString("token"),list){
            live()&&owned(svc,scope)&&FocusedOwnedWindow.window(svc,StartupPolicy.ANA)==list.id
        }
    }
    /** User's requested fallback: a genuinely clean, exact current list can release navigation alone.
     * This does not confirm MAX, a receipt, an old card, or give a read-only caller dispatch authority. */
    suspend fun navigationOnlyReturn(svc:AutoAccessibilityService,engine:AutomationEngine,limits:Map<Cat,Int>,
        expected:Cat?=null,onlyRecovery:Boolean=false,callerRecovery:Ack?=null,
        live:()->Boolean):CurrentOfficialResume.ListReturn? {
        val scope=owner(svc)?:return null
        if(!live()||limits.isEmpty()||scope.pass?.let{it.manualUnit!=null||it.gridContinue!=null}==true)return null
        val prior=CurrentOfficialResumeStore.read(svc)?.optJSONObject("active")
        val typed=CurrentOfficialResume.Scope(scope.day,scope.target,scope.token.run,
            if(scope.pass==null)CurrentOfficialResume.Rail.TODAY else CurrentOfficialResume.Rail.TOMORROW,true,limits)
        val revision=Prefs.fixedRevision.get()
        fun exactCaller(r:LiveRecovery):Boolean=callerRecovery===r.ack&&expected!=null&&
            (scope.pass!=null||r.ack.challenge?.category==expected)
        fun authenticatedLink(r:LiveRecovery):Boolean =
            (prior?.optJSONObject("reopened")?.optString("incident")==r.ack.key||exactCaller(r))&&
                r.ack.scope==scope&&hasLiveNormalReopen(svc,r.ack)
        val recovery=liveRecovery?.takeIf(::authenticatedLink)
        if(onlyRecovery&&recovery==null)return null
        if(!CurrentOfficialResume.exceptionalListHandoff(prior,typed,recovery!=null)||
            !CurrentOfficialResume.canAdoptSafeList(prior,scope.token.run,recovery!=null))return null
        val start=surface(svc,scope)?.takeUnless{it.provider}?:return null
        val legacy=NativeResumeEpisode.pendingEdgeFingerprint(svc)
        fun nativeClear()=live()&&owned(svc,scope)&&Prefs.fixedLive(revision)&&sameSurface(svc,scope,start)&&
            CurrentResumeUiConflict.unobstructedList(svc,scope.day,start.window)
        if(!nativeClear()||OfficialAdStore.attempts(svc,scope.day,readOnly=true).any{!it.terminal})return null
        val allowed=if(expected==null)limits.keys else limits.keys.intersect(setOf(expected))
        val list=verifiedNavigationList(typed,start.window,::nativeClear){
            engine.measureCurrentOfficialList(allowed,scope.target,scope.pass,::nativeClear)
        }?:return null
        val verifiedReturn=recovery?.takeIf{r->liveRecovery===r&&hasLiveNormalReopen(svc,r.ack)&&
            svc.activityEvent?.let{a->a.pkg==StartupPolicy.ANA&&a.window==list.id&&
                (a==r.nativeEvent||a.sequence==r.nativeEvent.sequence+1&&a.atUptime>r.nativeEvent.atUptime)}==true}
        if(onlyRecovery&&verifiedReturn==null)return null
        val previouslyBoundCat=prior?.optJSONObject("offer")?.optJSONObject("card")?.optString("cat")
            ?.takeIf{it.isNotBlank()}?.let{Cat.ofName(it)}
        // A current caller's exact acknowledged watch category takes precedence over an older prior episode.
        val measuredCaller=verifiedReturn?.takeIf(::exactCaller)
        val sourceCategory=measuredCaller?.let{expected}?:previouslyBoundCat
        val ticket=verifiedReturn?.takeIf{incidentCategoryMatches(sourceCategory,list.cat)}
        if(onlyRecovery&&callerRecovery!=null&&ticket?.ack!==callerRecovery)return null
        val neutral=CurrentResumeUiConflict.witnessedNeutralList(svc,scope.day,list.id)?:return null
        val token=java.util.UUID.randomUUID().toString()
        val saved=CurrentOfficialResumeStore.navigationReturn(svc,typed,list,token,System.currentTimeMillis(),
            prior?.toString(),ticket?.ack?.key,ticket?.reopenedAt,neutral,legacy,verifiedReturn!=null){
            nativeClear()&&NativeResumeEpisode.pendingEdgeFingerprint(svc)==legacy&&
                svc.activityEvent?.sequence==neutral.sequence&&
                OfficialAdStore.attemptsInLedger(svc,scope.day,readOnly=true).none{!it.terminal}
        }
        if(!saved)return null
        Logger.i("RECOVERY","run="+scope.token.run+" verified_actual_selected_list_without_resume_or_receipt old_business_result_unverified")
        return list
    }

    internal fun incidentCategoryMatches(knownOriginal:Cat?,measured:Cat)=knownOriginal!=null&&knownOriginal==measured

    /** Runtime navigation proof only; it neither resolves the old ad nor claims the incident is finished. */
    internal data class RecoveredWatch(val routeToken:String,val incident:String,val edge:ChallengeEdge,val raw:String)

    /** Re-read exact challenge and private recovery records in the continuation's actual archived route lineage.
     * A replaced token alone never transfers any exemption, and this read does not update either journal. */
    internal fun rebaseRecoveredWatches(scope:CurrentOfficialResume.Scope,state:JSONObject,token:String,
        previousToken:String?,previous:Map<String,RecoveredWatch>,newWatch:RecoveredWatch?,
        row:(String)->JSONObject?,fault:(String)->JSONObject?):Map<String,RecoveredWatch> {
        if(!scope.valid()||scope.rail!=CurrentOfficialResume.Rail.TODAY||token.isBlank())return emptyMap()
        val active=state.optJSONObject("active")?:return emptyMap()
        val history=state.optJSONObject("history")
        fun routeOf(route:JSONObject?,id:String):Boolean=route!=null&&route.optString("token")==id&&
            route.optString("owner")==scope.owner&&route.optString("sourceDay")==scope.day&&
            route.optString("targetDay")==scope.target&&route.optString("listDay")==scope.target&&
            route.optString("queueKey")==scope.queueKey()&&route.optString("phase")==CurrentOfficialResume.Phase.ROUTED.name
        fun nativeRoutedCard(route:JSONObject):JSONObject? {
            val offer=route.optJSONObject("offer")?:return null
            val card=offer.optJSONObject("card")?:return null
            val category=Cat.ofName(card.optString("cat"))?:return null
            val opened=route.optLong("openedAt")
            return card.takeIf{!route.optBoolean("navigationOnly")&&route.optString("rail")==scope.rail.name&&
                route.optBoolean("accepted")&&opened>0L&&route.optLong("routedAt")>=opened&&offer.optInt("count")==5&&offer.optBoolean("max")&&
                route.optJSONObject("nativeActions")?.optJSONObject("MAX_5")?.optString("phase")=="ACCEPTED"&&
                route.optString("listCategory")==category.name&&card.optString("day")==scope.target&&
                card.optString("title").isNotBlank()&&scope.allowedCard(category,card.optInt("meters"))&&
                route.optString("listPosition").isNotBlank()&&route.optInt("listWindow",-1)>=0}
        }
        fun officialRoute(route:JSONObject,saved:JSONObject,incident:String):Boolean {
            val card=nativeRoutedCard(route)?:return false
            return saved.optString("incidentKey")==incident&&saved.optString("controller")==scope.owner&&
                saved.optString("sourceDay")==scope.day&&saved.optString("targetDay")==scope.target&&
                saved.optString("currentSession")==route.optString("token")&&
                saved.optLong("normalReopenAt") in 1..route.optLong("openedAt")&&
                saved.optLong("verifiedMaxAndListAt")==route.optLong("routedAt")&&saved.optString("verifiedListDay")==scope.target&&
                saved.optString("verifiedListCategory")==card.optString("cat")&&
                saved.optInt("verifiedListWindow",-1)==route.optInt("listWindow")&&
                saved.optString("verifiedListPosition")==route.optString("listPosition")&&
                saved.optJSONObject("currentOfficialCard")?.toString()==card.toString()&&
                (saved.optString("state")=="PROTECTED_PENDING"||saved.optString("state")=="WORK_RETURNED"&&
                    saved.optString("closureController")==scope.owner)
        }
        fun proof(w:RecoveredWatch,route:JSONObject?):Boolean {
            if(!routeOf(route,w.routeToken)||route==null||CurrentOfficialResume.realIncidentId(route)!=w.incident||
                route.optString("listCategory")!=w.edge.category.name||
                route.optString("listPosition").isBlank()||route.optInt("listWindow",-1)<0)return false
            val noModal=route.optBoolean("navigationOnly")
            if(noModal){
                val native=route.optJSONObject("navigationListEvidence")?:return false
                if(native.optString("sourceDay")!=scope.day||native.optInt("window",-1)!=route.optInt("listWindow")||
                    native.optString("shape")!="NATIVE_LIST"||native.optLong("sequence")<=0L||native.optLong("elapsed")<=0L||
                    native.optString("observationSession").isBlank())return false
            }
            val current=row(w.edge.key)?:return false
            if(current.toString()!=w.raw||current.optString("date")!=scope.target||
                !scope.allowedCard(w.edge.category,current.optInt("meters"))||!w.edge.matchesTerminal(current)||
                (ResumeQuota.stored(current)&&ResumeQuota.sent(current)>0&&!ResumeQuota.ended(current)))return false
            val saved=fault(w.incident)?:return false
            val task=saved.optJSONObject("task")?:return false
            val reopened=saved.optLong("normalReopenAt")
            if(reopened !in w.edge.started..route.optLong("routedAt")||
                (if(noModal)route.optLong("navigationReopenAt")!=reopened else !officialRoute(route,saved,w.incident))||
                saved.optString("incidentKey")!=w.incident||saved.optString("controller")!=scope.owner||
                saved.optString("sourceDay")!=scope.day||saved.optString("targetDay")!=scope.target||
                saved.optString("reason")!=Reason.AD_CANNOT_CLOSE.name||saved.optString("requestedAction")!=Action.RECENTS.name||
                task.optString("lastAction")!=Action.WATCH_PROVIDER.name||task.optString("cardKey")!=w.edge.key||
                task.optString("worker")!=w.edge.worker||task.optInt("index")!=w.edge.index||
                task.optLong("started")!=w.edge.started||task.optJSONObject("subject")?.optString("category")!=w.edge.category.name)return false
            return when(saved.optString("state")){
                "PROTECTED_PENDING"->true
                "WORK_RETURNED"->saved.optString("closureController")==scope.owner&&
                    saved.optString("verifiedListCategory")==w.edge.category.name&&saved.optString("verifiedListDay")==scope.target&&
                    (if(noModal)saved.optString("closure")=="NAVIGATION_CLEAR_NOT_OFFICIAL_RECEIPT"&&
                        saved.optString("priorTaskResult")=="UNVERIFIED"
                    else saved.optString("priorTaskResult") in setOf("UNVERIFIED","SAME_VISIBLE_CARD_NOT_A_RECEIPT"))
                else->false
            }
        }
        val fresh=newWatch?.takeIf{it.routeToken==token&&proof(it,active)}
        val linked=CurrentOfficialResume.realIncidentId(active)
        // A genuinely completed native episode does not need a local incident to preserve earlier read-only
        // navigation proof. A present bad link is not "no link", and only a properly linked Ack can add a fresh witness.
        val nativeContinuation=fresh!=null||routeOf(active,token)&&active.optString("admission")=="AFTER_VERIFIED_ROUTE"&&
            (if(linked!=null)fault(linked)?.let{officialRoute(active,it,linked)}==true
             else active.isNull("linkedIncident")&&nativeRoutedCard(active)!=null)
        if(!nativeContinuation)return emptyMap()
        val inherited=if(previousToken!=null&&previousToken!=token&&active.optString("replaces")==previousToken&&
            routeOf(history?.optJSONObject(previousToken),previousToken))
            previous.filter{(key,w)->key==w.edge.key&&w.incident!=linked&&proof(w,history?.optJSONObject(w.routeToken))}
        else emptyMap()
        // A valid official MAX transfer does not need a new unknown watch record. Only a real captured,
        // byte-identical original provider can additionally be excluded from navigation, never receipted.
        return if(fresh==null)inherited else inherited+(fresh.edge.key to fresh)
    }

    internal suspend fun verifiedNavigationList(scope:CurrentOfficialResume.Scope,originalWindow:Int,clear:()->Boolean,
        measured:suspend ()->CurrentOfficialResume.ListReturn?):CurrentOfficialResume.ListReturn? {
        if(!scope.valid()||originalWindow<0||!clear())return null
        val list=measured()?:return null
        return list.takeIf{it.id==originalWindow&&it.day==scope.target&&it.cat in scope.limits.orEmpty()&&
            it.position.isNotBlank()&&clear()}
    }

    /** The selected next actual original action was accepted and its own provider departure was observed. */
    fun nextAccepted(svc:AutoAccessibilityService,row:JSONObject,ad:JSONObject,
        edge:CurrentOfficialResume.WatchEdge?=null,witness:ForegroundActivityEvent?=null){
        val scope=owner(svc)?:return
        val measured=requiresCausalDeparture(ad)
        if(scope.pass!=null&&!ad.optBoolean("tmCausalWatch"))return
        val key=row.optString("key")
        fun sameCausalEvent():Boolean {
            val sdk=StalledAdRestart.watchSdk(svc)
            val event=svc.activityEvent
            return nextDeparture(ad,edge,event,sdk,witness)&&sdk?.current(svc)==true&&
                (!measured||svc.activityEvent==witness)&&owned(svc,scope)
        }
        if(!sameCausalEvent())return
        val next=actualNextWatchEvidence(row,ad,scope.target,scope.token.run,true)?:return
        val acceptedAt=ad.optLong("dispatchCompletedAt")
        conclude(svc,scope,Return.Next.ELIGIBLE_IN_SAME_QUEUE,next){
            if(!measured)true else{
                val stored=ReliableLedger.existingDayReviewRow(svc,scope.target,key)
                val entries=stored?.optJSONArray("ads")
                val latest=entries?.optJSONObject(entries.length()-1)
                latest!=null&&ResumeQuota.attemptOf(latest)==ResumeQuota.attemptOf(ad)&&
                    requiresCausalDeparture(latest)&&latest.optLong("dispatchCompletedAt")==acceptedAt&&
                    latest.optJSONObject("officialBinding")?.toString()==ad.optJSONObject("officialBinding")?.toString()&&
                    latest.optString("state")==AdState.AD_PLAYING.name&&latest.optBoolean("adDepartureObserved")&&sameCausalEvent()
            }
        }
    }
    private fun requiresCausalDeparture(ad:JSONObject)=ad.optBoolean("measuredQueueWatch")||ad.optBoolean("tmCausalWatch")
    internal fun nextDeparture(ad:JSONObject,edge:CurrentOfficialResume.WatchEdge?,event:ForegroundActivityEvent?,
        sdk:StalledAdRestart.WatchSdk?,witness:ForegroundActivityEvent?=null):Boolean =
        if(requiresCausalDeparture(ad))witness!=null&&witness==event&&edge?.ownsProvider(witness,sdk)==true else sdk!=null
    internal fun actualNextWatchEvidence(row:JSONObject,ad:JSONObject,target:String,controller:String,verifiedSdk:Boolean):JSONObject? {
        val proof=ad.optJSONObject("officialBinding")?:return null
        val mission=proof.optLong("missionId")
        val title=row.optString("title")
        val meter=row.optInt("meters")
        val category=Cat.ofName(row.optString("cat"))?:return null
        val sent=ad.optLong("dispatchCompletedAt")
        if(!verifiedSdk||ad.optString("state")!=AdState.AD_PLAYING.name||
            !ad.optBoolean("initialJoin")&&(!row.optBoolean("joined")||proof.optLong("participationId")<=0)||
            ad.optString("dispatchPhase")!="DISPATCHED"||!ad.optBoolean("adDepartureObserved")||
            !OfficialChallengeBinding.valid(row,ad)||proof.optString("controllerRun")!=controller||
            row.optString("date")!=target||mission<=0||title.isBlank()||meter<=0||sent<=0)return null
        return JSONObject().put("kind","ACCEPTED_NEXT_OFFICIAL_INPUT").put("run",ad.optString("runId"))
            .put("index",ad.optInt("index")).put("startedAt",ad.optLong("startedAt")).put("acceptedAt",sent)
            .put("category",category.name).put("mission",mission).put("title",title.take(180)).put("meters",meter)
    }
    data class QueueEpoch(val token:String,val controller:String,val source:String,val target:String,val after:Long)
    data class EmptyColumn(val epoch:QueueEpoch,val category:Cat,val cap:Int,val started:Long,val observed:Long,
        val terminal:NativeColumnTail)
    fun queueEpoch(svc:AutoAccessibilityService):QueueEpoch? {
        val scope=owner(svc)?:return null
        val active=CurrentOfficialResumeStore.read(svc)?.optJSONObject("active")?:return null
        if(active.optString("sourceDay")!=scope.day||active.optString("targetDay")!=scope.target||
            active.optString("phase")!=CurrentOfficialResume.Phase.ROUTED.name||active.has("queueEvidence"))return null
        val token=active.optString("token").takeIf{it.isNotBlank()}?:return null
        val after=when(scope.token.run){
            active.optString("owner")->active.optLong("routedAt")
            active.optString("adoptedBy")->active.optLong("adoptedAt")
            else->return null
        }
        if(after<=0L)return null
        return QueueEpoch(token,scope.token.run,scope.day,scope.target,after)
    }
    internal fun wholeScopeEmpty(epoch:QueueEpoch,measured:Map<Cat,Int>,columns:Collection<EmptyColumn>,now:Long):Boolean =
        measured.isNotEmpty()&&columns.size==measured.size&&columns.map{it.category}.toSet()==measured.keys&&
            columns.map{it.terminal.revision}.distinct().size==1&&
            columns.all{w->w.epoch==epoch&&w.cap>0&&measured[w.category]==w.cap&&
                w.started>=epoch.after&&w.observed in w.started..now&&now-w.observed in 0..60_000L&&
                w.terminal.stamp.window>=0&&w.terminal.stamp.day==epoch.target&&w.terminal.stamp.category==w.category&&
                w.terminal.nativeSelection==w.category&&w.terminal.stamp.position.isNotBlank()&&w.terminal.nativeFields.isNotBlank()}
    fun verifiedEmpty(svc:AutoAccessibilityService,controller:String,measured:Map<Cat,Int>,
        columns:Collection<EmptyColumn>,live:()->Boolean):Boolean{
        val scope=owner(svc)?:return false
        val epoch=queueEpoch(svc)?:return false
        val now=System.currentTimeMillis()
        if(!live()||scope.token.run!=controller||!wholeScopeEmpty(epoch,measured,columns,now))return false
        val latest=columns.maxByOrNull{it.observed}?.terminal?:return false
        fun stillCurrent()=live()&&queueEpoch(svc)==epoch&&
            wholeScopeEmpty(epoch,measured,columns,System.currentTimeMillis())&&
            Prefs.fixedLive(latest.revision)&&DetailEvents.generation()==latest.generation&&
            FocusedOwnedWindow.window(svc,StartupPolicy.ANA)==latest.stamp.window
        if(!stillCurrent())return false
        val proof=JSONObject()
        measured.forEach{(cat,meters)->proof.put(cat.name,meters)}
        val observed=JSONArray().also{rows->columns.sortedBy{it.category.name}.forEach{w->
            rows.put(JSONObject().put("category",w.category.name).put("window",w.terminal.stamp.window)
                .put("generation",w.terminal.generation).put("started",w.started).put("observed",w.observed))
        }}
        return conclude(svc,scope,Return.Next.VERIFIED_COMPLETE_SCAN_EMPTY,JSONObject()
            .put("kind","VERIFIED_FULL_SELECTED_SCOPE_EMPTY").put("run",controller).put("scannedScope",proof)
            .put("queueToken",epoch.token).put("categoryObservations",observed).put("observedAt",now)){
                stillCurrent()
            }
    }
    internal fun nextWitnessValid(outcome:Return.Next,next:JSONObject,listAt:Long,current:JSONObject,now:Long):Boolean {
        return when(outcome){
            Return.Next.ELIGIBLE_IN_SAME_QUEUE->{
                if(next.optString("kind")!="ACCEPTED_NEXT_OFFICIAL_INPUT"||next.optLong("acceptedAt") !in listAt..now||
                    next.optString("run").isBlank()||next.optInt("index")<=0||
                    next.optLong("startedAt") !in listAt..next.optLong("acceptedAt")||
                    next.optLong("mission")<=0||next.optInt("meters")<=0||
                    Cat.ofName(next.optString("category"))==null||next.optString("title").isBlank())false
                else if(current.optLong("mission")>0)current.optLong("mission")!=next.optLong("mission")
                else !(current.optString("cat")==next.optString("category")&&current.optInt("meters")==next.optInt("meters")&&
                    Cards.sameListTitle(current.optString("title"),next.optString("title")))
            }
            Return.Next.VERIFIED_COMPLETE_SCAN_EMPTY->next.optString("kind")=="VERIFIED_FULL_SELECTED_SCOPE_EMPTY"&&
                next.optString("run").isNotBlank()&&next.optLong("observedAt") in listAt..now
            Return.Next.UNKNOWN->false
        }
    }
    private fun conclude(svc:AutoAccessibilityService,scope:Owner,outcome:Return.Next,next:JSONObject,
        exactAction:()->Boolean={true}):Boolean=readSafely{
        val active=CurrentOfficialResumeStore.read(svc)?.optJSONObject("active")?:return@readSafely false
        val session=active.optString("token")
        val listed=active.optLong("routedAt")
        val navigationOnly=active.optBoolean("navigationOnly")
        val card=active.optJSONObject("offer")?.optJSONObject("card")?:if(navigationOnly)JSONObject() else return@readSafely false
        val wanted=active.optJSONObject("limits")?:return@readSafely false
        val queueFrom=when(scope.token.run){
            active.optString("owner")->listed
            active.optString("adoptedBy")->active.optLong("adoptedAt")
            else->return@readSafely false
        }
        if(session.isBlank()||listed<=0||queueFrom<listed||!owned(svc,scope)||active.optString("sourceDay")!=scope.day||
            active.optString("targetDay")!=scope.target||active.optString("phase")!=CurrentOfficialResume.Phase.ROUTED.name)return@readSafely false
        if(outcome==Return.Next.ELIGIBLE_IN_SAME_QUEUE&&
            wanted.optInt(next.optString("category"),0)<next.optInt("meters",Int.MAX_VALUE))return@readSafely false
        if(outcome==Return.Next.VERIFIED_COMPLETE_SCAN_EMPTY){
            val measured=next.optJSONObject("scannedScope")?:return@readSafely false
            if(wanted.length()==0||measured.length()!=wanted.length()||wanted.keys().asSequence().any{
                wanted.optInt(it,-1)<=0||measured.optInt(it,-1)!=wanted.optInt(it,-2)
            })return@readSafely false
        }
        val now=System.currentTimeMillis()
        if(!nextWitnessValid(outcome,next,queueFrom,card,now)||!exactAction())return@readSafely false
        completeMeasuredQueue(active,independent={
            CurrentOfficialResumeStore.markQueue(svc,session,scope.token.run,now,outcome.name,next){
                owned(svc,scope)&&exactAction()
            }
        },onlyLinked={key->
        val done=ReliableLedger.finishPrivateRecoveryPair(svc,scope.day,key){previous,fault->
            if(!owned(svc,scope)||!exactAction())return@finishPrivateRecoveryPair null
            if(navigationOnly){
                if(fault.optString("state")!="PROTECTED_PENDING"||fault.optString("incidentKey")!=key||
                    fault.optString("sourceDay")!=scope.day||fault.optString("targetDay")!=scope.target||
                    fault.optLong("normalReopenAt")<=0||fault.optLong("normalReopenAt")!=active.optLong("navigationReopenAt")||
                    fault.optString("currentSession").let{it.isNotBlank()&&it!=active.optString("replaces")})
                    return@finishPrivateRecoveryPair null
                val revised=CurrentOfficialResume.queueDoneState(previous,session,scope.token.run,now,outcome.name,next)
                    ?:return@finishPrivateRecoveryPair null
                val finished=JSONObject(fault.toString()).put("state","WORK_RETURNED").put("returnedAt",now)
                    .put("closure","NAVIGATION_CLEAR_NOT_OFFICIAL_RECEIPT").put("priorTaskResult","UNVERIFIED")
                    .put("verifiedListCategory",active.optString("listCategory")).put("verifiedListDay",scope.target)
                    .put("nextKind",outcome.name).put("nextWitness",next).put("closureController",scope.token.run)
                return@finishPrivateRecoveryPair revised to finished
            }
            val current=fault.optJSONObject("currentOfficialCard")?:return@finishPrivateRecoveryPair null
            if(fault.optString("currentSession")!=session||fault.optLong("verifiedMaxAndListAt")!=listed||
                fault.optString("verifiedListDay")!=scope.target||fault.optString("verifiedListCategory")!=active.optString("listCategory")||
                fault.optString("verifiedListPosition")!=active.optString("listPosition"))return@finishPrivateRecoveryPair null
            val revised=CurrentOfficialResume.queueDoneState(previous,session,scope.token.run,now,outcome.name,next)
                ?:return@finishPrivateRecoveryPair null
            val old=fault.optJSONObject("task")?.optJSONObject("subject")?:fault.optJSONObject("lastOpened")
            val matched=old!=null&&current.optLong("mission")>0&&current.optLong("participant")>0&&
                old.optLong("mission")==current.optLong("mission")&&old.optLong("participant")==current.optLong("participant")
            val completed=returnedState(fault,key,scope.day,scope.target,fault.optString("controller"),Return(true,true,outcome),matched,now)
                ?.put("nextWitness",next)?.put("closureController",scope.token.run)?:return@finishPrivateRecoveryPair null
            revised to completed
        }
        if(done&&liveRecovery?.ack?.key==key)liveRecovery=null
        if(done)Logger.i("RECOVERY","incident=$key current_work_restored next="+outcome.name+" old_receipt_unchanged=true")
        done
        })
    }==true
    internal fun completeMeasuredQueue(active:JSONObject,independent:()->Boolean,onlyLinked:(String)->Boolean):Boolean =
        CurrentOfficialResume.realIncidentId(active)?.let(onlyLinked)?:independent()
    data class Return(val matchesList:Boolean,val reachedMax:Boolean,val next:Next) {
        enum class Next { ELIGIBLE_IN_SAME_QUEUE, VERIFIED_COMPLETE_SCAN_EMPTY, UNKNOWN }
        fun terminal()=matchesList&&reachedMax&&next!=Next.UNKNOWN
    }
    private fun owner(svc:AutoAccessibilityService):Owner?{
        val t=CheckinRuntime.ownership.owner()?:return null
        val day=TokyoDate.of()
        val pass=ReserveDay.active
        return Owner(t,day,pass?.target?:day,pass).takeIf{owned(svc,it)}
    }
    private fun owned(svc:AutoAccessibilityService,scope:Owner)=
        AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==scope.token.run&&scope.token.app=="ANA"&&
            CheckinRuntime.ownership.valid(scope.token,SystemClock.elapsedRealtime())&&
            TokyoDate.of()==scope.day&&ReserveDay.active===scope.pass&&
            (scope.pass==null||scope.pass.runDay==scope.day&&ReserveDay.live(scope.target))&&
            !AutoAccessibilityService.stopRequested&&NativeDailyLaunchRecovery.awakeUnlocked(svc)&&AccountSafetyStore.pending(svc)==null
    private fun surface(svc:AutoAccessibilityService,scope:Owner,
        openingFocus:((OrdinaryPanelSettlement.Focus)->Unit)?=null):Surface? {
        if(!owned(svc,scope))return null
        val activity=AutoAccessibilityService.foregroundActivity
        val provider=AdSdkWindows.contains(activity)
        if(!provider&&!MaxBoostDialogPolicy.nativeHost(activity))return null
        val w=if(openingFocus==null||provider)FocusedOwnedWindow.window(svc,StartupPolicy.ANA)
            else FocusedOwnedWindow.panelFocus(svc,true).also(openingFocus).window
        return Surface(w?:return null,DetailEvents.generation(),activity,AccountSafetyStore.changeSerial,provider)
    }
    private fun sameSurface(svc:AutoAccessibilityService,scope:Owner,pin:Surface)=
        owned(svc,scope)&&pin.activity==AutoAccessibilityService.foregroundActivity&&
            pin.generation==DetailEvents.generation()&&pin.risk==AccountSafetyStore.changeSerial&&
            FocusedOwnedWindow.window(svc,StartupPolicy.ANA)==pin.window
    private inline fun <T> readSafely(block:()->T):T?=try {block()}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:RuntimeException){Logger.w("RECOVERY","private_task_snapshot_not_committed type="+e.javaClass.simpleName);null}
    private fun evidence(svc:AutoAccessibilityService,scope:Owner,pin:Surface):Triple<Subject,Boolean,Int>? {
        // An SDK foreground must not be mined for a hidden challenge or interpreted as its receipt.
        if(pin.provider||!sameSurface(svc,scope,pin))return null
        val ui=Ui(svc)
        val owned=ui.foregroundNodes().filter{it.windowId==pin.window&&it.isVisibleToUser&&
            it.packageName?.toString()==StartupPolicy.ANA}
        val ids=owned.mapNotNull{it.viewIdResourceName}.toSet()
        val pkg=StartupPolicy.ANA
        fun one(id:String)=owned.singleOrNull{it.viewIdResourceName=="$pkg:id/$id"}?.let{ui.label(it).trim()}
        val title=one("text_name")?.takeIf{it.isNotBlank()}
        val offerCount=one("title_count")?.let{ChallengeSignals.nextBoost(listOf(it))?.minus(1)}
        val max=one("title_count")?.let{MaxBoostDialogPolicy.hasCopy(listOf(it))}==true
        val points=one("current_point")?.replace(",","")?.removeSuffix("pt")?.trim()?.toIntOrNull()
        val detail=title!=null&&ids.containsAll(setOf("$pkg:id/design_bottom_sheet","$pkg:id/text_date","$pkg:id/close"))&&
            owned.none{it.viewIdResourceName=="android:id/message"}
        val item=Subject(title,title?.let{Dist.parse(it)?.meters},category=title?.let{Cards.fromTodayTitle(it)?.cat},
            count=if(max)5 else offerCount,points=points)
        return Triple(item,detail,pin.window).takeIf{sameSurface(svc,scope,pin)}
    }

    private fun peers(svc:AutoAccessibilityService,scope:Owner,pin:Surface,category:Cat?):JSONArray? {
        if(category==null||pin.provider||!sameSurface(svc,scope,pin)||ManualTomorrow.nativeShape(svc,false,list=true)!=pin.window)return null
        val pkg=StartupPolicy.ANA
        val ui=Ui(svc)
        val nodes=ui.foregroundNodes().filter{it.isVisibleToUser&&it.packageName?.toString()==pkg&&it.windowId==pin.window}
        val list=nodes.singleOrNull{it.viewIdResourceName=="$pkg:id/list"}?:return null
        val date=nodes.singleOrNull{n->
            val r=android.graphics.Rect();n.getBoundsInScreen(r)
            r.top in 300..700&&ui.label(n) in setOf("今日","明日")
        }?.let{ui.label(it)}?:return null
        if(date!=(if(scope.pass==null)"今日" else "明日"))return null
        fun underList(n:android.view.accessibility.AccessibilityNodeInfo):Boolean{
            var p=n.parent
            repeat(12){val parent=p?:return false;if(parent==list)return true;if(parent.windowId!=pin.window)return false;p=parent.parent}
            return false
        }
        val rows=nodes.asSequence().filter(::underList).mapNotNull{Cards.fromTodayTitle(ui.label(it))}
            .filter{it.cat==category}.distinctBy{it.key}.take(5)
            .map{Subject(it.title,it.meters,category=it.cat).json()}.toList()
        return JSONArray(rows).takeIf{sameSurface(svc,scope,pin)}
    }

    fun beginOpen(svc:AutoAccessibilityService,worker:String,expected:Subject,live:()->Boolean,
        ordinaryTarget:String?=null, rejoin:OrdinaryCardOpen.Rejoin?=null):Opening?=readSafely {
        fun refused(phase:String):Opening? {
            Logger.w("CARDOPEN","run=$worker phase=$phase")
            return null
        }
        val scope=owner(svc)?:return@readSafely refused("ownership_unavailable")
        val pin=surface(svc,scope)?:return@readSafely refused("foreground_not_bound")
        if(pin.provider||worker.isBlank()||!live())return@readSafely refused("open_authority_unavailable")
        val nonce=ordinaryTarget?.let{java.util.UUID.randomUUID().toString()}
        val id=if(ordinaryTarget!=null) ordinaryKey(scope,expected,ordinaryTarget)
            ?:return@readSafely refused("ordinary_intent_scope_mismatch") else java.util.UUID.randomUUID().toString()
        val visiblePeers=peers(svc,scope,pin,expected.category)
        val created=ReliableLedger.mutate(svc,AREA,scope.day,id){old->
            val retiring=nonce!=null&&rejoin!=null&&mayRetireOrdinary(svc,scope,rejoin,old)
            if((if(nonce==null)old!=null else !retiring&&!ordinaryMayStart(svc,scope,id,old,ordinary=true))||
                rejoin?.let{!it.matchesSaved(ReliableLedger.existingDayReviewRow(svc,scope.day,it.key))}==true||
                !sameSurface(svc,scope,pin)||!live())null else JSONObject()
                .put("nonce",nonce?:JSONObject.NULL).put("state","OPEN_INTENT").put("sourceDay",scope.day).put("targetDay",scope.target)
                .apply{if(nonce!=null){
                    put("zeroReconsidered",old?.optBoolean("zeroReconsidered")==true||old?.optString("state")==OrdinaryCardOpen.NO_INPUT)
                    val prior=if(retiring)old else old?.optJSONObject("priorOrdinaryOpen")
                    if(prior!=null)put("priorOrdinaryOpen",prior)
                    if(rejoin!=null)put("authorizedRejoinFrom",rejoin.attempt)
                }}
                .put("controller",scope.token.run).put("worker",worker).put("planned",expected.json())
                .put("openedAt",JSONObject.NULL).put("intentAt",System.currentTimeMillis())
                .put("visiblePeers",visiblePeers?:JSONObject.NULL)
                .put("peerSource",if(visiblePeers==null)"NOT_MEASURED" else "LIVE_APPLICABLE_LIST_BEFORE_OPEN")
        }?:return@readSafely refused("intent_not_committed")
        if(ReliableLedger.readForDisplay(svc,AREA,scope.day,id)!=created.toString())
            return@readSafely refused("intent_readback_mismatch")
        if(nonce!=null)noInputAcks.remove(id)
        Logger.i("CARDOPEN","run=$worker phase=intent_confirmed")
        Opening(id,scope,worker,expected,nonce)
    }

    private fun ordinaryKey(scope:Owner,subject:Subject,target:String):String? {
        if(scope.pass!=null||scope.day!=target||scope.target!=target)return null
        val cat=subject.category?:return null
        val meters=subject.meters?.takeIf{it>0}?:return null
        val title=subject.title?.let{Dist.normalize(it).trim()}?.takeIf{it.isNotEmpty()&&it.length<=180}?:return null
        return OrdinaryCardOpen.episodeKey(OrdinaryCardOpen.Card(target,cat,title,meters))
    }

    /** Exact same-business-day card only, even across controllers; old dates cannot veto a fresh card.
     * Existing native resumption does not enter this new-list-open gate. */
    fun mayOpenNewCard(svc:AutoAccessibilityService,target:String,card:ChallengeCard,ordinary:Boolean=true,
        rejoin:OrdinaryCardOpen.Rejoin?=null):Boolean=readSafely {
        val scope=owner(svc)?:return@readSafely false
        val key=ordinaryKey(scope,Subject(card.title,card.meters,category=card.cat),target)?:return@readSafely false
        val old=ReliableLedger.readForDisplay(svc,AREA,scope.day,key)?.let(::JSONObject)
        ordinaryMayStart(svc,scope,key,old,ordinary)||ordinary&&rejoin!=null&&mayRetireOrdinary(svc,scope,rejoin,old)
    }==true

    private fun mayRetireOrdinary(svc:AutoAccessibilityService,scope:Owner,rejoin:OrdinaryCardOpen.Rejoin,old:JSONObject?)=
        rejoin.day==scope.day&&rejoin.matchesSaved(ReliableLedger.existingDayReviewRow(svc,scope.day,rejoin.key))&&
            OrdinaryCardOpen.mayRetireForExactRejoin(old,rejoin)


    private fun ordinaryMayStart(svc:AutoAccessibilityService,scope:Owner,key:String,old:JSONObject?,ordinary:Boolean):Boolean {
        val ack=noInputAcks[key]?.takeIf{ordinary&&it.lease==scope.token&&it.session==svc.resumeObservationSession&&
            it.exact==old?.toString()}
        return OrdinaryCardOpen.mayStart(old?.getString("state"),ack!=null,old?.optBoolean("zeroReconsidered")==true)
    }

    /** Called only for a returned synchronous send which proved Android was never entered. Not a recovery API. */
    fun acknowledgeOrdinaryNoInput(svc:AutoAccessibilityService,ticket:Opening) {
        readSafely {
            val scope=ticket.scope
            val s=svc.resumeObservationSession
            val e=svc.anaForeignWindowSequence.get()
            val pin=surface(svc,scope)?.takeUnless{it.provider}?:return@readSafely
            val changed=ReliableLedger.mutate(svc,AREA,scope.day,ticket.id){row->
                row?.takeIf{sameOrdinaryIntent(it,ticket,OrdinaryCardOpen.IN_FLIGHT)&&
                    it.optString("fenceSession")==s&&it.optLong("fenceForeign",-1)==e&&
                    it.optInt("fenceWindow",-1)==pin.window&&it.optLong("fenceRisk",-1)==pin.risk&&
                    sameSurface(svc,scope,pin)&&svc.anaForeignWindowSequence.get()==e}
                    ?.put("state",OrdinaryCardOpen.NO_INPUT)?.put("noInputAt",System.currentTimeMillis())
            }?:return@readSafely
            if(ReliableLedger.readForDisplay(svc,AREA,scope.day,ticket.id)==changed.toString()&&
                sameSurface(svc,scope,pin)&&svc.anaForeignWindowSequence.get()==e)
                noInputAcks[ticket.id]=NoInputAck(scope.token,s,changed.toString())
            Unit
        }
    }

    private fun sameOrdinaryIntent(row:JSONObject?,ticket:Opening,stage:String):Boolean =
        ticket.ordinaryNonce!=null&&row!=null&&row.optString("nonce")==ticket.ordinaryNonce&&
            row.optString("state")==stage&&row.optString("sourceDay")==ticket.scope.day&&
            row.optString("targetDay")==ticket.scope.target&&row.optString("controller")==ticket.scope.token.run&&
            row.optString("worker")==ticket.worker&&row.optJSONObject("planned")?.toString()==ticket.planned.json().toString()

    fun reserveOrdinaryInput(svc:AutoAccessibilityService,ticket:Opening,stillExact:()->Boolean):Boolean=readSafely {
        val scope=ticket.scope
        val pin=surface(svc,scope)?.takeUnless{it.provider}?:return@readSafely false
        val changed=ReliableLedger.mutate(svc,AREA,scope.day,ticket.id){row->
            row?.takeIf{sameOrdinaryIntent(it,ticket,OrdinaryCardOpen.INTENT)&&sameSurface(svc,scope,pin)&&stillExact()}
                ?.put("state",OrdinaryCardOpen.IN_FLIGHT)?.put("inputFenceAt",System.currentTimeMillis())
                ?.put("fenceSession",svc.resumeObservationSession)?.put("fenceForeign",svc.anaForeignWindowSequence.get())
                ?.put("fenceWindow",pin.window)?.put("fenceRisk",pin.risk)
        }?:return@readSafely false
        ReliableLedger.readForDisplay(svc,AREA,scope.day,ticket.id)==changed.toString()
    }==true



    fun beginOrdinaryObservation(svc:AutoAccessibilityService,purpose:OpenPurpose,day:String):Opening? {
        val scope=owner(svc)?.takeIf{it.day==day&&it.target==day&&it.pass==null}?:return null
        if(!purpose.live()||purpose.worker.isBlank()||purpose.expected.category==null||purpose.expected.meters?.let{it>0}!=true)return null
        val ephemeral=java.util.UUID.randomUUID().toString()
        return Opening("observed-"+ephemeral,scope,purpose.worker,purpose.expected.copy(mission=null,participant=null),ephemeral)
    }

    fun ordinaryEdge(svc:AutoAccessibilityService,ticket:Opening,window:Int,generation:Long,stillExact:()->Boolean):OrdinaryCardOpen.Edge? {
        val pin=surface(svc,ticket.scope)?:return null
        val source=svc.activityEvent?.takeIf{it.pkg==StartupPolicy.ANA&&it.window==window&&
            it.component==MaxBoostDialogPolicy.ACTIVITY}?:return null
        val foreign=svc.anaForeignWindowSequence.get()
        if(ticket.ordinaryNonce==null||pin.provider||pin.window!=window||pin.generation!=generation||
            !stillExact()||!sameSurface(svc,ticket.scope,pin)||svc.activityEvent!=source||
            svc.anaForeignWindowSequence.get()!=foreign)return null
        return OrdinaryCardOpen.Edge(window,generation,foreign,pin.risk,source.sequence,SystemClock.uptimeMillis(),svc.resumeObservationSession)
    }

    private fun ordinaryOwner(svc:AutoAccessibilityService,ticket:Opening,edge:OrdinaryCardOpen.Edge,live:()->Boolean)=
        live()&&owned(svc,ticket.scope)&&svc.resumeObservationSession==edge.session&&svc.anaForeignWindowSequence.get()==edge.foreignSerial&&
            AccountSafetyStore.changeSerial==edge.risk

    private fun ordinaryContinuity(svc:AutoAccessibilityService,ticket:Opening,edge:OrdinaryCardOpen.Edge,live:()->Boolean)=
        ordinaryOwner(svc,ticket,edge,live)&&FocusedOwnedWindow.window(svc,StartupPolicy.ANA)!=null

    suspend fun awaitOrdinaryPanel(svc:AutoAccessibilityService,ticket:Opening,
        accepted:OrdinaryCardOpen.Accepted<OrdinaryCardOpen.Edge>,frames:Int,live:()->Boolean,ordinaryToday:Boolean=false):OrdinaryOpenPanel? {
        val edge=accepted.edge
        val context=currentCoroutineContext()
        fun current()=context.isActive&&ordinaryOwner(svc,ticket,edge,live)&&
            MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity)&&
            !AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)&&
            context.isActive&&SystemClock.uptimeMillis()-edge.atUptime in 0..12_000L
        val initialRt=ordinaryToday&&ticket.scope.token.run.startsWith("RT")&&ticket.scope.pass==null&&
            ticket.scope.day==ticket.scope.target&&ticket.ordinaryNonce!=null
        return OrdinaryPanelSettlement.await(frames,::current,focus={
            FocusedOwnedWindow.panelFocus(svc,initialRt)
        },noForeignSurface={
            readSafely {
                val windows=svc.windows
                val active=windows.filter{it.isActive||it.isFocused}
                windows.none{it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD||
                    it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY}&&
                    active.size<=1&&active.all{it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION&&
                        it.root?.packageName?.toString()==StartupPolicy.ANA}
            }==true
        },read={rejected,opening->ordinaryDetail(svc,ticket,edge,::current,rejected,if(initialRt)opening else null)},
            windowOf={it.surface.window},bind={observeOrdinaryOpened(svc,ticket,accepted,it,::current,initialRt)},
            stopped={why,focus->Logger.w("CARDOPEN","run=${ticket.worker} detail_stop=$why focus=${focus?:"NONE"}")})
    }

    data class OrdinaryDetail(val surface:Surface,val subject:Subject,val dateLabel:String,
        val join:android.view.accessibility.AccessibilityNodeInfo?,val close:android.view.accessibility.AccessibilityNodeInfo)

    private fun ordinaryDetail(svc:AutoAccessibilityService,ticket:Opening,edge:OrdinaryCardOpen.Edge,
        live:()->Boolean,rejected:(OrdinaryPanelSettlement.Stop)->Unit={},
        openingFocus:((OrdinaryPanelSettlement.Focus)->Unit)?=null):OrdinaryDetail?=readSafely {
        val scope=ticket.scope
        if(ticket.ordinaryNonce==null||scope.pass!=null||scope.day!=scope.target||
            !ordinaryOwner(svc,ticket,edge,live))return@readSafely null
        // Only this existing window read precedes transition and field checks.
        val pin=surface(svc,scope,openingFocus)?.takeUnless{it.provider}?:return@readSafely null
        val permitted=edge.permits(pin.window,pin.activity,pin.generation,svc.anaForeignWindowSequence.get(),pin.risk,
            svc.activityEvent,SystemClock.uptimeMillis(),svc.resumeObservationSession)
        // An unchanged original list may only retain the read-only gap. Never construct a panel from it.
        val original=openingFocus!=null&&pin.window==edge.window&&pin.activity==MaxBoostDialogPolicy.ACTIVITY
        if(!permitted&&!(original&&pin.generation==edge.generation)){
            rejected(OrdinaryPanelSettlement.Stop.TRANSITION);return@readSafely null
        }
        var pending:OrdinaryPanelSettlement.Stop?=null
        val detail=ordinaryPanelFields(svc,ticket,pin,live,original,permitted,
            if(openingFocus!=null){{pending=it}}else null)
        if(!permitted||detail==null){
            rejected(pending?:if(permitted)OrdinaryPanelSettlement.Stop.FIELDS else OrdinaryPanelSettlement.Stop.TRANSITION)
            return@readSafely null
        }
        detail.takeIf{svc.anaForeignWindowSequence.get()==edge.foreignSerial}
    }

    /** Read actual identity even when the accessibility generation callback has not caught up. */
    private fun ordinaryPanelFields(svc:AutoAccessibilityService,ticket:Opening,pin:Surface,live:()->Boolean,
        original:Boolean=false,permitted:Boolean=true,pending:((OrdinaryPanelSettlement.Stop)->Unit)?=null):OrdinaryDetail?=readSafely {
        val scope=ticket.scope
        if(!sameSurface(svc,scope,pin)||!live())return@readSafely null
        val pkg=StartupPolicy.ANA
        val ui=Ui(svc)
        ui.refreshCache()
        val fresh=ui.root()?.takeIf{it.windowId==pin.window&&it.packageName?.toString()==pkg&&it.refresh()}?:return@readSafely null
        if(!fresh.isVisibleToUser||!sameSurface(svc,scope,pin))return@readSafely null
        val frame=ui.foregroundNodes()
        val visible=frame.filter{it.isVisibleToUser&&it.windowId==pin.window&&it.packageName?.toString()==pkg}
        val sheets=visible.filter{it.viewIdResourceName=="$pkg:id/design_bottom_sheet"}
        fun native(n:android.view.accessibility.AccessibilityNodeInfo)=n.windowId==pin.window&&n.isVisibleToUser&&
            n.packageName?.toString()==pkg&&NativeDailyRewardHandoff.nativeViewClass(n.className)&&
            !ChallengeScanPolicy.adContainer(n.viewIdResourceName)
        // No title or loading observation can stand in for the normal dated detail reads.
        fun loadingSafe():Boolean {
            val labels=visible.map(ui::label)
            return frame.none{n->n.isVisibleToUser&&(!native(n)||n.viewIdResourceName=="android:id/message"||
                n.viewIdResourceName=="$pkg:id/image_close"||n.viewIdResourceName=="$pkg:id/text_attended"||
                n.viewIdResourceName=="$pkg:id/text_date"||
                n.viewIdResourceName=="$pkg:id/text_period"&&!DailyCardDeadline.matches(ui.label(n),scope.target))}&&
                !ChallengeSignals.dialog(labels)&&!AdSignals.receipt(labels)&&!AdSignals.error(labels)&&
                sameSurface(svc,scope,pin)&&live()
        }
        val expectedTitle=ticket.planned.title?:return@readSafely null
        if(original&&pending!=null&&sheets.isEmpty()){
            val list=visible.singleOrNull{it.viewIdResourceName=="$pkg:id/list"&&native(it)}?:return@readSafely null
            val label=visible.singleOrNull{it.viewIdResourceName=="$pkg:id/text_name"&&native(it)&&
                Cards.sameListTitle(ui.label(it),expectedTitle)}?:return@readSafely null
            if(list.refresh()&&label.refresh()&&list.isEnabled&&label.isEnabled&&
                list.viewIdResourceName=="$pkg:id/list"&&label.viewIdResourceName=="$pkg:id/text_name"&&
                Cards.sameListTitle(ui.label(label),expectedTitle)&&CardOwnershipPolicy.belongsTo(label,list,{it.parent},::native)&&
                loadingSafe())
                pending(if(permitted)OrdinaryPanelSettlement.Stop.REPAINTED_LIST else OrdinaryPanelSettlement.Stop.ORIGINAL_LIST)
            return@readSafely null
        }
        if(!permitted)return@readSafely null
        val sheet=sheets.singleOrNull()?:return@readSafely null
        if(!sheet.refresh()||!native(sheet))return@readSafely null
        val children=visible.filter{CardOwnershipPolicy.belongsTo(it,sheet,{n->n.parent},::native)}
        fun field(id:String)=children.singleOrNull{it.viewIdResourceName=="$pkg:id/$id"}?.takeIf{
            it.refresh()&&native(it)&&it.viewIdResourceName=="$pkg:id/$id"&&
                CardOwnershipPolicy.belongsTo(it,sheet,{n->n.parent},::native)
        }
        val title=field("text_name")?.let(ui::label)?:return@readSafely null
        if(pending!=null&&Cards.sameListTitle(title,expectedTitle)&&
            visible.none{it.viewIdResourceName=="$pkg:id/text_date"||it.viewIdResourceName=="$pkg:id/list"}&&
            visible.count{it.viewIdResourceName=="$pkg:id/text_name"}==1&&loadingSafe()){
            pending(OrdinaryPanelSettlement.Stop.LOADING_SHEET)
            return@readSafely null
        }
        val date=field("text_date")?.let(ui::label)?:return@readSafely null
        val close=field("close")?:return@readSafely null
        if(children.any{it.viewIdResourceName=="$pkg:id/text_attended"})return@readSafely null
        val labels=children.map(ui::label)
        val ids=children.mapNotNull{it.viewIdResourceName?.substringAfterLast('/')}.toSet()
        val parsed=OrdinaryCardOpen.detailCard(scope.target,title,date,labels)?:return@readSafely null
        if(visible.any{it.viewIdResourceName=="android:id/message"}||"image_close" in ids||
            ChallengeSignals.dialog(labels)||AdSignals.receipt(labels)||AdSignals.error(labels))return@readSafely null
        val expected=OrdinaryCardOpen.Card(scope.target,ticket.planned.category?:return@readSafely null,
            expectedTitle,ticket.planned.meters?:return@readSafely null)
        if(!OrdinaryCardOpen.matches(expected,parsed))return@readSafely null
        val counted=field("title_count")?.let(ui::label)
        val points=field("current_point")?.let(ui::label)?.replace(",","")?.removeSuffix("pt")?.trim()?.toIntOrNull()
        val ordinal=counted?.let{if(MaxBoostDialogPolicy.hasCopy(listOf(it)))5 else ChallengeSignals.nextBoost(listOf(it))?.minus(1)}
        val actual=Subject(title,parsed.meters,category=parsed.category,count=ordinal,points=points)
        val join=field("button_join_boost")?.takeIf{it.isEnabled}
        if(!sameSurface(svc,scope,pin)||!live())return@readSafely null
        OrdinaryDetail(pin,actual,date,join,close)
    }



    /** Only actual native evidence binds the current ephemeral panel. Attempt/business storage is separate. */
    suspend fun observeOrdinaryOpened(svc:AutoAccessibilityService,ticket:Opening,accepted:OrdinaryCardOpen.Accepted<OrdinaryCardOpen.Edge>,
        detail:OrdinaryDetail,live:()->Boolean,initialRt:Boolean):OrdinaryOpenPanel? {
        val edge=accepted.edge
        val fresh=ordinaryDetail(svc,ticket,edge,live)?.takeIf{it==detail}?:return null
        val item=fresh.subject
        val card=CurrentOfficialResume.Card(ticket.scope.target,item.category?:return null,item.title?:return null,
            item.meters?:return null)
        val cap=OrdinaryOpenPanel(ticket,fresh.surface,card,edge)
        // This third full read is the binding frame only. Join always obtains a new basis at the input edge.
        if(initialRt){
            if(!sameSurface(svc,ticket.scope,fresh.surface)||DetailEvents.generation()!=fresh.surface.generation)return null
        }else if(!sameOrdinaryPanel(svc,cap))return null
        if(!live())return null
        liveOpen=RuntimeOpened(ticket,card)
        return cap
    }

    fun sameOrdinaryPanel(svc:AutoAccessibilityService,cap:OrdinaryOpenPanel):Boolean=readOrdinaryPanel(svc,cap)!=null

    fun ordinaryClose(svc:AutoAccessibilityService,cap:OrdinaryOpenPanel):android.view.accessibility.AccessibilityNodeInfo? =
        readOrdinaryPanel(svc,cap)?.close?.takeIf{it.isEnabled&&it.isClickable}

    data class OrdinaryJoinBasis(val node:android.view.accessibility.AccessibilityNodeInfo,val bounds:android.graphics.Rect)
    fun readJoinBasis(svc:AutoAccessibilityService,cap:OrdinaryOpenPanel):OrdinaryJoinBasis? {
        val node=readOrdinaryPanel(svc,cap)?.join?:return null
        if(!node.refresh()||!node.isVisibleToUser||!node.isEnabled||node.windowId!=cap.surface.window)return null
        val bounds=android.graphics.Rect().also(node::getBoundsInScreen)
        return OrdinaryJoinBasis(node,bounds).takeIf{!bounds.isEmpty&&sameSurface(svc,cap.open.scope,cap.surface)}
    }


    private fun readOrdinaryPanel(svc:AutoAccessibilityService,cap:OrdinaryOpenPanel):OrdinaryDetail? {
        val t=cap.open
        if(!ordinaryContinuity(svc,t,cap.edge){true}||!sameSurface(svc,t.scope,cap.surface))return null
        return ordinaryPanelFields(svc,t,cap.surface,live={ordinaryContinuity(svc,t,cap.edge){true}})
    }

    class RejoinCall internal constructor(val cap:OrdinaryOpenPanel,val proof:OrdinaryCardOpen.Rejoin,
        val id:String,val planned:String)

    /** Private intent only. The public original business row has not been modified. */
    fun reserveOrdinaryRejoin(svc:AutoAccessibilityService,cap:OrdinaryOpenPanel,proof:OrdinaryCardOpen.Rejoin,
        planned:JSONObject,live:()->Boolean):RejoinCall?=readSafely {
        val opening=cap.open
        val nonce=opening.ordinaryNonce?:return@readSafely null
        val id=opening.id+":join:"+nonce
        val date=proof.day
        if(opening.scope.day!=date||cap.card.mission!=proof.mission||!live()||
            !proof.matchesSaved(ReliableLedger.existingDayReviewRow(svc,date,proof.key)))return@readSafely null
        val call=RejoinCall(cap,proof,id,planned.toString())
        val row=ReliableLedger.mutate(svc,AREA,date,id){old->
            if(old!=null||!live()||!proof.matchesSaved(ReliableLedger.existingDayReviewRow(svc,date,proof.key)))null
            else JSONObject().put("state","JOIN_RESERVED").put("openNonce",nonce).put("controller",opening.scope.token.run)
                .put("sourceDay",date).put("taskKey",proof.key).put("originalAttempt",proof.attempt).put("mission",proof.mission)
                .put("planned",call.planned)
        }?:return@readSafely null
        call.takeIf{live()&&ReliableLedger.readForDisplay(svc,AREA,date,id)==row.toString()}
    }

    private fun sameRejoinCall(row:JSONObject?,call:RejoinCall,stage:String):Boolean =
        row!=null&&row.optString("state")==stage&&row.optString("openNonce")==call.cap.open.ordinaryNonce&&
            row.optString("controller")==call.cap.open.scope.token.run&&row.optString("sourceDay")==call.proof.day&&
            row.optString("taskKey")==call.proof.key&&row.optString("originalAttempt")==call.proof.attempt&&
            row.optLong("mission")==call.proof.mission&&row.optString("planned")==call.planned

    /** Existing native dispatch lock is held by the caller. No callbacks, traversal beyond the current owned frame,
     * broad migration, or public mutation happens here. Uncertain exits leave the private edge fenced. */
    fun armOrdinaryRejoin(svc:AutoAccessibilityService,call:RejoinCall,stillExact:()->Boolean):Boolean=readSafely {
        val date=call.proof.day
        val changed=ReliableLedger.mutate(svc,AREA,date,call.id){row->
            row?.takeIf{sameRejoinCall(it,call,"JOIN_RESERVED")&&stillExact()&&
                call.proof.matchesSaved(ReliableLedger.existingDayReviewRow(svc,date,call.proof.key))}
                ?.put("state","EDGE_ARMED")?.put("edgeAt",System.currentTimeMillis())
        }?:return@readSafely false
        ReliableLedger.readForDisplay(svc,AREA,date,call.id)==changed.toString()&&
            call.proof.matchesSaved(ReliableLedger.existingDayReviewRow(svc,date,call.proof.key))&&stillExact()
    }==true

    fun armedOrdinaryRejoin(svc:AutoAccessibilityService,call:RejoinCall,planned:JSONObject):Boolean=readSafely {
        val read=ReliableLedger.readForDisplay(svc,AREA,call.proof.day,call.id)?.let(::JSONObject)
        sameRejoinCall(read,call,"EDGE_ARMED")&&planned.toString()==call.planned
    }==true

    /** Only a returning, locally known zero-input call can settle its own private record. */
    fun zeroOrdinaryRejoin(svc:AutoAccessibilityService,call:RejoinCall) {
        readSafely {
            ReliableLedger.mutate(svc,AREA,call.proof.day,call.id){row->
                row?.takeIf{owned(svc,call.cap.open.scope)&&(sameRejoinCall(it,call,"JOIN_RESERVED")||
                    sameRejoinCall(it,call,"EDGE_ARMED"))}?.put("state","JOIN_NO_INPUT")
            }
        }
    }

    /** Call only after the same native open operation. Unknown fields are not filled from the plan. */
    fun opened(svc:AutoAccessibilityService,opening:Opening,live:()->Boolean):Boolean=readSafely {
        if(opening.ordinaryNonce!=null)return@readSafely false // ordinary must use the explicit bound OPENED overload
        val scope=opening.scope
        val pin=surface(svc,scope)?:return@readSafely false
        val measured=evidence(svc,scope,pin)?.takeIf{it.second}?.first?:return@readSafely false
        val actual=ReliableLedger.mutate(svc,AREA,scope.day,opening.id){old->
            if(old==null||old.optString("state")!="OPEN_INTENT"||!sameSurface(svc,scope,pin)||!live())null
            else old.put("state","OPENED").put("openedAt",System.currentTimeMillis()).put("actual",measured.json())
                .put("openWindow",pin.window).put("openActivity",pin.activity).put("openGeneration",pin.generation)
        }?:return@readSafely false
        val pointer=JSONObject().put("id",opening.id).put("controller",scope.token.run)
        ReliableLedger.put(svc,AREA,scope.day,OPEN,pointer.toString())
        ReliableLedger.readForDisplay(svc,AREA,scope.day,opening.id)==actual.toString()
    }==true

    fun prepare(svc:AutoAccessibilityService,reason:Reason,action:Action,task:ClosingTask?,live:()->Boolean):Ack?=readSafely {
        val scope=owner(svc)?:return@readSafely null
        val pin=surface(svc,scope)?:return@readSafely null
        val now=System.currentTimeMillis()
        val shown=evidence(svc,scope,pin)?.first
        val openId=task?.exactOpenId?.takeIf{it.isNotBlank()}
        val prior=openId?.let{ReliableLedger.readForDisplay(svc,AREA,scope.day,it)?.let(::JSONObject)}?.takeIf{
            val observed=OrdinaryCardOpen.observedOpenFacts(it)
            val exact=task?.subject
            observed!=null&&exact!=null&&exact.category?.name==observed.optString("category")&&
                exact.meters==observed.optInt("meters")&&exact.title?.let{title->Cards.sameListTitle(title,observed.optString("title"))}==true&&
                exact.mission?.let{mid->mid==observed.optLong("mission")}!=false&&
                it.optString("state")=="OPENED"&&it.optString("sourceDay")==scope.day&&it.optString("targetDay")==scope.target&&
                it.optString("controller")==scope.token.run&&
                (task?.started?.let{began->it.optLong("openedAt") in 1..began}?:true)
        }
        // A proved real WATCH owns its live nonce even if the optional OPEN history never existed.
        val current=liveOpen
        val edge=ChallengeEdge.from(task)
        val subject=task?.subject
        val runtimeLink=prior==null&&reason==Reason.AD_CANNOT_CLOSE&&action==Action.RECENTS&&edge!=null&&
            current!=null&&current.opened.ordinaryNonce!=null&&current.opened.id==openId&&
            current.opened.scope==scope&&current.opened.worker==edge.worker&&subject!=null&&current.card.day==scope.target&&
            current.card.cat==edge.category&&subject.meters==current.card.meters&&
            subject.title?.let{Cards.sameListTitle(it,current.card.title)}==true&&
            current.card.mission!=null&&subject.mission==current.card.mission&&
            current.card.participant!=null&&subject.participant==current.card.participant
        val linked=openId?.takeIf{prior!=null||runtimeLink}
        val near=peers(svc,scope,pin,shown?.category?:task?.subject?.category)
        if(!sameSurface(svc,scope,pin)||!live())return@readSafely null
        val key=java.util.UUID.randomUUID().toString()
        val next=ReliableLedger.mutate(svc,AREA,scope.day,key){old->
            if(old!=null||!sameSurface(svc,scope,pin)||!live())null else JSONObject()
                .put("state","PROTECTED_PENDING").put("incidentKey",key).put("sourceDay",scope.day).put("targetDay",scope.target)
                .put("controller",scope.token.run).put("at",now).put("reason",reason.name)
                .put("requestedAction",action.name).put("lastAction",task?.lastAction?.name?:JSONObject.NULL)
                .put("window",pin.window).put("activity",pin.activity.take(160)).put("generation",pin.generation)
                .put("riskSerial",pin.risk).put("nativeScene",if(pin.provider)"OWNED_PROVIDER" else "ANA_NATIVE")
                .put("current",shown?.json()?:JSONObject.NULL).put("task",task?.json()?:JSONObject.NULL)
                .put("lastOpened",prior?.let(OrdinaryCardOpen::observedOpenFacts)?:JSONObject.NULL)
                .put("lastOpenedAt",prior?.optLong("openedAt")?.takeIf{it>0}?:JSONObject.NULL)
                .put("linkedOpenId",linked?:JSONObject.NULL)
                .put("related",near?:prior?.optJSONArray("visiblePeers")?:JSONArray())
                .put("relatedSource",when{near!=null->"LIVE_SAME_SCOPE_LIST"
                    prior?.optJSONArray("visiblePeers")!=null->"OLDER_VISIBLE_LIST_BEFORE_LINKED_OPEN"
                    else->"NOT_MEASURED"})
                .put("relatedAt",if(near!=null)now else prior?.takeIf{it.optJSONArray("visiblePeers")!=null}?.optLong("intentAt")?:JSONObject.NULL)
        }?:return@readSafely null
        if(ReliableLedger.readForDisplay(svc,AREA,scope.day,key)!=next.toString()||!sameSurface(svc,scope,pin)||!live())
            return@readSafely null
        Logger.i("RECOVERY","private_task_snapshot_committed incident=$key reason=${reason.name} action=${action.name}")
        Ack(key,scope,pin,linked,if(reason==Reason.AD_CANNOT_CLOSE&&action==Action.RECENTS)
            ChallengeEdge.from(task) else null)
    }
    fun dailyTask(a:AdAttempt)=ClosingTask(worker=a.runId,index=a.index,started=a.startedAt,
        lastAction=Action.WATCH_PROVIDER.takeIf{a.dispatchPhase=="DISPATCHED"&&a.dispatchCompletedAt>0L},
        dailyPositionBefore=a.officialBefore)
    fun openingTask(open:Opening)=ClosingTask(worker=open.worker,subject=open.planned,
        lastAction=Action.OPEN_CARD,exactOpenId=open.id)
    fun challengeTask(row:JSONObject,ad:JSONObject,exactOpen:Opening?=null)=ClosingTask(
        worker=ad.optString("runId"),index=ad.optInt("index"),started=ad.optLong("startedAt"),cardKey=row.optString("key"),
        lastAction=if(ad.optString("dispatchPhase")=="DISPATCHED")Action.WATCH_PROVIDER else null,exactOpenId=exactOpen?.id,
        subject=Subject(row.optString("title"),row.optInt("meters"),category=Cat.ofName(row.optString("cat")),
            count=row.optInt("boost",-1),points=row.optInt("offeredReward",-1),
            mission=ad.optJSONObject("officialBinding")?.optLong("missionId"),
            participant=ad.optJSONObject("officialBinding")?.optLong("participationId")))

    fun back(svc:AutoAccessibilityService,ui:Ui,reason:Reason,task:ClosingTask?,live:()->Boolean):Boolean {
        val ack=prepare(svc,reason,Action.BACK,task,live)?:return false
        return ui.recoveryGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,ack.scope.token){
            live()&&beforePhysical(svc,ack)
        }
    }
    fun beforePhysical(svc:AutoAccessibilityService,ack:Ack)=sameSurface(svc,ack.scope,ack.original)
    fun sameOwnerAfterPhysical(svc:AutoAccessibilityService,ack:Ack)=owned(svc,ack.scope)
    internal fun returnedState(old:JSONObject?,key:String,source:String,target:String,controller:String,
        returned:Return,originalMatched:Boolean,at:Long):JSONObject? {
        if(old==null||!returned.terminal()||old.optString("state")!="PROTECTED_PENDING"||
            old.optString("incidentKey")!=key||old.optString("sourceDay")!=source||old.optString("targetDay")!=target||
            old.optString("controller")!=controller||at<old.optLong("at"))return null
        return JSONObject(old.toString()).put("state","WORK_RETURNED")
            .put("priorTaskResult",if(originalMatched)"SAME_VISIBLE_CARD_NOT_A_RECEIPT" else "UNVERIFIED")
            .put("returnedAt",at).put("nextKind",returned.next.name)
    }
    /** This never changes a business order or credits a viewing. Only the carried ACK can close this incident. */
    fun routed(svc:AutoAccessibilityService,ack:Ack,returned:Return,originalMatched:Boolean):Boolean=readSafely {
        if(!returned.terminal()||!owned(svc,ack.scope))return@readSafely false
        ReliableLedger.mutate(svc,AREA,ack.scope.day,ack.key){old->
            if(!owned(svc,ack.scope))null else returnedState(old,ack.key,ack.scope.day,ack.scope.target,
                ack.scope.token.run,returned,originalMatched,System.currentTimeMillis())
        }!=null
    }==true
}

/** Today and reservation entry points call this exact before/after recorder. */
internal object CardOpenObserver {
    fun intend(svc:AutoAccessibilityService,p:TaskRecoveryJournal.OpenPurpose):TaskRecoveryJournal.Opening? =
        TaskRecoveryJournal.beginOpen(svc,p.worker,p.expected,p.live)

    suspend fun observed(svc:AutoAccessibilityService,p:TaskRecoveryJournal.OpenPurpose,ticket:TaskRecoveryJournal.Opening):Boolean {
        if(!p.live()||!TaskRecoveryJournal.opened(svc,ticket,p.live))return false
        TaskRecoveryJournal.bindGenuineOpen(svc,ticket,p.live)
        return p.live()
    }
}
