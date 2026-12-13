package com.anapocket.auto

import org.json.JSONObject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** The ordinary path's production coordinator. The durable send fence is entered only by the exact native
 * emit callback, after Android node/owner checks. "Not accepted" after that point is not a retry signal. */
internal object OrdinaryCardOpen {
    const val INTENT = "OPEN_INTENT"
    const val IN_FLIGHT = "OPEN_IN_FLIGHT"
    const val NO_INPUT = "NO_INPUT"
    const val OPENED = "OPENED"

    fun mayStart(stage:String?,exactNoInputAck:Boolean=false,reconsidered:Boolean=false)=
        stage==null||stage==INTENT||stage==NO_INPUT&&exactNoInputAck&&!reconsidered

    data class Card(val day:String,val category:Cat,val title:String,val meters:Int)
    fun episodeKey(card:Card):String = "ordinary-"+java.util.UUID.nameUUIDFromBytes(
        listOf(card.day,card.category.name,card.meters.toString(),Dist.normalize(card.title).trim())
            .joinToString("|").toByteArray(Charsets.UTF_8))
    fun matches(expected:Card,observed:Card):Boolean = expected.day==observed.day&&
        expected.category==observed.category&&expected.meters==observed.meters&&Cards.sameListTitle(expected.title,observed.title)

    /** Assess only expected daily title instances. Unknown adjacent cards do not invalidate this exact card. */
    fun <N:Any> uniqueTodayTarget(expected:Card,nodes:List<N>,label:(N)->String,period:(N)->String?):N? {
        val matching=nodes.distinct().filter{node->
            val seen=Cards.fromTodayTitle(label(node))?:return@filter false
            matches(expected,Card(expected.day,seen.cat,seen.title,seen.meters?:return@filter false))
        }.map{it to period(it)}
        if(matching.any{!DailyCardDeadline.readable(it.second)})return null
        return matching.singleOrNull{DailyCardDeadline.matches(it.second,expected.day)}?.first
    }

    fun detailCard(day:String,title:String,date:String,labels:List<String>):Card? {
        val parsed=Cards.fromTodayTitle(title)?:return null
        if(!ReserveDay.detailDate(date,labels,day,null))return null
        return Card(day,parsed.cat,parsed.title,parsed.meters?:return null)
    }


    data class Edge(val window:Int,val generation:Long,val foreignSerial:Long,val risk:Long,val sequence:Long,val atUptime:Long,val session:String) {
        /** Verified absent on the exact list immediately before emit. A new frame must show a fresh native
         * sheet in this focused session; a repaint or a foreign foreground is never positive proof on its own. */
        fun permits(focusedWindow:Int,activity:String,generation:Long,foreign:Long,risk:Long,event:ForegroundActivityEvent?,now:Long,currentSession:String)=
            currentSession==session&&generation>this.generation&&foreign==foreignSerial&&risk==this.risk&&
                now-atUptime in 0..12_000L&&MaxBoostDialogPolicy.nativeHost(activity)&&!AdSdkWindows.contains(activity)&&
                (focusedWindow==window||NativeOverlayTransition.followsOwnedOpen(sequence,atUptime,event,focusedWindow,now,12_000L))
    }

    // Local no-input stop: keep the navigation/restart fence without inventing a resume episode.
    private const val LIST_STOP="today_card_not_sent_list_unverified"
    private const val DETAIL_STOP="today_card_detail_list_unverified"
    fun listStop()=RoutineStepResult("BLOCKED",LIST_STOP,false,LIST_STOP)
    fun detailStop()=RoutineStepResult("BLOCKED",DETAIL_STOP,false,DETAIL_STOP)
    fun stoppedAtList(step:RoutineStepResult?)=step?.state=="BLOCKED"&&
        (step.blockedReason==LIST_STOP||step.blockedReason==DETAIL_STOP)

    enum class PanelBlock {
        PANEL_CHANGED, IDENTITY_MISSING, ALREADY_JOINED, JOIN_PENDING, SLOT_UNAVAILABLE,
        CONTROL_MISSING, REJOIN_CHANGED, MISSION_CHANGED, JOIN_GUARD, REWARD_MISSING, BOOST_TABLE_MISSING
    }

