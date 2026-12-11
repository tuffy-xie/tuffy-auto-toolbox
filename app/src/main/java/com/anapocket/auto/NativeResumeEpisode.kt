package com.anapocket.auto

import android.content.Context
import org.json.JSONObject

/** Resume intent is independent of card attribution. Never synthesizes a challenge or ad receipt. */
internal object NativeResumeEpisode {
    const val HOLD = "official_native_resume_episode_outcome_unverified"
    private const val HISTORICAL="historicalUnlinked"
    private const val USER="user_verified_native_handoff:"
    private const val CURRENT_SCHEMA=2
    class PendingOutcome:IllegalStateException(HOLD)
    private const val AREA="ana_native_resume_episode"
    private const val SCOPE="ordinary"
    private const val ID="once_v1"
    data class Ticket(val token:String,val day:String,val started:Long,val origin:String?)
    enum class Terminal { EXACT_ROUTED, NO_CREDIT }
    enum class MatchedOutcome { STABLE_OFFER_NO_GAIN, OFFICIAL_ADVANCED }
    enum class LateProgress { NONE, OFFICIAL_RECEIPT, OWNED_NEXT_CHECK }
    data class Match(val key:String,val run:String,val index:Int,val started:Long,val mission:Long,val participant:Long,
                     val beforeBoost:Int,val before:Int,val expected:Int,val steps:List<Int>) {
        val identity get()=OfficialChallengeIdentity(mission,participant,beforeBoost)
        fun valid(t:Ticket)=key.isNotBlank()&&run.isNotBlank()&&index>0&&started in 1..t.started&&
            mission>0&&participant>0&&beforeBoost in 0..4&&steps.size==5&&steps.all{it>0}&&before>0&&
            before+steps[beforeBoost]==expected
        // Closed receipt recovery after process loss, never an entrance to the active continuation.
        fun reachedExactEnd(t:Ticket,row:JSONObject?,routed:(MaxBoostBinding)->Boolean)=valid(t)&&
            SharedChallengeContinuation.Original(t.day,key,index,"$run|$index|$started",identity,t.token).reachedEnd(row,routed)
        fun json()=JSONObject().put("key",key).put("run",run).put("index",index).put("started",started)
            .put("mission",mission).put("participant",participant).put("boost",beforeBoost).put("before",before)
            .put("expected",expected).put("steps",org.json.JSONArray(steps))
        fun classify(shown:OfficialChallengeIdentity,labels:List<String>):MatchedOutcome? {
            if(!identity.sameParticipation(shown))return null
            return when(OpaqueRecoveryPolicy.outcome(beforeBoost,before,expected,steps,labels)){
                "NO_GAIN"->MatchedOutcome.STABLE_OFFER_NO_GAIN.takeIf{shown.boostCount==beforeBoost}
                "ADVANCED"->MatchedOutcome.OFFICIAL_ADVANCED.takeIf{shown.boostCount==beforeBoost+1}
                else->null
            }
        }
    }

