package com.anapocket.auto

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/** App-private, durable evidence for a physical ANA recovery. It never implies an official reward. */
internal object TaskRecoveryJournal {
    const val AREA="ana_private_task_recovery_v1"
    private const val OPEN="current_open"
    enum class Reason { RECENTS_RECOVERY, OPAQUE_REOPEN, AD_CANNOT_CLOSE, REWARD_STUCK, DAILY_LOADING,
        DAILY_UNCOUNTED, RESERVATION_RECOVERY, ERROR_BACK, STALLED_WATCH_BACK }
    enum class Action { OPEN_CARD, WATCH_PROVIDER, RECENTS, BACK }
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
        val cardKey:String?=null) {
        fun json()=JSONObject().put("worker",worker?.takeIf{UnifiedSweepFacts.id(it,"CH")||UnifiedSweepFacts.id(it,"AD")}?:JSONObject.NULL)
            .put("index",index?.takeIf{it>0}?:JSONObject.NULL).put("started",started?.takeIf{it>0}?:JSONObject.NULL)
            .put("subject",subject?.json()?:JSONObject.NULL).put("cardKey",cardKey?.take(240)?:JSONObject.NULL)
    }
    /** Receipt of a successful FULL SQLite transaction and positive re-read; held only by its own recovery port. */
    class Ack internal constructor(internal val key:String,internal val scope:Owner,internal val original:Surface)
    data class Owner(val token:UiOwnership.Token,val day:String,val target:String,val pass:ReserveDay.Pass?)
    data class Surface(val window:Int,val generation:Long,val activity:String,val risk:Long,val provider:Boolean)
    data class Opening(val id:String,val scope:Owner,val worker:String,val planned:Subject)
    private data class LiveRecovery(val ack:Ack,val reopenedAt:Long,val window:Int,val generation:Long,
        val attached:String?=null,val returned:CurrentOfficialResume.Card?=null)
    @Volatile private var liveRecovery:LiveRecovery?=null
    private data class RuntimeOpened(val opened:Opening,val card:CurrentOfficialResume.Card)
    @Volatile private var liveOpen:RuntimeOpened?=null
    fun liveOpenedForResume(svc:AutoAccessibilityService,scope:CurrentOfficialResume.Scope):CurrentOfficialResume.Card? =
        liveOpen?.takeIf{owned(svc,it.opened.scope)&&it.opened.scope.token.run==scope.owner&&
            it.opened.scope.day==scope.day&&it.card.validFor(scope)}?.card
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
        liveOpen=RuntimeOpened(t,CurrentOfficialResume.Card(t.scope.target,cat,title,meters,id?.missionId,id?.participationId))
    }

    /** Called only by the managed executor after individually verified removal, actual launch and observed ANA.
     * Evidence prepared before Recents does not enter this state by itself. */
    fun normalReopenObserved(svc:AutoAccessibilityService,ack:Ack):Boolean=readSafely{
        val pin=surface(svc,ack.scope)?:return@readSafely false
        if(pin.provider)return@readSafely false
        val now=System.currentTimeMillis()
        val updated=ReliableLedger.mutate(svc,AREA,ack.scope.day,ack.key){old->
            if(old==null||old.optString("state")!="PROTECTED_PENDING"||old.has("normalReopenAt")||
                !sameSurface(svc,ack.scope,pin))null else old.put("normalReopenAt",now).put("nativeReopenWindow",pin.window)
        }?:return@readSafely false
        if(ReliableLedger.readForDisplay(svc,AREA,ack.scope.day,ack.key)!=updated.toString()||
            !sameSurface(svc,ack.scope,pin))return@readSafely false
        liveRecovery=LiveRecovery(ack,now,pin.window,pin.generation)
        Logger.i("RECOVERY","incident="+ack.key+" normal_reopen_observed; official_result_pending")
        true
    }==true
    fun hasLiveNormalReopen(svc:AutoAccessibilityService,ack:Ack):Boolean {
        val state=liveRecovery?:return false
        return state.ack===ack&&owned(svc,ack.scope)&&System.currentTimeMillis()-state.reopenedAt in 0..60_000L
    }
    fun attachCurrent(svc:AutoAccessibilityService,scope:CurrentOfficialResume.Scope,token:String):Ack?=readSafely{
        val link=liveRecovery?:return@readSafely null
        if(link.attached!=null||!owned(svc,link.ack.scope)||link.ack.scope.token.run!=scope.owner||
            link.ack.scope.day!=scope.day||link.ack.scope.target!=scope.target)return@readSafely null
        val saved=ReliableLedger.mutate(svc,AREA,scope.day,link.ack.key){old->
            if(old==null||old.optString("state")!="PROTECTED_PENDING"||old.optLong("normalReopenAt")!=link.reopenedAt||
                old.has("currentSession")||!owned(svc,link.ack.scope))null
            else old.put("currentSession",token).put("currentAttachedAt",System.currentTimeMillis())
        }?:return@readSafely null
        if(saved.optString("currentSession")!=token)return@readSafely null
        liveRecovery=link.copy(attached=token)
        link.ack
    }
    fun measuredCurrentRoute(svc:AutoAccessibilityService,link:Ack,token:String,card:CurrentOfficialResume.Card,
        list:CurrentOfficialResume.ListReturn):Boolean=readSafely{
        val current=liveRecovery?:return@readSafely false
        if(current.ack!==link||current.attached!=token||current.returned!=null||!owned(svc,link.scope)||
            card.day!=link.scope.target||list.day!=card.day||list.cat!=card.cat||list.position.isBlank())return@readSafely false
        val written=ReliableLedger.mutate(svc,AREA,link.scope.day,link.key){old->
            if(old==null||old.optString("state")!="PROTECTED_PENDING"||old.optString("currentSession")!=token||!owned(svc,link.scope))null
            else old.put("currentOfficialCard",card.json()).put("verifiedMaxAndListAt",System.currentTimeMillis())
        }?:return@readSafely false
        if(written.optLong("verifiedMaxAndListAt")<=0)return@readSafely false
        liveRecovery=current.copy(returned=card)
        true
    }==true

    fun nextEligibleOpened(svc:AutoAccessibilityService,card:Subject,live:()->Boolean):Boolean {
        val l=liveRecovery?:return false
        val finished=l.returned?:return false
        val title=card.title?:return false
        if(!live()||!owned(svc,l.ack.scope)||card.category==null||card.meters==null||
            card.category==finished.cat&&card.meters==finished.meters&&Cards.sameListTitle(title,finished.title))return false
        return conclude(svc,l,Return(true,true,Return.Next.ELIGIBLE_IN_SAME_QUEUE))
    }
    fun verifiedEmpty(svc:AutoAccessibilityService,controller:String,allFresh:Boolean,live:()->Boolean):Boolean{
        val l=liveRecovery?:return false
        if(!allFresh||!live()||l.ack.scope.token.run!=controller||l.returned==null||!owned(svc,l.ack.scope))return false
        return conclude(svc,l,Return(true,true,Return.Next.VERIFIED_COMPLETE_SCAN_EMPTY))
    }
    private fun conclude(svc:AutoAccessibilityService,recovery:LiveRecovery,outcome:Return):Boolean{
        val current=recovery.returned?:return false
        val key=recovery.ack.key
        val incident=ReliableLedger.readForDisplay(svc,AREA,recovery.ack.scope.day,key)?.let(::JSONObject)?:return false
        if(incident.optString("currentSession")!=recovery.attached||incident.optLong("verifiedMaxAndListAt")<=0)return false
        val old=incident.optJSONObject("task")?.optJSONObject("subject")?:incident.optJSONObject("lastOpened")
        val matched=old?.optLong("mission")?.takeIf{it>0}==current.mission&&current.mission!=null&&
            old?.optLong("participant")?.takeIf{it>0}==current.participant&&current.participant!=null
        val done=routed(svc,recovery.ack,outcome,matched)
        if(done&&liveRecovery===recovery)liveRecovery=null
        if(done)Logger.i("RECOVERY","incident=$key current_work_restored old_card="+
            (if(matched)"SAME_VISIBLE_ID_NOT_A_RECEIPT" else "UNVERIFIED")+" next="+outcome.next.name+" old_receipt_unchanged=true")
        return done
    }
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
    private fun surface(svc:AutoAccessibilityService,scope:Owner):Surface? {
        if(!owned(svc,scope))return null
        val activity=AutoAccessibilityService.foregroundActivity
        val provider=AdSdkWindows.contains(activity)
        if(!provider&&!MaxBoostDialogPolicy.nativeHost(activity))return null
        val w=FocusedOwnedWindow.window(svc,StartupPolicy.ANA)?:return null
        return Surface(w,DetailEvents.generation(),activity,AccountSafetyStore.changeSerial,provider)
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

    fun beginOpen(svc:AutoAccessibilityService,worker:String,expected:Subject,live:()->Boolean):Opening?=readSafely {
        val scope=owner(svc)?:return@readSafely null
        val pin=surface(svc,scope)?:return@readSafely null
        if(pin.provider||worker.isBlank()||!live())return@readSafely null
        val id=java.util.UUID.randomUUID().toString()
        val visiblePeers=peers(svc,scope,pin,expected.category)
        val created=ReliableLedger.mutate(svc,AREA,scope.day,id){old->
            if(old!=null||!sameSurface(svc,scope,pin)||!live())null else JSONObject()
                .put("state","OPEN_INTENT").put("sourceDay",scope.day).put("targetDay",scope.target)
                .put("controller",scope.token.run).put("worker",worker).put("planned",expected.json())
                .put("openedAt",JSONObject.NULL).put("intentAt",System.currentTimeMillis())
                .put("visiblePeers",visiblePeers?:JSONObject.NULL)
                .put("peerSource",if(visiblePeers==null)"NOT_MEASURED" else "LIVE_APPLICABLE_LIST_BEFORE_OPEN")
        }?:return@readSafely null
        if(ReliableLedger.readForDisplay(svc,AREA,scope.day,id)!=created.toString())return@readSafely null
        Opening(id,scope,worker,expected)
    }
    /** Call only after the same native open operation. Unknown fields are not filled from the plan. */
    fun opened(svc:AutoAccessibilityService,opening:Opening,live:()->Boolean):Boolean=readSafely {
        val scope=opening.scope
        val pin=surface(svc,scope)?:return@readSafely false
        val measured=evidence(svc,scope,pin)?.takeIf{it.second}?.first?:return@readSafely false
        val actual=ReliableLedger.mutate(svc,AREA,scope.day,opening.id){old->
            if(old==null||old.optString("state")!="OPEN_INTENT"||!sameSurface(svc,scope,pin)||!live())null
            else old.put("state","OPENED").put("openedAt",System.currentTimeMillis()).put("actual",measured.json())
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
        val previousPointer=ReliableLedger.readForDisplay(svc,AREA,scope.day,OPEN)?.let(::JSONObject)
        val openId=previousPointer?.takeIf{it.optString("controller")==scope.token.run}?.optString("id")?.takeIf{it.isNotBlank()}
        val prior=openId?.let{ReliableLedger.readForDisplay(svc,AREA,scope.day,it)?.let(::JSONObject)}?.takeIf{
            it.optString("state")=="OPENED"&&it.optString("targetDay")==scope.target&&
                (task?.worker==null||it.optString("worker")==task.worker)&&
                (task?.started==null||it.optLong("openedAt") in 1..task.started)
        }
        val near=peers(svc,scope,pin,shown?.category?:task?.subject?.category)
        if(!sameSurface(svc,scope,pin)||!live())return@readSafely null
        val key=java.util.UUID.randomUUID().toString()
        val next=ReliableLedger.mutate(svc,AREA,scope.day,key){old->
            if(old!=null||!sameSurface(svc,scope,pin)||!live())null else JSONObject()
                .put("state","PROTECTED_PENDING").put("incidentKey",key).put("sourceDay",scope.day).put("targetDay",scope.target)
                .put("controller",scope.token.run).put("at",now).put("reason",reason.name).put("lastAction",action.name)
                .put("window",pin.window).put("nativeScene",if(pin.provider)"OWNED_PROVIDER" else "ANA_NATIVE")
                .put("current",shown?.json()?:JSONObject.NULL).put("task",task?.json()?:JSONObject.NULL)
                .put("lastOpened",prior?.optJSONObject("actual")?:JSONObject.NULL)
                .put("lastOpenedAt",prior?.optLong("openedAt")?.takeIf{it>0}?:JSONObject.NULL)
                .put("linkedOpenId",openId?.takeIf{prior!=null}?:JSONObject.NULL)
                .put("related",near?:prior?.optJSONArray("visiblePeers")?:JSONArray())
                .put("relatedSource",when{near!=null->"LIVE_SAME_SCOPE_LIST"
                    prior?.optJSONArray("visiblePeers")!=null->"OLDER_VISIBLE_LIST_BEFORE_LINKED_OPEN"
                    else->"NOT_MEASURED"})
                .put("relatedAt",if(near!=null)now else prior?.takeIf{it.optJSONArray("visiblePeers")!=null}?.optLong("intentAt")?:JSONObject.NULL)
        }?:return@readSafely null
        if(ReliableLedger.readForDisplay(svc,AREA,scope.day,key)!=next.toString()||!sameSurface(svc,scope,pin)||!live())
            return@readSafely null
        Logger.i("RECOVERY","private_task_snapshot_committed incident=$key reason=${reason.name} action=${action.name}")
        Ack(key,scope,pin)
    }
    fun challengeTask(row:JSONObject,ad:JSONObject)=ClosingTask(
        worker=ad.optString("runId"),index=ad.optInt("index"),started=ad.optLong("startedAt"),cardKey=row.optString("key"),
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
            .put("returnedAt",at)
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
    suspend fun open(svc:AutoAccessibilityService,worker:String,expected:TaskRecoveryJournal.Subject,
        live:()->Boolean,physicalOpen:suspend ()->Boolean):Boolean {
        val ticket=TaskRecoveryJournal.beginOpen(svc,worker,expected,live)?:return false
        if(!live()||!physicalOpen()||!live()||!TaskRecoveryJournal.opened(svc,ticket,live))return false
        TaskRecoveryJournal.bindGenuineOpen(svc,ticket,live)
        return live()
    }
}