    /** The pending-slot check and reservation must refer to the same unjoined official mission. */
    fun sameJoinOffer(expected:Long?,observed:OfficialChallengeIdentity?)=
        expected!=null&&expected>0&&observed?.missionId==expected&&observed.participationId==null

    /** A detail open is an actual card input even when Join never ran. Hold its key in this sweep.
     * Only an independently verified current menu may admit another candidate. */
    fun afterDeferred(result:Result,verifiedList:Boolean,ordinary:Boolean,stop:(RoutineStepResult)->Unit):CardStep {
        if(!verifiedList)stop(when{
            !ordinary->NativeResumeEpisode.hold()
            result.provesNoCardInput()->listStop()
            else->detailStop()
        })
        return todayCardOpenStep(result,verifiedList)
    }

    enum class Return { SAME_LIST, INDEPENDENT, HOLD }

    /** No retry of an input. Only an unsent open or a confirmed close of an unjoined detail
     * can leave the old plan without a matching list. A neutral page never validates that plan. */
    suspend fun recoverLocal(result:Result,block:PanelBlock?,closeAccepted:Boolean,
        live:()->Boolean,readList:suspend()->Boolean,neutral:suspend()->Boolean,
        pause:suspend()->Unit={delay(350L)}):Return {
        if(!result.provesNoCardInput()&&!(result==Result.BOUND&&closeAccepted&&
                block in setOf(PanelBlock.IDENTITY_MISSING,PanelBlock.ALREADY_JOINED,PanelBlock.SLOT_UNAVAILABLE)))
            return Return.HOLD
        return try{
            withTimeoutOrNull(4_000L){
                if(!live())return@withTimeoutOrNull Return.HOLD
                pause()
                if(!live())return@withTimeoutOrNull Return.HOLD
                when{
                    readList()->if(live())Return.SAME_LIST else Return.HOLD
                    live()&&neutral()&&live()->Return.INDEPENDENT
                    else->Return.HOLD
                }
            }?:Return.HOLD
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
         catch(_:RuntimeException){Return.HOLD}
    }

    // Keep the day's retryable result. PARTIALLY_COMPLETED would retire its retry ticket.
    private const val ISOLATED="today_menu_incomplete_neutral_exit"
    fun isolatedMenu(detail:String)=RoutineStepResult("BLOCKED",detail,true,ISOLATED)
    fun isolated(step:RoutineStepResult?)=step?.state=="BLOCKED"&&step.continueRun&&step.blockedReason==ISOLATED
    suspend fun validateExit(step:RoutineStepResult,current:()->Boolean,neutral:suspend()->Boolean):RoutineStepResult {
        if(!isolated(step))return step
        val safe=try{current()&&neutral()&&current()}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:RuntimeException){false}
        return if(safe)step else detailStop()
    }