    /** Scoped to the first appended tail immediately after exact original NO_GAIN. A later failing ordinal
     * or delayed MAX remains held under its existing route, never retried by this matcher. */
    internal data class ProtectedLateTail(val panel:Match,val controller:String,val version:Long,val dispatchAt:Long,
        val finishedAt:Long,val proved:Boolean)
    internal fun protectedLateTail(t:Ticket,m:Match,row:JSONObject):ProtectedLateTail? {
        if(!m.valid(t)||row.optString("date")!=t.day||row.optString("key")!=m.key||!row.optBoolean("joined")||
            ReserveDay.handedOver(row,t.day))return null
        val ads=row.optJSONArray("ads")?:return null
        if(ads.length()!=m.index+1)return null
        val prior=ads.optJSONObject(m.index-1)?:return null
        val ad=ads.optJSONObject(m.index)?:return null
        val proof=ad.optJSONObject("officialBinding")?:return null
        val newIndex=ad.optInt("index")
        val run=ad.optString("runId")
        val controller=proof.optString("controllerRun")
        val oldEnd=prior.optLong("finishedAt")
        val began=ad.optLong("startedAt")
        val depart=ad.optLong("dispatchCompletedAt")
        val end=if(ad.has("protectedLateReceiptAt"))ad.optLong("protectedLateOriginalFinishedAt") else ad.optLong("finishedAt")
        val version=proof.optLong("anaVersionCode")
        if(ResumeQuota.attemptOf(prior)!="${m.run}|${m.index}|${m.started}"||
            prior.optString("dispatchPhase")!="DISPATCHED"||!OfficialChallengeBinding.matches(row,prior,m.identity)||
            prior.optString("state")!="FAILED"||prior.optBoolean("confirmed")||!prior.optBoolean("officialNoGain")||prior.has("officialReceiptIdentity")||
            prior.optInt("offeredBefore")!=m.before||prior.optInt("expectedOfferedAfter")!=m.expected||
            prior.optString("officialPromptOutcome")!="NO_GAIN"||
            prior.optString("reason")!="official_resumed_session_confirms_boost_not_applied"||
            prior.optString("nativeResumeNoGainEpisode")!=t.token||oldEnd !in t.started..began||
            newIndex!=ads.length()||!UnifiedSweepFacts.id(run,"CH")||!UnifiedSweepFacts.id(controller,"RT")||
            began<=t.started||depart<began||end<depart||version<=0||
            ad.optString("dispatchPhase")!="DISPATCHED"||!ad.optBoolean("adDepartureObserved")||
            ad.optBoolean("initialJoin")||ad.optBoolean("officialNoGain")||
            !OfficialChallengeBinding.matches(row,ad,m.identity)||proof.optInt("boostBefore",-1)!=m.beforeBoost||
            ad.optInt("offeredBefore")!=m.before||ad.optInt("expectedOfferedAfter")!=m.expected)return null
        val steps=ad.optJSONArray("boostSteps")?:return null
        if((0 until steps.length()).map{steps.optInt(it)}!=m.steps)return null
        val ordinal=m.beforeBoost+1
        val receipt=ad.optJSONObject("officialReceiptIdentity")
        val proved=ad.optBoolean("confirmed")&&m.beforeBoost in 0..3&&
            ad.optString("protectedLateEpisode")==t.token&&ad.optString("reason")=="exact_late_protected_ordinal"&&
            ad.optLong("protectedLateReceiptAt")>=end&&ad.optInt("afterSerial")==ordinal+1&&
            receipt!=null&&receipt.optString("source")==OfficialChallengeBinding.SOURCE&&
            receipt.optLong("missionId")==m.mission&&receipt.optLong("participationId")==m.participant&&
            receipt.optLong("observedAt")==ad.optLong("protectedLateReceiptAt")&&
            row.optInt("boost")==ordinal&&row.optInt("offeredReward")==m.expected&&row.optString("state")=="JOINED"
        val unresolved=!ad.optBoolean("confirmed")&&!ad.has("officialReceiptIdentity")&&!ad.has("protectedLateEpisode")&&
            ad.optString("state")=="UNCONFIRMED"&&ad.optString("reason") in setOf("ad_timeout_95s","ad_part_timeout_95s","ad_timeout_300s")&&
            row.optString("state")=="UNCONFIRMED"&&row.optInt("boost",-1)==m.beforeBoost&&row.optInt("offeredReward",-1)==m.before
        if(!proved&&!unresolved||m.beforeBoost>3)return null // A late MAX dialog has its own established route; not an offer for a next ordinal.
        return ProtectedLateTail(m.copy(run=run,index=newIndex,started=began),controller,version,depart,end,proved)
    }

    internal fun lateReceiptState(t:Ticket,m:Match,expected:ProtectedLateTail,row:JSONObject,actual:MatchedOutcome,at:Long):JSONObject? {
        if(actual!=MatchedOutcome.OFFICIAL_ADVANCED||expected.proved||at<expected.finishedAt||protectedLateTail(t,m,row)!=expected)return null
        val copy=JSONObject(row.toString())
        val ordinal=expected.panel.beforeBoost+1
        val a=copy.getJSONArray("ads").getJSONObject(expected.panel.index-1)
        a.put("previousFailure",a.getString("reason")).put("state",AdState.REWARD_CONFIRMED.name).put("confirmed",true)
            .put("protectedLateEpisode",t.token).put("protectedLateOriginalFinishedAt",expected.finishedAt)
            .put("protectedLateReceiptAt",at).put("reason","exact_late_protected_ordinal")
            .put("receiptObservedAt",at).put("afterSerial",ordinal+1).put("offeredAfter",expected.panel.expected)
            .put("officialReceiptIdentity",JSONObject().put("missionId",m.mission).put("participationId",m.participant)
                .put("observedAt",at).put("source",OfficialChallengeBinding.SOURCE))
        copy.put("boost",ordinal).put("offeredReward",expected.panel.expected).put("state","JOINED")
        copy.remove("error")
        return copy
    }

