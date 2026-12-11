package com.anapocket.auto

import android.content.Context
import org.json.JSONObject

/** Resume intent is independent of card attribution. Never synthesizes a challenge or ad receipt. */
internal object NativeResumeEpisode {
    const val HOLD = "official_native_resume_episode_outcome_unverified"
    private const val AREA="ana_native_resume_episode"
    private const val SCOPE="ordinary"
    private const val ID="once_v1"
    data class Ticket(val token:String,val day:String,val started:Long,val origin:String?)
    enum class Terminal { EXACT_ROUTED, NO_CREDIT }
    data class TerminalFrame(val window:Int,val generation:Long,val kind:String,val signature:String)
    data class Witness(val promptWindow:Int,val promptGeneration:Long,val frame:TerminalFrame,val observedAt:Long) {
        fun valid(t:Ticket)=promptWindow>=0&&frame.window>=0&&frame.window!=promptWindow&&frame.generation>promptGeneration&&
            observedAt>=t.started&&frame.kind in setOf("NATIVE_DISPLAY_ERROR","NATIVE_MAX")&&frame.signature.isNotBlank()
        fun json()=JSONObject().put("promptWindow",promptWindow).put("promptGeneration",promptGeneration)
            .put("window",frame.window).put("generation",frame.generation).put("kind",frame.kind)
            .put("signature",frame.signature).put("observedAt",observedAt)
    }
    internal fun confirmedTerminal(promptWindow:Int,promptGeneration:Long,a:TerminalFrame?,b:TerminalFrame?,
                                   observedAt:Long,t:Ticket)=
        if(a==null||a!=b)null else Witness(promptWindow,promptGeneration,a,observedAt).takeIf{it.valid(t)}
    private fun witness(p:JSONObject,t:Ticket):Witness? {
        val raw=p.optJSONObject("terminalWitness")?:return null
        val f=TerminalFrame(raw.optInt("window",-1),raw.optLong("generation",-1L),raw.optString("kind"),raw.optString("signature"))
        return Witness(raw.optInt("promptWindow",-1),raw.optLong("promptGeneration",-1L),f,raw.optLong("observedAt",-1L)).takeIf{it.valid(t)}
    }
    fun held(r:RoutineStepResult):Boolean=r.state=="BLOCKED"&&(r.detail==HOLD||r.blockedReason==HOLD)
    fun held(r:RoutineOutcome):Boolean=r.state=="BLOCKED"&&r.steps.values.any{held(it)}
    fun hold()=RoutineStepResult("BLOCKED",HOLD,false,HOLD)
    fun hasPending(c:Context)=try{read(c)?.has("pending")==true}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:RuntimeException){true}
    fun useMigration(c:Context)=read(c)?.optBoolean("migrationUsed")!=true
    private fun pending(c:Context):JSONObject?=read(c)?.let{if(it.has("pending"))it.getJSONObject("pending") else null}
    private fun ticket(p:JSONObject)=Ticket(p.getString("token"),p.getString("day"),p.getLong("started"),
        if(p.isNull("origin"))null else p.getString("origin"))
    private fun read(c:Context)=ReliableLedger.readForDisplay(c,AREA,SCOPE,ID)?.let(::JSONObject)

    /** This does not authorize any input. It describes whether an old episode was actually consumed or remains uncertain. */
    internal fun next(old:JSONObject?,t:Ticket,freshAt:Long?):JSONObject? {
        if(old?.has("pending")==true||t.token.isBlank()||t.started<=0)return null
        val next=old?.let{JSONObject(it.toString())}?:JSONObject()
        if(t.origin==null) {
            if(next.optBoolean("migrationUsed"))return null
        }else{
            val terminal=next.optLong("terminalAt")
            if(terminal<=0L||freshAt==null||freshAt<=terminal||freshAt>t.started)return null
            if(next.optJSONObject("origins")?.has(t.origin)==true)return null
        }
        next.put("pending",JSONObject().put("token",t.token).put("day",t.day).put("started",t.started)
            .put("origin",t.origin?:JSONObject.NULL).put("sent",false))
        return next
    }
    fun claim(c:Context,t:Ticket,freshAt:Long?,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->if(live())next(old,t,freshAt) else null}!=null
    internal fun edgeState(old:JSONObject?,t:Ticket):JSONObject? {
        val p=old?.optJSONObject("pending")?:return null
        if(p.optString("token")!=t.token||p.optString("day")!=t.day||p.optBoolean("edge"))return null
        val next=JSONObject(old.toString())
        next.getJSONObject("pending").put("edge",true)
        if(t.origin==null)next.put("migrationUsed",true)
        else (next.optJSONObject("origins")?:JSONObject().also{next.put("origins",it)}).put(t.origin,true)
        return next
    }
    fun enterEdge(c:Context,t:Ticket,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->if(live())edgeState(old,t) else null}!=null
    internal fun releasePrepared(old:JSONObject?,t:Ticket,localCallbackRefused:Boolean=false):JSONObject? {
        val p=old?.optJSONObject("pending")?:return null
        if(p.optString("token")!=t.token||p.optString("day")!=t.day||p.optBoolean("sent")||
            p.optBoolean("edge")&&!localCallbackRefused)return null
        return JSONObject(old.toString()).also{
            it.remove("pending");it.put("lastNotSent",t.token)
            // Only the owning synchronous callback can know no native call was made after the edge.
            if(p.optBoolean("edge")&&localCallbackRefused){
                if(t.origin==null)it.remove("migrationUsed") else it.optJSONObject("origins")?.remove(t.origin)
            }
        }
    }
    fun notSent(c:Context,t:Ticket,localCallbackRefused:Boolean=false):Boolean =
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->releasePrepared(old,t,localCallbackRefused)}!=null
    fun sent(c:Context,t:Ticket):Boolean=change(c,t){p->if(p.optBoolean("edge"))p.put("sent",true)}
    fun witnessedUnmatchedTerminal(c:Context,t:Ticket,proof:Witness):Boolean =
        proof.valid(t)&&change(c,t){p->
            if(p.optBoolean("edge")&&p.optBoolean("sent")&&!p.has("terminalWitness"))p.put("terminalWitness",proof.json())
        }
    private fun change(c:Context,t:Ticket,change:(JSONObject)->Unit):Boolean =
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->
            val p=old?.optJSONObject("pending")?:return@mutate null
            if(p.optString("token")!=t.token||p.optString("day")!=t.day)return@mutate null
            change(p);old
        }!=null
    internal fun finishState(old:JSONObject?,t:Ticket,terminal:Terminal,closedAt:Long,proof:Boolean):JSONObject? {
        val p=old?.optJSONObject("pending")?:return null
        if(!proof||p.optString("token")!=t.token||p.optString("day")!=t.day||!p.optBoolean("edge")||
            !p.optBoolean("sent")||closedAt<t.started||terminal==Terminal.NO_CREDIT&&witness(p,t)==null)return null
        return JSONObject(old.toString()).also{
            it.remove("pending")
            it.put("terminalAt",closedAt).put("terminal",terminal.name).put("closedDay",t.day)
        }
    }
    fun finish(c:Context,t:Ticket,terminal:Terminal,proof:()->Boolean):Boolean =
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->finishState(old,t,terminal,System.currentTimeMillis(),proof())}!=null

    private fun neutral(svc:AutoAccessibilityService,date:String):Int? {
        if(MaxBoostCoordinator.hasPending(svc,date,readOnly=true)||MaxBoostCoordinator.visible(svc)||
            ReserveHandover.dialogVisible(svc))return null
        return ManualTomorrow.nativeShape(svc,false,list=true)?:ManualTomorrow.nativeShape(svc,false)
    }
    suspend fun retainsHold(svc:AutoAccessibilityService,run:String,date:String):Boolean = try{
        reconcileHold(svc,run,date)
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:RuntimeException){true}
    private suspend fun reconcileHold(svc:AutoAccessibilityService,run:String,date:String):Boolean {
        val p=pending(svc)?:return false
        val t=ticket(p)
        if(!p.optBoolean("edge")&&!p.optBoolean("sent"))return !notSent(svc,t)
        // A new date is not evidence. A positively witnessed prior terminal can be retired without touching that day's row.
        if(!p.optBoolean("sent")||witness(p,t)==null)return true
        val owner=CheckinRuntime.ownership.owner()?:return true
        fun live()=AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==run&&
            AutoAccessibilityService.activeRoutineDay()==date&&TokyoDate.of()==date&&!AutoAccessibilityService.stopRequested&&
            owner.app=="ANA"&&owner.run==run&&CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
            NativeDailyLaunchRecovery.awakeUnlocked(svc)&&AccountSafetyStore.pending(svc)==null
        if(!live())return true
        val stableGeneration=DetailEvents.generation()
        val stableActivity=AutoAccessibilityService.foregroundActivity
        fun stable()=live()&&DetailEvents.generation()==stableGeneration&&AutoAccessibilityService.foregroundActivity==stableActivity
        val first=neutral(svc,date)?:return true
        if(!stable())return true
        kotlinx.coroutines.delay(350)
        if(!stable()||neutral(svc,date)!=first||!stable())return true
        // No read-only SQLite session inside the exclusive write transaction.
        return !finish(svc,t,Terminal.NO_CREDIT){stable()&&GridOriginalFront.clear(svc,first)}
    }

    /** Historical possible-owner charges are deliberately absent. Armed/active/positive prior resume are separate. */
    internal fun noInputInFlight(row:JSONObject,controller:String?=null):Boolean {
        val ads=row.optJSONArray("ads")?:return true
        val a=ads.optJSONObject(ads.length()-1)?:return true
        if(ResumeQuota.sent(row)>0&&!ResumeQuota.ended(row))return false
        if(a.optBoolean("confirmed")||a.optBoolean("officialNoGain"))return true
        if(a.optString("dispatchPhase")=="NOT_DISPATCHED")return true
        if(a.optString("dispatchPhase")!="DISPATCHED"||a.optLong("finishedAt")<=0L)return false
        val stage=a.optString("nativeRecoveryStage")
        val original=a.optJSONObject("officialBinding")?.optString("controllerRun").orEmpty()
        // Old removal intent is not a current action. The exclusive live ANA lease disqualifies its old controller.
        val dormant=controller!=null&&original.isNotBlank()&&original!=controller
        return a.optString("state") in setOf("FAILED","UNCONFIRMED")&&
            (dormant||stage !in setOf("REMOVE_ONLY_OBSERVED_ANA_TASK","REMOVED_AND_RELAUNCHED_REVIEW_REQUIRED"))&&
            a.optInt("officialPromptResumeRequests")==0
    }
}