    /** One ordinary open, including the seek. Only a first focus rejection can request a second read. */
    class InitialFocus(private val timeoutMs:Long=20_000L,
        private val now:()->Long={System.nanoTime()/1_000_000L}) {
        private var started=0L
        private var resampling=false
        private var listWindow:Int?=null
        private var listLive:()->Boolean={false}
        private var entered=false
        private var refusedAtEdge=false
        private var permitted:()->Boolean={true}

        suspend fun <B> open(block:suspend (InitialFocus)->Outcome<B>):Outcome<B> {
            started=now()
            val result=withTimeoutOrNull(timeoutMs){block(this@InitialFocus)}
            // The original timeout remains uncertain unless this attempt took the read-only detour.
            if(resampling&&!entered&&(result==null||refusedAtEdge))
                return Outcome(Result.REFUSED_BEFORE_INPUT)
            return result?:Outcome(Result.DISPATCH_RESULT_UNKNOWN)
        }

        suspend fun <N:Any> initial(stillCurrent:()->Boolean,refresh:()->Unit,window:Int=-1,
            read:((FocusedOwnedWindow.Failure?)->Unit)->N?):N? {
            var overlap=false
            val exact=read{overlap=it==FocusedOwnedWindow.Failure.SYSTEM_OVERLAP}
            if(exact!=null||!overlap||resampling||entered)return exact
            resampling=true
            val context=currentCoroutineContext()
            permitted={stillCurrent()&&now()-started in 0 until timeoutMs&&context.isActive}
            if(!permitted())return null
            delay(350L)
            context.ensureActive()
            if(!permitted())return null
            refresh()
            var blockedAgain=false
            val fresh=read{blockedAgain=it==FocusedOwnedWindow.Failure.SYSTEM_OVERLAP}
            if(fresh==null&&blockedAgain&&window>=0&&permitted()){
                listWindow=window
                listLive={stillCurrent()&&now()-started in 0 until timeoutMs}
            }
            return fresh?.takeIf{permitted()}
        }

        // Only the list may settle here. Never retain a node or call the failed open again.
        suspend fun verifyList(result:Result,live:()->Boolean,focused:()->Int?,
                               stable:suspend (()->Boolean)->Int?):Boolean {
            val window=listWindow?:return false
            listWindow=null
            if(entered||!result.provesNoCardInput())return false
            fun current()=live()&&listLive()
            fun clear()=current()&&focused()==window
            return withTimeoutOrNull(6500L){
                if(!current())return@withTimeoutOrNull false
                delay(350L)
                clear()&&stable(::clear)==window&&clear()
            }==true
        }

        fun awaitingList()=listWindow!=null

        fun emit(send:()->Boolean):Boolean {
            if(!permitted()){refusedAtEdge=true;return false}
            entered=true
            return send()
        }
    }

    class Accepted<P:Any> internal constructor(val edge:P)
    enum class Result {
        REFUSED_BEFORE_INPUT, FENCED_NO_INPUT, DISPATCHED_UNVERIFIED, DISPATCH_RESULT_UNKNOWN, BOUND;
        fun provesNoCardInput()=this==REFUSED_BEFORE_INPUT||this==FENCED_NO_INPUT
    }
    data class Outcome<B>(val result:Result,val binding:B?=null)

    suspend fun <T:Any,P:Any,B:Any> execute(intend:()->T?, reserve:(T)->Boolean,beforeEmit:(T)->P?,
        recordNoInput:(T)->Unit={},
        send:(T, (()->Boolean,()->Boolean)->Boolean)->Boolean,
        observeAndBind:suspend (T,Accepted<P>)->B?):Outcome<B> {
        val ticket=intend()?:return Outcome(Result.REFUSED_BEFORE_INPUT)
        var held=false
        var entered=false
        var returnedNormally=false
        var accepted:Accepted<P>?=null
        val sent=try {
            send(ticket){stillExact,emit->
                if(held||!stillExact()||!reserve(ticket))false else {
                    held=true
                    // Capture is at the real emit boundary, not at initial list discovery or on eventual Android response.
                    val edge=if(stillExact())beforeEmit(ticket) else null
                    if(edge==null)false else {
                        entered=true
                        emit().also{if(it)accepted=Accepted(edge)}
                    }
                }
            }.also{returnedNormally=true}
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
          catch(e:RuntimeException){if(!entered&&!held)throw e;false}
        if(!held)return Outcome(Result.REFUSED_BEFORE_INPUT)
        if(!entered){
            if(returnedNormally)recordNoInput(ticket)
            return Outcome(Result.FENCED_NO_INPUT)
        }
        val receipt=accepted?.takeIf{sent}?:return Outcome(Result.DISPATCH_RESULT_UNKNOWN)
        val bound=observeAndBind(ticket,receipt)
        return if(bound!=null)Outcome(Result.BOUND,bound) else Outcome(Result.DISPATCHED_UNVERIFIED)
    }


    /** Opening a verified item only reveals its detail. Auditing is a best-effort sink, never a native input permit. */
    suspend fun <T:Any,P:Any,B:Any> observe(owner:()->T?,ownsExactUi:(T)->Boolean,beforeEmit:(T)->P?,
        send:(T, (()->Boolean,()->Boolean)->Boolean)->Boolean,observeAndBind:suspend (T,Accepted<P>)->B?,
        audit:(Result)->Unit):Outcome<B> =
        execute(intend=owner,reserve=ownsExactUi,beforeEmit=beforeEmit,send=send,observeAndBind=observeAndBind).also{
            try{audit(it.result)}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:RuntimeException){Unit}
        }