    // A no-STARTUP legacy continuation's history may start at finalization, so require the exact terminal
    // controller and finish bound, never a fabricated interval overlap.
    internal fun protectedTailControllerFinished(history:org.json.JSONArray,t:Ticket,tail:ProtectedLateTail):Boolean {
        val rt=(0 until history.length()).mapNotNull{history.optJSONObject(it)}.filter{
            it.optString("runId")==tail.controller&&it.optString("date")==t.day
        }.singleOrNull()?:return false
        val end=rt.optLong("finishedAt")
        val detail=rt.optString("detail")
        return rt.optString("state")=="BLOCKED"&&rt.optLong("startedAt") in 1..end&&end>=tail.finishedAt&&
            (detail==HOLD||detail.startsWith(HOLD+"；")||rt.optJSONObject("steps")?.let{steps->
                steps.keys().asSequence().any{steps.optJSONObject(it)?.optString("detail")==HOLD}
            }==true)
    }

    internal fun canReconcileProtectedTail(c:Context,t:Ticket,original:Match):Boolean =
        sentPending(read(c),t)?.let{p->p.optString("matchedOutcome")==MatchedOutcome.STABLE_OFFER_NO_GAIN.name&&
            matched(p,t)==original&&!p.has("adapterOwner")&&!p.has("adapterMax")&&!p.has("terminalWitness")}==true

    private fun matched(p:JSONObject,t:Ticket):Match? {
        val m=p.optJSONObject("matchedOriginal")?:return null
        val steps=m.optJSONArray("steps")?:return null
        return Match(m.optString("key"),m.optString("run"),m.optInt("index"),m.optLong("started"),
            m.optLong("mission"),m.optLong("participant"),m.optInt("boost",-1),m.optInt("before"),m.optInt("expected"),
            (0 until steps.length()).map{steps.optInt(it)}).takeIf{it.valid(t)}
    }

    private fun sentPending(old:JSONObject?,t:Ticket):JSONObject? = old?.optJSONObject("pending")?.takeIf{
        ticket(it)==t&&it.optBoolean("edge")&&it.optBoolean("sent")
    }

    internal fun matchState(old:JSONObject?,t:Ticket,m:Match):JSONObject? {
        val p=sentPending(old,t)?:return null
        if(!m.valid(t)||p.has("matchedOriginal")||p.has("terminalWitness"))return null
        return JSONObject(old.toString()).also{it.getJSONObject("pending").put("matchedOriginal",m.json())}
    }

    internal fun observationState(old:JSONObject?,t:Ticket,m:Match,kind:MatchedOutcome):JSONObject? {
        val p=sentPending(old,t)?:return null
        if(matched(p,t)!=m||p.optString("matchedOutcome")==kind.name||
            p.optString("matchedOutcome")==MatchedOutcome.OFFICIAL_ADVANCED.name)return null
        return JSONObject(old.toString()).also{it.getJSONObject("pending").put("matchedOutcome",kind.name)}
    }