    // The observed OPENED facts are immutable. A verified later Join on this nonce can enrich only its own
    // continuation facts; old receipts are never used as substitutes for this row or altered by opening it.
    private const val CONFIRMED="ordinaryConfirmedJoin"
    fun immutableOpened(row:JSONObject):String=JSONObject(row.toString()).apply{remove(CONFIRMED)}.toString()
    fun addConfirmedJoin(row:JSONObject,nonce:String,actual:JSONObject,attempt:String):JSONObject?{
        if(row.optString("state")!=OPENED||row.optString("nonce")!=nonce||row.has(CONFIRMED))return null
        return row.put(CONFIRMED,JSONObject().put("nonce",nonce).put("actual",actual).put("attempt",attempt))
    }
    fun observedOpenFacts(row:JSONObject):JSONObject? {
        val nonce=row.optString("nonce")
        return row.optJSONObject(CONFIRMED)?.takeIf{nonce.isNotBlank()&&it.optString("nonce")==nonce}
            ?.optJSONObject("actual")?:row.optJSONObject("actual")
    }


    /** Existing original first-Join exception: verified complete participation absence, actual SDK departure,
     * exact prior binding and fresh official candidate. This is not a generic timeout retry. */
    data class Rejoin internal constructor(val day:String,val key:String,val card:Card,val mission:Long,
        val controller:String,val worker:String,val attempt:String,private val exact:String) {
        fun matchesSaved(row:JSONObject?)=row?.toString()==exact
        fun current(identity:OfficialChallengeIdentity)=identity.missionId==mission&&identity.participationId==null
        fun prepareForJoin(run:String,now:Long,current:JSONObject?,inputApproved:Boolean):JSONObject? =
            if(!inputApproved||!matchesSaved(current))null else InitialRejoinPolicy.prepare(JSONObject(exact),run,now)
    }

    fun verifiedRejoin(row:JSONObject,day:String,card:ChallengeCard):Rejoin? {
        val meters=card.meters?:return null
        val c=Card(day,card.cat,card.title,meters)
        if(row.optString("key")!=card.key||row.optString("cat")!=card.cat.name||row.optInt("meters")!=meters||
            !Cards.sameListTitle(row.optString("title"),card.title)||!InitialRejoinPolicy.mayRejoin(row,day,true))return null
        val first=row.optJSONArray("ads")?.optJSONObject(0)?.takeIf{OfficialChallengeBinding.valid(row,it)}?:return null
        val bound=first.getJSONObject("officialBinding")
        return Rejoin(day,card.key,c,bound.getLong("missionId"),bound.getString("controllerRun"),first.getString("runId"),
            ResumeQuota.attemptOf(first),row.toString())
    }

    /** Only this same original OPENED nonce may be archived during a confirmed single rejoin. */
    fun mayRetireForExactRejoin(old:JSONObject?,proof:Rejoin):Boolean {
        if(old==null||old.optString("state")!=OPENED||old.optString("nonce").isBlank()||old.has("priorOrdinaryOpen")||
            old.has("ordinaryConfirmedJoin")||old.optString("authorizedRejoinFrom").isNotBlank()||old.optString("sourceDay")!=proof.day||old.optString("targetDay")!=proof.day||
            old.optString("controller")!=proof.controller||old.optString("worker")!=proof.worker)return false
        val card=old.optJSONObject("actual")?:return false
        return card.optString("category")==proof.card.category.name&&card.optInt("meters")==proof.card.meters&&
            Cards.sameListTitle(card.optString("title"),proof.card.title)&&card.optLong("mission")==proof.mission&&
            card.optLong("participant",0)==0L
    }


    /** Shared seam for actual reservations and the existing one-shot physical gesture. The last proof and CAS
     * run within the native owned dispatch lock. A failed final proof can restore only our exact own pre-input write. */
    fun emitThenPublish(emit:()->Boolean,publish:()->Unit):Boolean=try{emit()}finally{publish()}

    /** In-memory fact about a real Join edge in this live service, not a card diary.
     * A false/throw from Android has still entered. A real scope mismatch or refusal enters nothing. */
    class JoinEdges {
        private var liveDay:String?=null
        private var liveSession:String?=null
        private val entered=mutableSetOf<Long>()
        @Synchronized fun seen(session:String,day:String,mission:Long):Boolean =
            liveSession==session&&liveDay==day&&mission in entered
        @Synchronized fun enter(session:String,day:String,mission:Long):Boolean {
            if(session.isBlank()||day.isBlank()||mission<=0L)return false
            if(liveSession!=session||liveDay!=day){liveSession=session;liveDay=day;entered.clear()}
            return entered.add(mission)
        }
        @Synchronized fun settle(session:String,day:String,mission:Long) {
            if(liveSession==session&&liveDay==day)entered.remove(mission)
        }
    }
    fun initialJoinSlot(canonical:String,mission:Long,exists:(String)->Boolean):String? {
        if(mission<=0)return null
        if(!exists(canonical))return canonical
        val alias=canonical+"|CURRENT_OFFICIAL_MISSION:"+mission
        if(!exists(alias))return alias
        return activeMissionSlot(mission).takeUnless(exists)
    }
    fun activeMissionSlot(mission:Long)="TODAY_LIVE_MISSION:"+mission
    /** A persisted actual Android edge is unlike an older title row or a mere reservation. */
    fun unresolvedPhysicalJoin(row:JSONObject?,date:String,mission:Long):Boolean {
        if(row==null||row.optString("date")!=date||mission<=0L)return false
        val initial=row.optJSONArray("ads")?.optJSONObject(0)?:return false
        return initial.optBoolean("initialJoin")&&!initial.optBoolean("confirmed")&&
            initial.optString("ordinaryPhysicalJoinEdge").isNotBlank()&&
            initial.optJSONObject("officialBinding")?.optLong("missionId")==mission&&OfficialChallengeBinding.valid(row,initial)
    }
    val currentJoinEdges=JoinEdges()
    private const val LIVE_EFFECT="current_today_join_effect_v1"
    fun durableJoinPending(c:android.content.Context,day:String,mission:Long):Boolean =
        ReliableLedger.readForDisplay(c,LIVE_EFFECT,day,"TODAY:"+mission)?.let(::JSONObject)?.optString("phase")=="EDGE"
    fun armJoinEffect(c:android.content.Context,day:String,mission:Long,nonce:String,live:()->Boolean):Boolean {
        if(mission<=0L||nonce.isBlank())return false
        return ReliableLedger.mutate(c,LIVE_EFFECT,day,"TODAY:"+mission){row->
            if(!live()||row?.optString("phase")=="EDGE")null else JSONObject().put("phase","EDGE").put("nonce",nonce)
        }!=null
    }
    fun finishJoinEffect(c:android.content.Context,day:String,mission:Long,nonce:String,confirmed:Boolean) {
        if(mission<=0L||nonce.isBlank())return
        ReliableLedger.mutate(c,LIVE_EFFECT,day,"TODAY:"+mission){row->
            row?.takeIf{it.optString("phase")=="EDGE"&&it.optString("nonce")==nonce}
                ?.put("phase",if(confirmed)"CONFIRMED" else "NO_INPUT")
        }
    }

    class JoinBasisGate<B:Any>(private val basis:B,private val refresh:()->B?) {
        fun matches()=refresh()==basis
        fun atEdge(allowed:()->Boolean,prepare:()->Boolean,cancel:()->Unit,emit:()->Boolean):Boolean {
            if(!allowed()||!matches()||!prepare())return false
            if(!allowed()||!matches()){cancel();return false}
            return emit()
        }
    }

    /** Used just before the initial watch, including its ledger reservation. No binding means no Join. */
    suspend fun <B:Any> join(binding:B?,stillBound:(B)->Boolean,watch:suspend (B)->Boolean):Boolean =
        binding?.takeIf(stillBound)?.let{watch(it)}==true
}