    data class BoundOwner(val day:String,val key:String,val index:Int,val attempt:String,val mission:Long,val participant:Long) {
        private val identity get()=OfficialChallengeIdentity(mission,participant,null)
        fun keepsOriginal(row:JSONObject?):Boolean {
            if(row==null||row.optString("date")!=day||row.optString("key")!=key||!row.optBoolean("joined"))return false
            val a=row.optJSONArray("ads")?.optJSONObject(index-1)?:return false
            return a.optString("dispatchPhase")=="DISPATCHED"&&ResumeQuota.attemptOf(a)==attempt&&
                OfficialChallengeBinding.participation(row,a)?.sameParticipation(identity)==true
        }
        fun acceptsAdvance(row:JSONObject?,ordinal:Int):Boolean {
            if(row==null||ordinal !in 1..5||!keepsOriginal(row)||row.optInt("boost")!=ordinal)return false
            val ads=row.optJSONArray("ads")?:return false
            val tail=ads.optJSONObject(ads.length()-1)?:return false
            val receipt=tail.optJSONObject("officialReceiptIdentity")
            return tail.optInt("index")==ads.length()&&tail.optString("dispatchPhase")=="DISPATCHED"&&
                tail.optBoolean("confirmed")&&tail.optInt("afterSerial")==ordinal+1&&!tail.optBoolean("officialNoGain")&&
                OfficialChallengeBinding.participation(row,tail)?.sameParticipation(identity)==true&&
                (if(tail.has("officialReceiptIdentity"))receipt?.optLong("missionId")==mission&&
                    receipt?.optLong("participationId")==participant&&receipt?.optString("source")==OfficialChallengeBinding.SOURCE&&
                    (receipt?.optLong("observedAt")?:0)>0
                 else tail.optString("officialPromptOutcome")=="ADVANCED"&&
                    tail.optString("reason")=="bound_official_resume_confirms_boost_advance")
        }
        fun finalBinding(row:JSONObject?):MaxBoostBinding? {
            if(row==null||row.optString("state")!="BOOST_MAX_CONFIRMED"||!acceptsAdvance(row,5))return null
            return MaxBoostCompletionStore.fromRow(row,day)
        }
        fun scoped(reserve:ReserveDay.Pass?,liveUnappliedEpisode:String?)=SharedChallengeContinuation.Original(
            day,key,index,attempt,identity,liveUnappliedEpisode,reserve?.runDay,true)
        fun json()=JSONObject().put("day",day).put("key",key).put("index",index).put("attempt",attempt)
            .put("mission",mission).put("participant",participant)
    }
    fun ownerCandidate(row:JSONObject,a:JSONObject,shown:OfficialChallengeIdentity):BoundOwner? {
        if(!OfficialChallengeBinding.matches(row,a,shown))return null
        return BoundOwner(row.optString("date"),row.optString("key"),a.optInt("index"),ResumeQuota.attemptOf(a),
            shown.missionId,shown.participationId?:return null).takeIf{it.keepsOriginal(row)}
    }
    /** Terminal-only proof: adapter mode (including a reservation target) never falls back to Today scope. */
    internal fun adapterRouted(t:Ticket,owner:BoundOwner,alsoMatched:Match?,row:JSONObject?,
        routed:(MaxBoostBinding)->Boolean):Boolean {
        if(t.origin?.startsWith(ADAPTER)!=true||owner.day!=t.day)return false
        if(alsoMatched!=null&&(!alsoMatched.valid(t)||owner.key!=alsoMatched.key||owner.index!=alsoMatched.index||
            owner.attempt!="${alsoMatched.run}|${alsoMatched.index}|${alsoMatched.started}"||
            owner.mission!=alsoMatched.mission||owner.participant!=alsoMatched.participant))return false
        return owner.finalBinding(row)?.let(routed)==true
    }
    private fun adapterOwner(p:JSONObject):BoundOwner?=p.optJSONObject("adapterOwner")?.let{
        BoundOwner(it.optString("day"),it.optString("key"),it.optInt("index"),it.optString("attempt"),
            it.optLong("mission"),it.optLong("participant"))
    }
    fun rememberAdapterOwner(c:Context,t:Ticket,owner:BoundOwner,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->
            val p=sentPending(old,t)?:return@mutate null
            if(!live()||owner.day!=t.day||owner.index<=0||owner.mission<=0||owner.participant<=0||
                owner.key.isBlank()||owner.attempt.isBlank()||adapterOwner(p)?.let{it!=owner}==true)return@mutate null
            if(!p.has("adapterOwner"))p.put("adapterOwner",owner.json())
            old
        }!=null

    fun rememberMatch(c:Context,t:Ticket,m:Match,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->if(live())matchState(old,t,m) else null}!=null

    fun rememberOutcome(c:Context,t:Ticket,m:Match,kind:MatchedOutcome,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->if(live())observationState(old,t,m,kind) else null}!=null

    /** The known ANA action has an unlabeled container and distinct visible text child. */
    internal fun <T> selectNativeBoostControl(nodes:List<T>,id:(T)->String?,label:(T)->String,clickable:(T)->Boolean,
        directChild:(T,T)->Boolean):T? {
        val pkg=StartupPolicy.ANA
        val control=nodes.singleOrNull{id(it)=="$pkg:id/button_see_ad"}?:return null
        val copy=nodes.singleOrNull{id(it)=="$pkg:id/button_see_ad_text"}?:return null
        return control.takeIf{clickable(it)&&label(copy)=="動画を見て報酬をブースト"&&directChild(it,copy)}
    }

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
    fun held(r:RoutineStepResult):Boolean=r.state=="BLOCKED"&&(r.detail==HOLD||r.blockedReason==HOLD||
        r.blockedReason==StalledAdRestartPolicy.OWNED_WATCH_HOLD)
    fun held(r:RoutineOutcome):Boolean=r.state=="BLOCKED"&&r.steps.values.any{held(it)}
    fun hold()=RoutineStepResult("BLOCKED",HOLD,false,HOLD)
    fun hasPending(c:Context)=try{read(c)?.has("pending")==true}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:RuntimeException){true}
    enum class LegacyHandoff { NOT_SENT, PENDING, RESOLVED }
    fun useMigration(c:Context)=read(c)?.optBoolean("migrationUsed")!=true

    fun freshTrigger(owners:List<JSONObject>,date:String,controller:String,now:Long):Pair<String,Long>? =
        owners.asSequence().mapNotNull{row->
            val ad=ResumeQuota.anchor(row)?:return@mapNotNull null
            val witness=ad.optJSONObject(BoundChallengeDisplayError.FIELD)?:return@mapNotNull null
            val observed=witness.optLong("observedAt")
            val dispatch=ad.optLong("dispatchCompletedAt")
            if(row.optString("date")!=date||ad.optJSONObject("officialBinding")?.optString("controllerRun")!=controller||
                dispatch<=0||observed !in dispatch..now||now-observed>60_000L||
                !BoundChallengeDisplayError.pending(row)||!noInputInFlight(row,controller))return@mapNotNull null
            (date+"|"+row.getString("key")+"|"+ResumeQuota.attemptOf(ad)) to dispatch
        }.take(2).toList().singleOrNull()
    private fun historicalLegacy(old:JSONObject?,date:String):JSONObject? {
        if(old?.optBoolean("migrationUsed")!=true||old.has(HISTORICAL))return null
        return old.optJSONObject("pending")?.takeIf{it.optBoolean("edge")&&it.optBoolean("sent")&&
            it.optInt("sessionSchema")==0&&it.has("origin")&&it.isNull("origin")&&it.optString("token").isNotBlank()&&
            it.optString("day")==date&&it.optLong("started")>0&&
            !it.has("matchedOriginal")&&!it.has("adapterOwner")&&!it.has("adapterMax")&&!it.has("terminalWitness")}
    }
    /** A retained audit record is not evidence of any card or reward. Only the explicit UI uses this. */
    fun offeredLegacyHandoff(c:Context,date:String):Ticket?=try{
        historicalLegacy(read(c),date)?.let(::ticket)?.takeIf{priorRunReallyFinished(RoutineStore.history(c),it)}
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
      catch(_:RuntimeException){null}

    internal fun priorRunReallyFinished(history:org.json.JSONArray,t:Ticket):Boolean {
        val exact=(0 until history.length()).mapNotNull{history.optJSONObject(it)}.filter{r->
            r.optString("date")==t.day&&UnifiedSweepFacts.id(r.optString("runId"),"RT")&&
                r.optLong("startedAt") in 1..t.started&&r.optLong("finishedAt")>t.started
        }
        val row=exact.singleOrNull()?:return false
        return row.optString("state")=="BLOCKED"&&
            (row.optString("detail")==HOLD||row.optJSONObject("steps")?.let{steps->
                steps.keys().asSequence().any{steps.optJSONObject(it)?.optString("detail")==HOLD}
            }==true)
    }

    fun legacyHandoffTicket(old:Ticket,started:Long)=Ticket(java.util.UUID.randomUUID().toString(),old.day,started,USER+old.token)
    internal fun legacyHandoffState(old:JSONObject?,expected:Ticket,new:Ticket):JSONObject? {
        val current=historicalLegacy(old,expected.day)?:return null
        if(ticket(current)!=expected||new.day!=expected.day||new.started<=expected.started||new.token.isBlank()||
            new.origin!=USER+expected.token)return null
        val next=JSONObject(old.toString())
        next.put(HISTORICAL,JSONObject(current.toString()))
        next.put("pending",JSONObject().put("token",new.token).put("day",new.day).put("started",new.started)
            .put("origin",new.origin).put("sent",false).put("sessionSchema",CURRENT_SCHEMA))
        return next
    }
    fun claimLegacyHandoff(c:Context,expected:Ticket,new:Ticket,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->if(live())legacyHandoffState(old,expected,new) else null}!=null
    /** No historical quota or missing PID is considered an in-flight input. Actual unacknowledged EDGE remains
     * safety state. A legacy accepted continuation is historical only with a real terminal worker/old outcome,
     * never from mere time, restart or popup window change. This classifier does not mutate either journal. */
    internal fun activeLegacyInput(c:Context):Boolean { return try {
        val p=pending(c)?:return false
        if(!p.optBoolean("edge"))return false
        if(!p.optBoolean("sent"))return true
        val t=ticket(p)
        if(p.has("terminalWitness"))return witness(p,t)==null
        if(historicalLegacy(read(c),t.day)!=null&&priorRunReallyFinished(RoutineStore.history(c),t))return false
        val m=matched(p,t)
        if(m!=null&&canReconcileProtectedTail(c,t,m)){
            val row=legacyRowForAudit(c,t.day,m.key)
            val tail=row?.let{protectedLateTail(t,m,it)}
            if(tail!=null&&protectedTailControllerFinished(RoutineStore.history(c),t,tail))return false
        }
        true
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:RuntimeException){true} }
    private fun legacyRowForAudit(c:Context,day:String,key:String)=ReliableLedger.challengesForDisplay(c,day).let{rows->
        (0 until rows.length()).mapNotNull{rows.optJSONObject(it)}.singleOrNull{it.optString("key")==key}
    }
    /** Positive immutable stopped controller evidence, not an official credit or a global wait entitlement. */
    internal fun historicalTail(c:Context,day:String,row:JSONObject):Boolean=try{
        val p=pending(c)
        if(p==null||!p.optBoolean("sent")||p.optString("day")!=day)false else{
            val t=ticket(p)
            val match=matched(p,t)
            match!=null&&row.optString("key")==match.key&&canReconcileProtectedTail(c,t,match)&&
                protectedLateTail(t,match,row)?.let{protectedTailControllerFinished(RoutineStore.history(c),t,it)}==true
        }
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:RuntimeException){false}
    internal fun historicalAudit(c:Context):List<CurrentOfficialResume.Audit> = try{
        val state=read(c)
        val rows=listOfNotNull(state?.optJSONObject("pending"),state?.optJSONObject(HISTORICAL))
        rows.map{p->
            val t=ticket(p)
            val m=matched(p,t)
            val row=m?.let{legacyRowForAudit(c,t.day,it.key)}
            val id=if(m==null)null else row?.let{protectedLateTail(t,m,it)}?.panel?:m
            CurrentOfficialResume.Audit(t.day,row?.optString("title")?.takeIf{it.isNotBlank()},
                row?.optInt("meters")?.takeIf{it>0},id?.mission,id?.participant,
                id?.let{"${it.run}|${it.index}|${it.started}"},p.optString("matchedOutcome").ifBlank{"unattributed_legacy"})
        }
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:RuntimeException){emptyList()}
    /** A schema-valid actual edge is not an optional history field. Cold restart or missing M/P alone
     * cannot establish independence from a potentially retained native prompt. Malformed/expired metadata is audit only. */
    internal fun mayStillOwnVisiblePrompt(c:Context,day:String):Boolean=try{
        val p=pending(c)
        val ticket=p?.let(::ticket)
        p!=null&&ticket!=null&&ticket.token.isNotBlank()&&ticket.started>0L&&
            p.optInt("sessionSchema")==CURRENT_SCHEMA&&runCatching{java.time.LocalDate.parse(ticket.day)}.getOrNull()!=null&&p.optBoolean("edge")&&
            activeLegacyInput(c)
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
    catch(_:RuntimeException){false}

    /** Historical bytes alone cannot establish that today's exact current panel is an old physical edge. */
    internal fun sameProvenCurrentLegacyInput(c:Context,current:CurrentOfficialResume.Card?):Boolean=try{
        val p=pending(c)
        if(p==null||current?.mission==null||current.participant==null||!p.optBoolean("edge"))false else{
            val t=ticket(p)
            val fromMatch=matched(p,t)
            val fromAdapter=adapterOwner(p)
            activeLegacyInput(c)&&t.day==current.day&&
                (fromMatch?.let{it.mission==current.mission&&it.participant==current.participant}==true||
                    fromAdapter?.let{it.mission==current.mission&&it.participant==current.participant}==true)
        }
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
    catch(_:RuntimeException){false}

    /** A positively identified current native effect can be independent of a different proved legacy target,
     * but lack of an identity or a clock change alone never clears an actual unknown edge. */
    internal fun disjointKnownLegacyInput(c:Context,current:CurrentOfficialResume.Card):Boolean=try{
        if(current.mission==null||current.participant==null)false else {
            val p=pending(c)
            val t=p?.let(::ticket)
            val snap=if(p!=null&&t!=null)matched(p,t) else null
            val fromMatch=snap?.mission?.let{m->snap.participant?.let{m to it}}
            val fromAdapter=p?.let(::adapterOwner)?.takeIf{it.day==t?.day&&it.mission>0&&it.participant>0}
                ?.let{it.mission to it.participant}
            val owners=listOfNotNull(fromMatch,fromAdapter).distinct()
            owners.singleOrNull()?.let{it.first!=current.mission||it.second!=current.participant}==true
        }
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
    catch(_:RuntimeException){false}

    /** Only an opaque fingerprint crosses into the new event witness. The v1 row itself is unchanged. */
    internal fun pendingEdgeFingerprint(c:Context):String? = pending(c)?.takeIf{
        it.optBoolean("edge")&&it.optString("token").isNotBlank()
    }?.let{java.security.MessageDigest.getInstance("SHA-256").digest(it.toString().toByteArray(Charsets.UTF_8))
        .joinToString(""){b->(b.toInt() and 255).toString(16).padStart(2,'0')}}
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
            .put("origin",t.origin?:JSONObject.NULL).put("sent",false).put("sessionSchema",CURRENT_SCHEMA))
        return next
    }
    private const val ADAPTER="verified_caller:"
    fun adapterTicket(day:String,entry:String,started:Long)=Ticket(java.util.UUID.randomUUID().toString(),day,started,ADAPTER+entry)
    internal fun adapterState(old:JSONObject?,t:Ticket,max:MaxBoostBinding?=null):JSONObject? {
        if(old?.has("pending")==true||t.token.isBlank()||t.started<=0||t.origin?.startsWith(ADAPTER)!=true)return null
        val maxLane=t.origin==ADAPTER+"MAX_FINAL"
        if(maxLane!=(max!=null)||max!=null&&max.date!=t.day)return null
        val p=JSONObject().put("token",t.token).put("day",t.day).put("started",t.started).put("origin",t.origin).put("sent",false).put("sessionSchema",CURRENT_SCHEMA)
        if(max!=null)p.put("adapterMax",MaxBoostCompletionStore.json(max))
        return (old?.let{JSONObject(it.toString())}?:JSONObject()).put("pending",p)
    }
    fun claimAdapter(c:Context,t:Ticket,max:MaxBoostBinding?,live:()->Boolean)=
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->if(live())adapterState(old,t,max) else null}!=null

    fun claim(c:Context,t:Ticket,freshAt:Long?,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->if(live())next(old,t,freshAt) else null}!=null
    internal fun edgeState(old:JSONObject?,t:Ticket):JSONObject? {
        val p=old?.optJSONObject("pending")?:return null
        if(p.optString("token")!=t.token||p.optString("day")!=t.day||p.optBoolean("edge"))return null
        val next=JSONObject(old.toString())
        next.getJSONObject("pending").put("edge",true)
        if(t.origin==null)next.put("migrationUsed",true)
        else if(!t.origin.startsWith(ADAPTER))
            (next.optJSONObject("origins")?:JSONObject().also{next.put("origins",it)}).put(t.origin,true)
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
            if(t.origin?.startsWith(USER)==true){
                // Positive local proof of no input restores the previous checkpoint, not a new attempt.
                it.optJSONObject(HISTORICAL)?.let{original->
                    if(t.origin==USER+original.optString("token")){
                        it.put("pending",JSONObject(original.toString()));it.remove(HISTORICAL)
                    }
                }
            }
            // Only the owning synchronous callback can know no native call was made after the edge.
            if(p.optBoolean("edge")&&localCallbackRefused){
                if(t.origin==null)it.remove("migrationUsed") else if(!t.origin.startsWith(ADAPTER))it.optJSONObject("origins")?.remove(t.origin)
            }
        }
    }
    fun notSent(c:Context,t:Ticket,localCallbackRefused:Boolean=false):Boolean =
        ReliableLedger.mutate(c,AREA,SCOPE,ID){old->releasePrepared(old,t,localCallbackRefused)}!=null
    fun sent(c:Context,t:Ticket):Boolean=change(c,t){p->if(p.optBoolean("edge"))p.put("sent",true)}
    fun witnessedUnmatchedTerminal(c:Context,t:Ticket,proof:Witness):Boolean =
        proof.valid(t)&&change(c,t){p->
            if(p.optBoolean("edge")&&p.optBoolean("sent")&&!p.has("terminalWitness")&&!p.has("matchedOriginal"))p.put("terminalWitness",proof.json())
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
            !p.optBoolean("sent")||closedAt<t.started||terminal==Terminal.NO_CREDIT&&(p.has("matchedOriginal")||p.has("adapterOwner")||p.has("adapterMax")||witness(p,t)==null))return null
        return JSONObject(old.toString()).also{
            it.remove("pending")
            if(p.has("adapterOwner"))it.put("lastAdapterOwner",p.getJSONObject("adapterOwner"))
            if(p.has("adapterMax"))it.put("lastAdapterMax",p.getJSONObject("adapterMax"))
            if(p.has("matchedOriginal"))it.put("lastMatched",JSONObject().put("day",t.day)
                .put("original",p.getJSONObject("matchedOriginal")).put("observation",p.optString("matchedOutcome")))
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
    suspend fun retainsHold(svc:AutoAccessibilityService,run:String,date:String,
        onLateProgress:(LateProgress)->Unit={}):Boolean = try{
        reconcileHold(svc,run,date,onLateProgress)
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:RuntimeException){true}
    private suspend fun reconcileHold(svc:AutoAccessibilityService,run:String,date:String,onLateProgress:(LateProgress)->Unit):Boolean {
        val p=pending(svc)?:return false
        val t=ticket(p)
        if(!p.optBoolean("edge")&&!p.optBoolean("sent")){
            val definitelyNoInput=notSent(svc,t)
            return !definitelyNoInput||hasPending(svc)
        }
        // A new date is not evidence. A positively witnessed prior terminal can be retired without touching that day's row.
        if(!p.optBoolean("sent"))return true
        val original=matched(p,t)
        val adapter=adapterOwner(p)
        val max=p.optJSONObject("adapterMax")?.let(MaxBoostCompletionStore::decode)
        if(original==null&&adapter==null&&max==null&&(p.has("matchedOriginal")||p.has("adapterOwner")||p.has("adapterMax")||witness(p,t)==null))return true
        if((original!=null||adapter!=null||max!=null)&&t.day!=date)return true
        val owner=CheckinRuntime.ownership.owner()?:return true
        fun live()=AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==run&&
            AutoAccessibilityService.activeRoutineDay()==date&&TokyoDate.of()==date&&!AutoAccessibilityService.stopRequested&&
            owner.app=="ANA"&&owner.run==run&&CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
            NativeDailyLaunchRecovery.awakeUnlocked(svc)&&AccountSafetyStore.pending(svc)==null
        if(!live())return true
        if(adapter!=null){
            if(!adapterRouted(t,adapter,original,ChallengeStore.find(svc,date,adapter.key)){
                MaxBoostCompletionStore.routedExactly(svc,it)})return true
        }else if(original!=null){
            val row=ChallengeStore.find(svc,date,original.key)
            if(!original.reachedExactEnd(t,row){MaxBoostCompletionStore.routedExactly(svc,it)}){
                val controller=ChallengeTaskController(svc)
                if(canReconcileProtectedTail(svc,t,original)&&row!=null&&protectedLateTail(t,original,row)!=null){
                    if(!controller.reconcileProtectedLateTail(run,t,original,::live,onLateProgress)||
                        !original.reachedExactEnd(t,ChallengeStore.find(svc,date,original.key)){
                            MaxBoostCompletionStore.routedExactly(svc,it)
                        })return true
                    // Exact ROUTED is one prerequisite, not a retiring action; use the same live neutral fence below.
                }else{
                    controller.observeMatchedEpisode(run,t,original,::live)
                    return true
                }
            }
        }
        if(max!=null){
            val current=ChallengeStore.find(svc,date,max.key)?.let{MaxBoostCompletionStore.fromRow(it,date)}
            if(current!=max||!MaxBoostCompletionStore.routedExactly(svc,max))return true
        }
        val stableGeneration=DetailEvents.generation()
        val stableActivity=AutoAccessibilityService.foregroundActivity
        fun stable()=live()&&DetailEvents.generation()==stableGeneration&&AutoAccessibilityService.foregroundActivity==stableActivity
        val first=neutral(svc,date)?:return true
        if(!stable())return true
        kotlinx.coroutines.delay(350)
        if(!stable()||neutral(svc,date)!=first||!stable())return true
        // No read-only SQLite session inside the exclusive write transaction.
        val terminal=if(original==null&&adapter==null&&max==null)Terminal.NO_CREDIT else Terminal.EXACT_ROUTED
        return !finish(svc,t,terminal){stable()&&GridOriginalFront.clear(svc,first)}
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
