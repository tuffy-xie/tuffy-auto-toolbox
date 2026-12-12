package com.anapocket.auto

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** Authority for one live ANA continuation. No older challenge/watch row is an authorization or a result. */
internal object CurrentOfficialResume {
    const val HOLD="current_official_resume_result_unverified"
    enum class Rail { TODAY, TOMORROW }
    enum class Phase { PREPARED, EDGE, SENT, INPUT_UNCERTAIN, ROUTED }
    enum class Outcome { NOT_SENT, HELD, ROUTED }
    /** Escape an older receipt-specific continuation without reporting that older attempt as completed. */
    class RoutedCurrentWork:IllegalStateException("official_current_routed_legacy_result_unchanged")
    data class Scope(val day:String,val target:String,val owner:String,val rail:Rail,val permitted:Boolean,
        val limits:Map<Cat,Int>?=null) {
        fun allowedCard(cat:Cat,meters:Int)=meters>0&&(rail!=Rail.TOMORROW||!cat.longDistance)&&
            (limits==null||limits[cat]?.let{meters<=it}==true)
        fun allowsCurrentCard(card:Card,latest:AppSettings)=card.validFor(this)&&
            latest.catOn(card.cat)&&card.meters<=latest.kmOf(card.cat)*1000
        fun permitsInitialNative(generalToday:Boolean,verifiedCurrentCard:Card?)=valid()&&
            (rail==Rail.TODAY&&generalToday||verifiedCurrentCard?.validFor(this)==true)
        fun queueKey():String=rail.name+"|"+day+"|"+target+"|"+
            limits.orEmpty().entries.sortedBy{it.key.name}.joinToString(","){it.key.name+":"+it.value}
        fun valid():Boolean{
            if(!permitted||owner.isBlank())return false
            val source=runCatching{LocalDate.parse(day)}.getOrNull()?:return false
            return target==(if(rail==Rail.TODAY)source else source.plusDays(1)).toString()
        }
    }
    /** This stamp is for the actual current input edge, not a way to declare a later modal unrelated. */
    data class Prompt(val window:Int,val activity:String,val generation:Long,val oneEnabledNativeControl:Boolean){
        fun valid()=window>=0&&activity.isNotBlank()&&generation>=0&&oneEnabledNativeControl
    }
    /** A previously dispatched physical watch in this current recovery, not an old audit/receipt. */
    data class OwnedWatchFrontier internal constructor(val source:String,val target:String,val owner:String,
        val category:Cat,val mission:Long,val participant:Long,val ordinal:Int,val attempt:String) {
        fun validFor(scope:Scope)=source==scope.day&&target==scope.target&&owner==scope.owner&&
            mission>0&&participant>0&&ordinal in 1..5&&attempt.isNotBlank()
        internal fun json()=JSONObject().put("day",target).put("category",category.name).put("mission",mission)
            .put("participant",participant).put("ordinal",ordinal).put("attempt",attempt)
    }
    data class Ticket(val token:String,val scope:Scope,val prompt:Prompt,val openedAt:Long,
        val actualCardBefore:Card?=null,val ownedWatchFrontier:OwnedWatchFrontier?=null){
        fun valid()=token.isNotBlank()&&scope.valid()&&prompt.valid()&&openedAt>0&&
            (actualCardBefore==null||actualCardBefore.validFor(scope))&&
            (ownedWatchFrontier==null||ownedWatchFrontier.validFor(scope))
    }
    /** Only a verified, causal transition out of an earlier accepted prompt can prove its UI is no longer in flight.
     * A newer window id, clock, task restart or inaccessible SDK is not that proof. */
    data class Departure(val earlierToken:String,val earlierWindow:Int,val nextWindow:Int,
        val nativeObserved:Boolean,val previousWatcherEnded:Boolean,val verifiedReopen:String?=null) {
        fun provesNewPrompt(old:JSONObject,next:Ticket)=earlierToken==old.optString("token")&&
            old.optString("phase")==Phase.SENT.name&&old.optBoolean("accepted")&&
            earlierWindow==old.optInt("window",-1)&&nextWindow==next.prompt.window&&earlierWindow>=0&&
            nextWindow>=0&&nativeObserved&&previousWatcherEnded&&next.scope.owner==old.optString("owner")&&
            next.scope.target==old.optString("targetDay")&&next.openedAt>old.optLong("openedAt")&&
            verifiedReopen?.let{
                val committed=old.optJSONObject("reopened")
                it.isNotBlank()&&committed!=null&&committed.optString("incident")==it&&
                    committed.optLong("normalReopenAt") in 1 until next.openedAt
            }==true
    }
    /** Optional official IDs strengthen attribution when present. They are not required to use a real current card
     * when its native title/day/distance/class and a causally linked session are independently verified. */
    data class Card(val day:String,val cat:Cat,val title:String,val meters:Int,val mission:Long?=null,val participant:Long?=null) {
        fun validFor(scope:Scope)=day==scope.target&&title.isNotBlank()&&scope.allowedCard(cat,meters)&&
            (mission==null||mission>0)&&(participant==null||participant>0)
        fun isSame(other:Card)=day==other.day&&cat==other.cat&&meters==other.meters&&Cards.sameListTitle(title,other.title)&&
            (mission==null||mission==other.mission)&&
            (participant==null||participant==other.participant)
        fun json()=JSONObject().put("day",day).put("cat",cat.name).put("title",title).put("meters",meters)
            .put("mission",mission?:JSONObject.NULL).put("participant",participant?:JSONObject.NULL)
    }
    data class Offer(val window:Int,val generation:Long,val card:Card,val count:Int,val points:Int,val steps:List<Int>,
        val allowsNext:Boolean,val max:Boolean,val sameLiveNativeEpisode:Boolean) {
        fun valid(scope:Scope)=window>=0&&generation>=0&&card.validFor(scope)&&sameLiveNativeEpisode&&
            count in 0..5&&points>0&&steps.size==5&&steps.all{it>0}&&(!max||count==5)
        /** Same official value and native window; content events alone may repaint it. The actual click must
         * still bind the latest generation and control immediately at its own edge. */
        fun sameScene(other:Offer)=copy(generation=other.generation)==other
        fun nextAllowed()=count in 0..4&&allowsNext&&!max
        fun follows(prior:Offer):Boolean=prior.nextAllowed()&&prior.card.isSame(card)&&steps==prior.steps&&
            count==prior.count+1&&points==prior.points+steps[prior.count]&&(!max||count==5)
    }
    data class ListReturn(val id:Int,val day:String,val cat:Cat,val position:String) {
        fun matches(scope:Scope,card:Card)=id>=0&&day==scope.target&&day==card.day&&cat==card.cat&&position.isNotBlank()
    }
    data class Audit(val day:String?,val title:String?,val meters:Int?,val mission:Long?,val participant:Long?,
        val oldAttempt:String?,val reason:String?) {
        fun differences(current:Card):List<String> = listOfNotNull(
            "day".takeIf{day!=null&&day!=current.day},
            "title".takeIf{title!=null&&!Cards.sameListTitle(title,current.title)},
            "meters".takeIf{meters!=null&&meters!=current.meters},
            "mission".takeIf{mission!=null&&current.mission!=null&&mission!=current.mission},
            "participation".takeIf{participant!=null&&current.participant!=null&&participant!=current.participant}
        )
        fun json(current:Card)=JSONObject().put("day",day?:JSONObject.NULL).put("title",title?:JSONObject.NULL)
            .put("meters",meters?:JSONObject.NULL).put("mission",mission?:JSONObject.NULL)
            .put("participant",participant?:JSONObject.NULL).put("attempt",oldAttempt?:JSONObject.NULL)
            .put("reason",reason?:JSONObject.NULL).put("mismatch",JSONArray(differences(current)))
    }

    /** Actual fresh primary window-state after this runtime's own stable neutral witness. No timeout/window-only release. */
    data class NativeRenewal(val observationSession:String,val sequence:Long,val atUptime:Long,val window:Int,val activity:String)
    data class Neutral(val observationSession:String,val sourceDay:String,val sequence:Long,val atUptime:Long,
        val window:Int,val shape:String)
    private fun sameNeutralPrompt(old:JSONObject?,prior:JSONObject,ticket:Ticket,renewed:NativeRenewal?):Boolean {
        val marker=old?.optJSONObject("neutralObserved")?:return false
        val seen=renewed?:return false
        if(marker.optString("token")!=prior.optString("token")||marker.optString("sourceDay")!=ticket.scope.day||
            marker.optString("observationSession")!=seen.observationSession||seen.sequence<=marker.optLong("sequence")||
            seen.atUptime<=marker.optLong("elapsed")||seen.window!=ticket.prompt.window||seen.activity!=ticket.prompt.activity)return false
        return prior.optString("phase") in setOf(Phase.SENT.name,Phase.INPUT_UNCERTAIN.name,Phase.EDGE.name)
    }
    internal fun parkLegacyNeutral(old:JSONObject?,fingerprint:String,neutral:Neutral):JSONObject? {
        if(fingerprint.length!=64||fingerprint.any{it !in "0123456789abcdef"}||neutral.observationSession.isBlank()||
            neutral.sequence<=0||neutral.atUptime<=0||neutral.window<0||neutral.shape.isBlank())return null
        return (old?.let{JSONObject(it.toString())}?:JSONObject()).put("legacyNeutralObserved",JSONObject()
            .put("fingerprint",fingerprint).put("sourceDay",neutral.sourceDay).put("window",neutral.window)
            .put("observationSession",neutral.observationSession).put("sequence",neutral.sequence)
            .put("elapsed",neutral.atUptime).put("shape",neutral.shape).put("creditApplied",false))
    }
    internal fun legacyRenewed(saved:JSONObject?,fingerprint:String?,date:String,seen:NativeRenewal?):Boolean {
        val a=saved?.optJSONObject("legacyNeutralObserved")?:return false
        return fingerprint!=null&&a.optString("fingerprint")==fingerprint&&a.optString("sourceDay")==date&&
            seen!=null&&seen.observationSession==a.optString("observationSession")&&seen.sequence>a.optLong("sequence")&&
            seen.atUptime>a.optLong("elapsed")&&seen.window>=0&&seen.activity.isNotBlank()
    }
    internal fun parkNeutral(old:JSONObject?,expected:String,owner:String,neutral:Neutral):JSONObject? {
        val prior=old?.optJSONObject("active")?:return null
        if(expected.isBlank()||prior.optString("token")!=expected||prior.optString("owner")==owner||
            prior.optString("phase") !in setOf(Phase.SENT.name,Phase.INPUT_UNCERTAIN.name,Phase.EDGE.name)||
            neutral.observationSession.isBlank()||neutral.sequence<=0||neutral.atUptime<=0||
            neutral.window<0||neutral.shape.isBlank())return null
        return JSONObject(old.toString()).put("neutralObserved",JSONObject().put("token",expected)
            .put("observationSession",neutral.observationSession).put("sourceDay",neutral.sourceDay)
            .put("sequence",neutral.sequence).put("elapsed",neutral.atUptime).put("window",neutral.window).put("shape",neutral.shape)
            .put("observedAt",System.currentTimeMillis()).put("creditApplied",false))
    }
    internal fun retireOrphanPrepared(old:JSONObject?,expected:String,currentOwner:String):JSONObject? {
        val active=old?.optJSONObject("active")?:return null
        if(expected.isBlank()||active.optString("token")!=expected||active.optString("owner")==currentOwner||
            active.optString("phase")!=Phase.PREPARED.name||active.optBoolean("accepted"))return null
        val keep=JSONObject(old.toString())
        val archive=keep.optJSONObject("neverSent")?:JSONObject().also{keep.put("neverSent",it)}
        if(archive.has(expected))return null
        archive.put(expected,JSONObject(active.toString()))
        val rest=active.optString("replaces").takeIf{it.isNotBlank()}
        val history=keep.optJSONObject("history")
        val predecessor=if(rest==null)null else history?.remove(rest) as? JSONObject
        keep.remove("active")
        if(predecessor!=null)keep.put("active",predecessor)
        return keep
    }
    private fun disjointLiveCard(prior:JSONObject,ticket:Ticket):Boolean {
        val card=ticket.actualCardBefore?.takeIf{it.validFor(ticket.scope)}?:return false
        val mission=card.mission?.takeIf{it>0}?:return false
        val participant=card.participant?.takeIf{it>0}?:return false
        val old=prior.optJSONObject("offer")?.optJSONObject("card")
            ?:prior.optJSONObject("currentCardBeforeInput")?:return false
        val oldDay=runCatching{LocalDate.parse(old.optString("day"))}.getOrNull()?:return false
        return old.optLong("mission")>0&&old.optLong("participant")>0&&
            (oldDay.toString()!=card.day||old.optLong("mission")!=mission||old.optLong("participant")!=participant)
    }
    internal fun prepareState(old:JSONObject?,ticket:Ticket,departure:Departure?,renewed:NativeRenewal?=null):JSONObject? {
        if(!ticket.valid())return null
        val prior=old?.optJSONObject("active")
        val mode=if(prior==null)"FRESH_NATIVE" else{
            val routeClosed=prior.optString("phase")==Phase.ROUTED.name&&prior.optLong("routedAt") in 1 until ticket.openedAt&&
                (!prior.optBoolean("navigationOnly")||navRenewed(prior,ticket,renewed))
            when{
                routeClosed->"AFTER_VERIFIED_ROUTE"
                disjointLiveCard(prior,ticket)->"AFTER_INDEPENDENT_CURRENT_CARD"
                sameNeutralPrompt(old,prior,ticket,renewed)->"AFTER_INDEPENDENT_NATIVE_NEUTRAL"
                departure?.provesNewPrompt(prior,ticket)==true->"AFTER_CONTROLLED_CURRENT_REOPEN"
                else->return null
            }
        }
        val state=old?.let{JSONObject(it.toString())}?:JSONObject()
        if(prior!=null){
            val history=state.optJSONObject("history")?:JSONObject().also{state.put("history",it)}
            val key=prior.optString("token")
            if(key.isBlank()||history.has(key))return null
            history.put(key,JSONObject(prior.toString()))
        }
        if(prior?.optString("token")==ticket.token||state.optJSONObject("history")?.has(ticket.token)==true)return null
        return state.put("active",JSONObject().put("token",ticket.token).put("sourceDay",ticket.scope.day)
            .put("targetDay",ticket.scope.target).put("owner",ticket.scope.owner).put("rail",ticket.scope.rail.name)
            .put("queueKey",ticket.scope.queueKey()).put("limits",JSONObject().also{j->ticket.scope.limits.orEmpty().forEach{(cat,m)->j.put(cat.name,m)}})
            .put("window",ticket.prompt.window).put("activity",ticket.prompt.activity)
            .put("generation",ticket.prompt.generation).put("openedAt",ticket.openedAt).put("phase",Phase.PREPARED.name)
            .put("accepted",false).put("admission",mode).put("futureOrdinals",JSONArray())
            .put("currentCardBeforeInput",ticket.actualCardBefore?.json()?:JSONObject.NULL)
            .put("ownedWatchFrontier",ticket.ownedWatchFrontier?.json()?:JSONObject.NULL)
            .put("replaces",prior?.optString("token")?:JSONObject.NULL))
    }
    /**
     * Exact duplicate of an already archived, never-entered preparation. The actual current Today input
     * transaction may bypass that inert pointer, but the real predecessor must pass normal admission.
     */
    internal fun prepareInputState(old:JSONObject?,ticket:Ticket,departure:Departure?,
        renewed:NativeRenewal?=null):JSONObject? {
        val active=old?.optJSONObject("active")
        val key=active?.optString("token").orEmpty()
        val neverSent=old?.optJSONObject("neverSent")
        if(ticket.scope.rail!=Rail.TODAY||old==null||active==null||active.optString("phase")!=Phase.PREPARED.name||
            active.optString("owner")==ticket.scope.owner||neverSent?.has(key)!=true)
            return prepareState(old,ticket,departure,renewed)
        if(!ticket.valid()||neverSent.has(ticket.token)||!exactPriorPrompt(key,active)||
            neverSent.optJSONObject(key)?.toString()!=active.toString()||
            active.opt("accepted")!=false||active.has("acceptedAt")||active.has("firstProvider")||
            active.has("nativeActions")||active.has("offer")||active.has("reopened")||active.has("routedAt")||
            active.optJSONArray("futureOrdinals")?.length()!=0||
            !active.has("ownedWatchFrontier")||!active.isNull("ownedWatchFrontier")||!active.has("replaces"))return null
        val originalHistory=old.optJSONObject("history")
        if(old.has("history")&&(originalHistory==null||
                originalHistory.has(key)&&originalHistory.optJSONObject(key)?.toString()!=active.toString()))return null
        val neutral=old.optJSONObject("neutralObserved")
        if(neutral!=null&&neutral.optString("token")==key&&neutral.optString("observationSession").isNotBlank()&&
            neutral.optLong("sequence")>0L&&neutral.optLong("elapsed")>0L&&neutral.optInt("window",-1)>=0&&
            neutral.optString("shape").isNotBlank())return null
        val scratch=JSONObject(old.toString())
        scratch.remove("active")
        if(!active.isNull("replaces")){
            val predecessorKey=(active.opt("replaces") as? String)?.takeIf{it.isNotBlank()&&it!=key}?:return null
            val predecessor=originalHistory?.optJSONObject(predecessorKey)?.takeIf{
                it.optString("token")==predecessorKey&&Phase.values().any{phase->phase.name==it.optString("phase")}
            }?:return null
            scratch.getJSONObject("history").remove(predecessorKey)
            scratch.put("active",JSONObject(predecessor.toString()))
        }
        val admitted=prepareState(scratch,ticket,departure,renewed)?:return null
        if(!active.isNull("replaces")&&originalHistory!=null)admitted.put("history",JSONObject(originalHistory.toString()))
        return admitted
    }

    internal fun edgeState(old:JSONObject,ticket:Ticket):JSONObject? =
        change(old,ticket,Phase.PREPARED){it.put("phase",Phase.EDGE.name)}
    internal fun dispatchState(old:JSONObject,ticket:Ticket,accepted:Boolean):JSONObject? =
        change(old,ticket,Phase.EDGE){it.put("accepted",accepted)
            .put("acceptedAt",if(accepted)System.currentTimeMillis() else JSONObject.NULL)
            .put("phase",if(accepted)Phase.SENT.name else Phase.INPUT_UNCERTAIN.name)}
    private fun change(old:JSONObject,ticket:Ticket,required:Phase,edit:(JSONObject)->Unit):JSONObject? {
        val state=JSONObject(old.toString())
        val p=state.optJSONObject("active")?:return null
        if(p.optString("token")!=ticket.token||p.optString("owner")!=ticket.scope.owner||
            p.optString("targetDay")!=ticket.scope.target||p.optString("phase")!=required.name)return null
        edit(p);return state
    }
    /** Only the owning callback can release a definitely unentered edge; uncertainty is preserved. */
    internal fun noInput(old:JSONObject,ticket:Ticket,edgeNotPhysicallyInvoked:Boolean=false):JSONObject? =
        change(old,ticket,if(edgeNotPhysicallyInvoked)Phase.EDGE else Phase.PREPARED){}.also{state->
            val previous=state?.optJSONObject("active")?.optString("replaces")?.takeIf{it.isNotBlank()}
            state?.remove("active")
            if(state!=null&&previous!=null){
                val history=state.optJSONObject("history")
                val prior=history?.remove(previous) as? JSONObject
                if(prior!=null)state.put("active",prior)
            }
        }

    private fun offerJson(offer:Offer)=JSONObject().put("card",offer.card.json()).put("count",offer.count)
        .put("points",offer.points).put("steps",JSONArray(offer.steps)).put("max",offer.max)
    internal fun baselineState(old:JSONObject,ticket:Ticket,baseline:Offer):JSONObject? {
        val active=old.optJSONObject("active")?:return null
        if(!baseline.valid(ticket.scope)||active.has("offer"))return null
        if(!firstProviderDoesNotReplay(old,ticket,baseline)||!safeNewOrdinal(old,ticket,baseline))return null
        return change(old,ticket,Phase.SENT){it.put("offer",offerJson(baseline))}
    }
    private fun priorPromptScope(past:JSONObject):Scope? {
        val rail=Rail.values().firstOrNull{it.name==past.optString("rail")}?:return null
        return Scope(past.optString("sourceDay"),past.optString("targetDay"),past.optString("owner"),rail,true)
            .takeIf{it.valid()}
    }
    private fun exactPriorPrompt(key:String,past:JSONObject):Boolean =
        key.isNotBlank()&&past.optString("token")==key&&past.optInt("window",-1)>=0&&
            past.optString("activity").isNotBlank()&&past.optLong("generation",-1)>=0&&past.optLong("openedAt")>0&&
            priorPromptScope(past)!=null

    private fun ownsUnsettledFirstProvider(past:JSONObject,first:JSONObject?):Boolean {
        if(first==null||past.optString("phase")!=Phase.SENT.name||!past.optBoolean("accepted"))return false
        val acceptedAt=past.optLong("acceptedAt")
        return acceptedAt>0&&first.optString("phase")=="ACCEPTED"&&first.optLong("at")==acceptedAt&&
            first.optInt("observedSdkWindow",-1)>=0&&first.optLong("observedSdkUptime")>0&&
            AdSdkWindows.contains(first.optString("observedSdkActivity"))
    }

    /** A neutral native scene can authorize a new official Resume, but it cannot assign an anonymous
     * previous physical playback to a different task. This check gates WATCH only, never MAX/list. */
    internal fun firstProviderDoesNotReplay(state:JSONObject,ticket:Ticket,baseline:Offer):Boolean {
        if(baseline.max)return true
        val history=state.optJSONObject("history")?:return true
        val current=baseline.card
        return history.keys().asSequence().mapNotNull{key->history.optJSONObject(key)?.let{key to it}}.none{(key,past)->
            if(past.optString("targetDay")!=ticket.scope.target||past.optJSONObject("offer")!=null||
                past.optString("phase")==Phase.ROUTED.name)return@none false
            val first=past.optJSONObject("firstProvider")
            val exactParent=exactPriorPrompt(key,past)
            val phase=past.optString("phase")
            val possibleFirstProvider=exactParent&&(phase in setOf(Phase.EDGE.name,Phase.INPUT_UNCERTAIN.name)||
                phase==Phase.SENT.name&&past.optBoolean("accepted")&&past.optLong("acceptedAt")>0)
            val causalProvider=exactParent&&ownsUnsettledFirstProvider(past,first)
            if(!causalProvider&&!possibleFirstProvider)return@none false // status-only archive is not an actual effect
            val original=past.optJSONObject("currentCardBeforeInput")?.takeIf{it.optString("day")==current.day}
            val m=original?.optLong("mission")?:0L;val p=original?.optLong("participant")?:0L
            val cm=current.mission;val cp=current.participant
            // Today Resume may start its first SDK before a card/range is known. A saved limit, even a
            // faithful one, cannot exclude that anonymous physical effect. Complete distinct official IDs can.
            !(m>0&&p>0&&cm!=null&&cp!=null&&(m!=cm||p!=cp))
        }
    }

    /** An exact current case keeps its physical unknown ordinal across unrelated current sessions. This is
     * never a global historical-owner gate: known distinct current M/P is positive evidence of another card. */
    internal fun safeNewOrdinal(old:JSONObject,ticket:Ticket,baseline:Offer):Boolean {
        val saved=old.optJSONObject("history")?:return true
        val actual=baseline.card
        if(baseline.max)return true // no new watching will be authorized
        fun same(a:JSONObject):Boolean {
            if(a.optString("day")!=actual.day)return false
            val m=a.optLong("mission");val u=a.optLong("participant")
            if(actual.mission!=null&&m>0&&actual.mission!=m||actual.participant!=null&&u>0&&actual.participant!=u)return false
            if(m>0&&u>0&&m==actual.mission&&u==actual.participant)return true
            // A same-scope, same named actual native card whose previously known IDs became unavailable
            // cannot turn loss of identity into a new watching permission. Do not consider unknown titles.
            return a.optString("cat")==actual.cat.name&&a.optInt("meters")==actual.meters&&
                a.optString("title").isNotBlank()&&Cards.sameListTitle(a.optString("title"),actual.title)
        }
        return saved.keys().asSequence().mapNotNull{saved.optJSONObject(it)}.filter{past->
            past.optString("targetDay")==ticket.scope.target&&past.optJSONObject("offer")?.optJSONObject("card")?.let(::same)==true
        }.none{past->
            val count=past.optJSONObject("offer")?.optInt("count",-1)?:-1
            val accepted=if(count in 0..4)past.optJSONObject("nativeActions")?.optJSONObject("WATCH_"+count) else null
            accepted?.optString("phase") in setOf("EDGE","ACCEPTED","UNCERTAIN")&&baseline.count<count+1
        }
    }
    internal fun receiptState(old:JSONObject,ticket:Ticket,prior:Offer,after:Offer):JSONObject? {
        val active=old.optJSONObject("active")?:return null
        val accepted=active.optJSONObject("nativeActions")?.optJSONObject("WATCH_"+prior.count)?:return null
        if(!prior.valid(ticket.scope)||!after.valid(ticket.scope)||!after.follows(prior)||
            accepted.optString("phase")!="ACCEPTED"||accepted.has("endedUnknown")||
            active.optJSONObject("offer")?.toString()!=offerJson(prior).toString())return null
        return change(old,ticket,Phase.SENT){active->
            active.getJSONArray("futureOrdinals").put(JSONObject().put("ordinal",after.count).put("currentOfficial",offerJson(after)))
            active.put("offer",offerJson(after))
        }
    }
    internal fun ownedWatchAllowsOrdinal(state:JSONObject,ticket:Ticket,offer:Offer):Boolean {
        val live=state.optJSONObject("active")?:return false
        if(live.optString("token")!=ticket.token)return false
        val current=offer.card
        val own=live.optJSONObject("ownedWatchFrontier")
        if(own?.toString()!=ticket.ownedWatchFrontier?.json()?.toString())return false
        fun sameIds(f:JSONObject)=current.mission!=null&&current.participant!=null&&
            current.mission==f.optLong("mission")&&current.participant==f.optLong("participant")
        if(own!=null&&own.optString("day")==current.day&&offer.count<own.optInt("ordinal")){
            val distinct=current.mission!=null&&current.participant!=null&&!sameIds(own)
            // For this causal recovery only, the same category with unreadable IDs is not a different task.
            // A contradictory category cannot override a positive exact M/P match.
            if(sameIds(own)||!distinct&&current.cat.name==own.optString("category"))return false
        }
        val history=state.optJSONObject("history")?:return true
        return history.keys().asSequence().mapNotNull{history.optJSONObject(it)?.optJSONObject("ownedWatchFrontier")}
            .none{f->f.optString("day")==current.day&&offer.count<f.optInt("ordinal")&&sameIds(f)}
    }
    internal fun nativeActionState(old:JSONObject,ticket:Ticket,offer:Offer,kind:String):JSONObject? {
        if(!offer.valid(ticket.scope)||kind !in setOf("WATCH","MAX","DETAIL")||
            old.optJSONObject("active")?.optJSONObject("offer")?.toString()!=offerJson(offer).toString()||
            (if(kind=="WATCH")!offer.nextAllowed()||!ownedWatchAllowsOrdinal(old,ticket,offer) else !offer.max))return null
        val actionId=kind+"_"+offer.count
        val existing=old.optJSONObject("active")?.optJSONObject("nativeActions")?.optJSONObject(actionId)
        val reconsider=existing!=null&&kind=="MAX"&&ticket.scope.rail==Rail.TODAY&&
            existing.optString("phase")=="NOT_ENTERED"&&!existing.optBoolean("knownZeroReconsidered")&&
            existing.optInt("window")==offer.window&&existing.optLong("generation")==offer.generation
        if(existing!=null&&!reconsider)return null
        return change(old,ticket,Phase.SENT){active->
            val actions=active.optJSONObject("nativeActions")?:JSONObject().also{active.put("nativeActions",it)}
            actions.put(actionId,JSONObject().put("phase","ARMED").put("window",offer.window)
                .put("generation",offer.generation).put("at",System.currentTimeMillis()).apply{if(reconsider)put("knownZeroReconsidered",true)})
        }
    }
    internal fun nativeOutcomeState(old:JSONObject,ticket:Ticket,offer:Offer,kind:String,outcome:String):JSONObject? {
        val id=kind+"_"+offer.count
        if((outcome=="ENTERED_UNCERTAIN"&&(kind!="MAX"||ticket.scope.rail!=Rail.TODAY))||
            outcome !in setOf("EDGE","NOT_ENTERED","ACCEPTED","UNCERTAIN","ENTERED_UNCERTAIN")||
            kind=="WATCH"&&outcome=="EDGE"&&!ownedWatchAllowsOrdinal(old,ticket,offer))return null
        val oldAction=old.optJSONObject("active")?.optJSONObject("nativeActions")?.optJSONObject(id)?:return null
        val expected=if(outcome=="EDGE")"ARMED" else "EDGE"
        if(oldAction.optString("phase")!=expected)return null
        return change(old,ticket,Phase.SENT){active->
            active.getJSONObject("nativeActions").getJSONObject(id).put("phase",outcome)
        }
    }
    internal fun observedFirstProvider(old:JSONObject,ticket:Ticket,window:Int,activity:String,
        event:Long):JSONObject? {
        val act=old.optJSONObject("active")?:return null
        if(window<0||event<=0||activity.isBlank()||!act.optBoolean("accepted")||
            act.optLong("acceptedAt")<=0L||act.has("offer")||act.has("firstProvider"))return null
        return change(old,ticket,Phase.SENT){it.put("firstProvider",JSONObject().put("phase","ACCEPTED")
            .put("at",act.optLong("acceptedAt")).put("observedSdkWindow",window)
            .put("observedSdkActivity",activity.take(150)).put("observedSdkUptime",event))}
    }

    internal fun watchEndedState(old:JSONObject,ticket:Ticket,offer:Offer,reason:String):JSONObject? {
        val key="WATCH_"+offer.count
        val oldAction=old.optJSONObject("active")?.optJSONObject("nativeActions")?.optJSONObject(key)?:return null
        if(oldAction.optString("phase")!="ACCEPTED"||oldAction.has("endedUnknown"))return null
        return change(old,ticket,Phase.SENT){active->
            active.getJSONObject("nativeActions").getJSONObject(key).put("endedUnknown",reason)
                .put("finishedAt",System.currentTimeMillis())
        }
    }
    internal fun resumedProviderEnded(old:JSONObject,ticket:Ticket,reason:String):JSONObject? {
        val active=old.optJSONObject("active")?:return null
        val first=active.optJSONObject("firstProvider")?:return null
        if(active.has("offer")||!active.optBoolean("accepted")||first.optLong("observedSdkUptime")<=0L||
            first.optLong("at")!=active.optLong("acceptedAt")||first.has("endedUnknown"))return null
        return change(old,ticket,Phase.SENT){it.getJSONObject("firstProvider")
            .put("endedUnknown",reason).put("finishedAt",System.currentTimeMillis())}
    }
    internal fun recoveredWatchState(old:JSONObject,ticket:Ticket,offer:Offer?,incident:String,at:Long):JSONObject? {
        val active=old.optJSONObject("active")?:return null
        val watch=(if(offer==null)active.optJSONObject("firstProvider")
            else active.optJSONObject("nativeActions")?.optJSONObject("WATCH_"+offer.count))?:return null
        if(active.has("reopened")||incident.isBlank()||watch.optString("phase")!="ACCEPTED"||
            !watch.has("endedUnknown")||watch.optLong("finishedAt") !in 1..at)return null
        return change(old,ticket,Phase.SENT){it.put("reopened",JSONObject().put("incident",incident)
            .put("attemptedOrdinal",offer?.let{it.count+1}?:JSONObject.NULL).put("normalReopenAt",at))}
    }
    private fun exactListJson(list:ListReturn)=JSONObject().put("id",list.id).put("day",list.day)
        .put("cat",list.cat.name).put("position",list.position)
    internal fun verifiedUncertainMaxReturn(old:JSONObject,ticket:Ticket,offer:Offer,list:ListReturn):JSONObject? {
        val act=old.optJSONObject("active")?:return null
        val max=act.optJSONObject("nativeActions")?.optJSONObject("MAX_5")?:return null
        if(ticket.scope.rail!=Rail.TODAY||!offer.max||offer.count!=5||!offer.valid(ticket.scope)||
            act.optJSONObject("offer")?.toString()!=offerJson(offer).toString()||
            max.optString("phase")!="ENTERED_UNCERTAIN"||max.optInt("window")!=offer.window||
            max.optLong("generation")!=offer.generation||list.day!=offer.card.day||list.cat!=offer.card.cat||
            list.day!=ticket.scope.target||list.id<0||list.position.isBlank())return null
        return change(old,ticket,Phase.SENT){row->
            row.getJSONObject("nativeActions").getJSONObject("MAX_5").put("verifiedNativeReturn",exactListJson(list))
        }
    }
    internal fun routeState(old:JSONObject,ticket:Ticket,list:ListReturn,at:Long):JSONObject? {
        val active=old.optJSONObject("active")?:return null
        val final=active.optJSONObject("offer")?:return null
        val card=final.optJSONObject("card")?:return null
        val max=active.optJSONObject("nativeActions")?.optJSONObject("MAX_5")?:return null
        val routedAfterUncertain=max.optString("phase")=="ENTERED_UNCERTAIN"&&ticket.scope.rail==Rail.TODAY&&
            max.optJSONObject("verifiedNativeReturn")?.toString()==exactListJson(list).toString()
        if((max.optString("phase")!="ACCEPTED"&&!routedAfterUncertain)||final.optInt("count")!=5||!final.optBoolean("max")||list.day!=ticket.scope.target||
            card.optString("day")!=list.day||card.optString("cat")!=list.cat.name||
            list.id<0||list.position.isBlank()||at<ticket.openedAt)return null
        return change(old,ticket,Phase.SENT){it.put("phase",Phase.ROUTED.name).put("routedAt",at)
            .put("listDay",list.day).put("listCategory",list.cat.name).put("listPosition",list.position).put("listWindow",list.id)}
    }

    internal fun navRenewed(prior:JSONObject,ticket:Ticket,seen:NativeRenewal?):Boolean {
        val native=prior.optJSONObject("navigationListEvidence")?:return false
        return seen!=null&&native.optString("sourceDay")==ticket.scope.day&&newerThanList(native,seen)&&
            seen.window==ticket.prompt.window&&seen.activity==ticket.prompt.activity
    }
    private fun newerThanList(native:JSONObject,seen:NativeRenewal)=
        native.optString("observationSession")==seen.observationSession&&seen.sequence>native.optLong("sequence")&&
            seen.atUptime>native.optLong("elapsed")
    /** Audit-only exemption after the independently proven clear original list. Only these exact prior
     * untouched bytes are excluded; a new B, later rewrite, or a current worker's record remains active. */
    internal fun retiredOnMeasuredList(row:JSONObject,controller:String,worker:String,witnessedAt:Long):Boolean {
        val ads=row.optJSONArray("ads")?:return false
        val tail=ads.optJSONObject(ads.length()-1)?:return false
        val recordedController=tail.optJSONObject("officialBinding")?.optString("controllerRun").orEmpty()
        val started=tail.optLong("startedAt")
        val finished=tail.optLong("finishedAt")
        if(controller.isBlank()||worker.isBlank()||recordedController==controller||
            tail.optString("runId")==worker||row.optString("runId")==worker||
            started<=0L||finished !in started..witnessedAt)return false
        val activeQuota=row.optJSONObject(ResumeQuota.FIELD)
        if(!ResumeQuota.ended(row)&&activeQuota?.let{q->
                maxOf(q.optLong("countedAt"),q.optLong("closeIntentAt"))>=witnessedAt
            }==true)return false
        // An earlier unresolved quota stays in that row. It is not an excuse to bypass a newly entered action.
        return tail.optString("state") in setOf("UNCONFIRMED","FAILED","REWARD_CONFIRMED","AD_FINISHED")&&
            (tail.optString("dispatchPhase") in setOf("DISPATCHED","NOT_DISPATCHED")||
                tail.optBoolean("confirmed")||tail.optBoolean("officialNoGain"))
    }
    /** Uptime and last observed Android state captured inside the truly owned semantic WATCH edge. */
    internal data class WatchEdge(val entryWindow:Int,val sequence:Long,val uptime:Long) {
        companion object{
            /** Marks evidence for a linked incident only; failure here grants no proof, not a new dispatch policy. */
            fun fromFocusedNative(window:Int,focused:Int?,component:String,floor:ForegroundActivityEvent?,
                stable:Boolean,at:Long):WatchEdge? {
                if(!stable||window<0||focused!=window||floor==null||floor.pkg!=StartupPolicy.ANA||
                    floor.window!=window||floor.component!=component||!MaxBoostDialogPolicy.nativeHost(component)||
                    AdSdkWindows.contains(component)||floor.sequence<=0||floor.atUptime !in 1 until at)return null
                return WatchEdge(window,floor.sequence,at)
            }
        }
        fun ownsProvider(event:ForegroundActivityEvent?,sdk:StalledAdRestart.WatchSdk?):Boolean =
            // A later SDK alone cannot hide intermediate activity while only the latest raw event is retained.
            event!=null&&sdk!=null&&entryWindow>=0&&uptime>0L&&event.sequence==sequence+1L&&event.atUptime>uptime&&
                event.pkg==StartupPolicy.ANA&&event.window==sdk.window&&event.component==sdk.activity&&
                event.window>=0&&AdSdkWindows.contains(event.component)
        fun ownsNativeReturn(event:ForegroundActivityEvent?,provider:ForegroundActivityEvent?,window:Int):Boolean =
            event!=null&&provider!=null&&window>=0&&event.window==window&&event.pkg==StartupPolicy.ANA&&
                MaxBoostDialogPolicy.nativeHost(event.component)&&!AdSdkWindows.contains(event.component)&&
                event.sequence==provider.sequence+1L&&event.atUptime>provider.atUptime
    }
    /** The durable OPEN intent has already committed. A moved frame emits no click and never falls through. */
    internal fun dispatchMeasuredOpen(current:()->Boolean,emit:((()->Boolean)->Boolean)):Boolean =
        current()&&emit(current)
    internal enum class VisibleNext { UNTOUCHED, INSPECT_ONLY }
    /** A visible card is not a whole-column proof. Frozen old business bytes can permit a detail read only. */
    internal fun visibleNext(canonicalAttempted:Boolean,currentRow:String?,inertSnapshot:String?,alreadyInspected:Boolean):VisibleNext? =
        if(currentRow==null){if(canonicalAttempted)null else VisibleNext.UNTOUCHED}
        else if(!alreadyInspected&&currentRow==inertSnapshot)VisibleNext.INSPECT_ONLY else null
    internal fun officialAliasKey(canonical:String,oldMission:Long?,newMission:OfficialChallengeIdentity?):String? =
        newMission?.let{fresh->
            fresh.missionId.takeIf{canonical.isNotBlank()&&oldMission!=null&&oldMission>0&&it>0&&
                it!=oldMission&&fresh.participationId==null}?.let{"$canonical|CURRENT_OFFICIAL_MISSION:$it"}
        }
    internal fun unchangedAudit(rows:List<JSONObject>,baseline:Map<String,String>)=
        rows.none{baseline[it.optString("key")]!=it.toString()}
    internal fun realIncidentId(state:JSONObject?):String? =
        (state?.opt("linkedIncident") as? String)?.takeIf{
            runCatching{java.util.UUID.fromString(it).toString()==it}.getOrDefault(false)
        }
    /** An ordinary pre-opened list is not a recovery handback. Old receipts/mission IDs are never required. */
    internal fun exceptionalListHandoff(prior:JSONObject?,scope:Scope,verifiedReopen:Boolean):Boolean {
        if(verifiedReopen)return true
        return prior!=null&&prior.optString("sourceDay")==scope.day&&prior.optString("targetDay")==scope.target&&
            prior.optString("rail")==scope.rail.name&&prior.optString("queueKey")==scope.queueKey()&&
            prior.optLong("openedAt")>0L&&prior.optString("phase") in setOf(Phase.EDGE.name,Phase.SENT.name,Phase.INPUT_UNCERTAIN.name)
    }

    internal fun canAdoptSafeList(prior:JSONObject?,owner:String,verifiedReopen:Boolean):Boolean {
        prior?:return true
        if(prior.optString("owner")!=owner)return true
        return prior.optString("phase")==Phase.ROUTED.name||verifiedReopen&&
            prior.optString("phase")==Phase.SENT.name&&prior.optJSONObject("reopened")!=null
    }
    /** This is physical navigation proof, not official completion. Preserve the entire old episode independently. */
    internal fun navigationReturned(old:JSONObject?,scope:Scope,list:ListReturn,
        token:String,at:Long,expectedActive:String?,incident:String?=null,reopenAt:Long?=null,neutral:Neutral?=null,
        previousPhysicalRecovered:Boolean=false):JSONObject? {
        val limits=scope.limits?:return null
        if(!scope.valid()||list.day!=scope.target||list.cat !in limits||list.id<0||list.position.isBlank()||
            token.isBlank()||at<=0||expectedActive!=old?.optJSONObject("active")?.toString()||
            (incident==null)!=(reopenAt==null)||reopenAt?.let{it !in 1..at}==true||
            neutral?.let{it.sourceDay!=scope.day||it.window!=list.id||it.shape!="NATIVE_LIST"||
                it.atUptime<=0||it.sequence<=0||it.observationSession.isBlank()}==true)return null
        val state=old?.let{JSONObject(it.toString())}?:JSONObject()
        val predecessor=state.optJSONObject("active")
        if(!canAdoptSafeList(predecessor,scope.owner,previousPhysicalRecovered))return null
        if(predecessor!=null){
            val priorToken=predecessor.optString("token")
            val archive=state.optJSONObject("history")?:JSONObject().also{state.put("history",it)}
            if(priorToken.isBlank()||priorToken==token||archive.has(priorToken))return null
            archive.put(priorToken,JSONObject(predecessor.toString()))
        }
        return state.put("active",JSONObject().put("token",token).put("phase",Phase.ROUTED.name)
            .put("owner",scope.owner).put("sourceDay",scope.day).put("targetDay",scope.target)
            .put("queueKey",scope.queueKey()).put("limits",JSONObject(limits.mapKeys{it.key.name}))
            .put("listDay",list.day).put("listCategory",list.cat.name).put("listWindow",list.id).put("listPosition",list.position)
            .put("routedAt",at).put("navigationOnly",true).put("officialBusinessResult","UNVERIFIED")
            .put("linkedIncident",incident).put("navigationReopenAt",reopenAt)
            .put("navigationListEvidence",neutral?.let{JSONObject().put("sourceDay",it.sourceDay).put("window",it.window)
                .put("shape",it.shape).put("sequence",it.sequence).put("elapsed",it.atUptime)
                .put("observationSession",it.observationSession)})
            .put("replaces",predecessor?.optString("token")?:JSONObject.NULL))
    }

    internal fun queueDoneState(old:JSONObject?,expected:String,owner:String,at:Long,kind:String,witness:JSONObject):JSONObject? {
        val a=old?.optJSONObject("active")?:return null
        if(a.optString("phase")!=Phase.ROUTED.name||a.optString("token")!=expected||
            (a.optString("owner")!=owner&&a.optString("adoptedBy")!=owner)||at<a.optLong("routedAt"))return null
        if(a.has("queueEvidence"))return JSONObject(old.toString())
        return JSONObject(old.toString()).also{it.getJSONObject("active").put("queueEvidence",
            JSONObject().put("kind",kind).put("observedAt",at).put("owner",owner).put("witness",JSONObject(witness.toString())))}
    }
    internal fun adoptMeasuredQueue(old:JSONObject?,scope:Scope,expectedToken:String,list:ListReturn,at:Long):JSONObject? {
        val active=old?.optJSONObject("active")?:return null
        if(active.optString("phase")!=Phase.ROUTED.name||active.optString("token")!=expectedToken||
            active.has("queueEvidence")||active.optString("queueKey")!=scope.queueKey()||
            active.optString("sourceDay")!=scope.day||active.optString("targetDay")!=scope.target||
            active.optString("listDay")!=list.day||active.optString("listCategory")!=list.cat.name||
            active.optString("listPosition")!=list.position||list.id<0||at<active.optLong("routedAt"))return null
        val amended=JSONObject(old.toString())
        amended.getJSONObject("active").put("adoptedBy",scope.owner).put("adoptedAt",at).put("adoptedListWindow",list.id)
        return amended
    }
    /** One business continuation adapter. Implementations must use the existing protected watch and native MAX/list
     * coordinator. A provider return or old row never substitutes for newly observed receipt/card/list evidence. */
    interface Port {
        fun live():Boolean
        suspend fun action():NativeResumeHandler.Dispatch
        suspend fun initialOffer():Offer? = nativeOffer()
        suspend fun nativeOffer():Offer?
        suspend fun watch(offer:Offer):Offer?
        suspend fun finishMax(offer:Offer):Boolean
        suspend fun nativeList():ListReturn?
        suspend fun pause(ms:Long)
        fun rememberBaseline(offer:Offer):Boolean
        fun rememberReceipt(before:Offer,after:Offer):Boolean
        fun rememberRouted(at:ListReturn):Boolean
    }
    suspend fun run(scope:Scope,port:Port):Outcome {
        if(!scope.valid()||!port.live())return Outcome.NOT_SENT
        when(port.action()){
            NativeResumeHandler.Dispatch.NOT_SENT->return Outcome.NOT_SENT
            NativeResumeHandler.Dispatch.INPUT_UNCERTAIN->return Outcome.HELD
            NativeResumeHandler.Dispatch.SENT->Unit
        }
        suspend fun measured():Offer?{
            // A genuine resumed video/loader may precede the offer. This loop performs no input.
            repeat(36){
                if(!port.live())return null
                val a=port.nativeOffer()?.takeIf{it.valid(scope)}
                if(a!=null){
                    port.pause(350)
                    val b=if(port.live())port.nativeOffer() else null
                    if(b!=null&&b.valid(scope)&&a.sameScene(b))return b
                } else port.pause(500)
            }
            return null
        }
        val signalled=port.initialOffer()?.takeIf{it.valid(scope)}?:return Outcome.HELD
        var current=measured()?.takeIf{it.sameScene(signalled)}?:return Outcome.HELD
        if(!port.live()||!port.rememberBaseline(current))return Outcome.HELD
        while(current.count<5){
            if(!port.live()||!current.nextAllowed())return Outcome.HELD
            val next=measured()?.takeIf{it.sameScene(current)}?:return Outcome.HELD
            val signal=port.watch(next)?:return Outcome.HELD
            if(!port.live()||!signal.valid(scope)||!signal.follows(next))return Outcome.HELD
            val receipt=measured()?.takeIf{it.sameScene(signal)}?:return Outcome.HELD
            if(!port.rememberReceipt(current,receipt))return Outcome.HELD
            current=receipt
        }
        if(!port.live()||!current.max||!port.finishMax(current))return Outcome.HELD
        val first=port.nativeList()?.takeIf{it.matches(scope,current.card)}?:return Outcome.HELD
        port.pause(350)
        return if(port.live()&&port.nativeList()==first&&port.live()&&port.rememberRouted(first))
            Outcome.ROUTED else Outcome.HELD
    }
}

/** A different durable area from every legacy challenge row or resume counter. */
internal object CurrentOfficialResumeStore {
    internal const val AREA="ana_current_official_resume_v2"
    private const val SLOT="ANA"
    private const val KEY="current"
    internal fun read(c:android.content.Context)=ReliableLedger.readForDisplay(c,AREA,SLOT,KEY)?.let(::JSONObject)
    internal fun pending(c:android.content.Context):JSONObject? =
        read(c)?.optJSONObject("active")?.takeUnless{it.optString("phase")==CurrentOfficialResume.Phase.ROUTED.name}
    internal fun lastMeasuredList(c:android.content.Context,owner:String,source:String,target:String):CurrentOfficialResume.ListReturn? {
        val a=read(c)?.optJSONObject("active")?:return null
        if(a.optString("phase")!=CurrentOfficialResume.Phase.ROUTED.name||
            a.optString("sourceDay")!=source||a.optString("targetDay")!=target||a.optString("listDay")!=target)return null
        val cat=Cat.ofName(a.optString("listCategory"))?:return null
        val window=when(owner){
            a.optString("owner")->a.optInt("listWindow",-1)
            a.optString("adoptedBy")->a.optInt("adoptedListWindow",-1)
            else->return null
        }
        val position=a.optString("listPosition")
        return CurrentOfficialResume.ListReturn(window,target,cat,position).takeIf{window>=0&&position.isNotBlank()}
    }
    private fun update(c:android.content.Context,live:()->Boolean,fn:(JSONObject?)->JSONObject?):Boolean =
        ReliableLedger.mutate(c,AREA,SLOT,KEY){old->if(live())fn(old) else null}!=null
    fun prepare(c:android.content.Context,t:CurrentOfficialResume.Ticket,departure:CurrentOfficialResume.Departure?,
        live:()->Boolean,renewed:CurrentOfficialResume.NativeRenewal?=null)=
        update(c,live){CurrentOfficialResume.prepareInputState(it,t,departure,renewed)}
    fun measuredQueueToken(c:android.content.Context,scope:CurrentOfficialResume.Scope):String? =
        read(c)?.optJSONObject("active")?.takeIf{a->
            a.optString("phase")==CurrentOfficialResume.Phase.ROUTED.name&&a.optString("queueKey")==scope.queueKey()&&
                (a.optString("owner")==scope.owner||a.optString("adoptedBy")==scope.owner)
        }?.optString("token")?.takeIf{it.isNotBlank()}
    fun sameMeasuredQueue(c:android.content.Context,scope:CurrentOfficialResume.Scope)=measuredQueueToken(c,scope)!=null
    fun queueDone(c:android.content.Context,owner:String,source:String,target:String):Boolean = read(c)?.optJSONObject("active")?.let{a->
        a.optString("phase")==CurrentOfficialResume.Phase.ROUTED.name&&a.optString("sourceDay")==source&&
            a.optString("targetDay")==target&&(a.optString("owner")==owner||a.optString("adoptedBy")==owner)&&a.has("queueEvidence")
    }==true
    fun navigationReturn(c:android.content.Context,scope:CurrentOfficialResume.Scope,list:CurrentOfficialResume.ListReturn,
        token:String,at:Long,old:String?,incident:String?,reopenAt:Long?,
        neutral:CurrentOfficialResume.Neutral,legacy:String?,previousPhysicalRecovered:Boolean,live:()->Boolean)=update(c,live){
        val routed=CurrentOfficialResume.navigationReturned(it,scope,list,token,at,old,incident,reopenAt,neutral,previousPhysicalRecovered)
            ?:return@update null
        if(legacy==null)routed else CurrentOfficialResume.parkLegacyNeutral(routed,legacy,neutral)
    }
    fun markQueue(c:android.content.Context,expected:String,owner:String,at:Long,kind:String,witness:JSONObject,live:()->Boolean)=
        update(c,live){CurrentOfficialResume.queueDoneState(it,expected,owner,at,kind,witness)}
    fun adoptQueue(c:android.content.Context,scope:CurrentOfficialResume.Scope,expected:String,
        list:CurrentOfficialResume.ListReturn,live:()->Boolean)=
        update(c,live){CurrentOfficialResume.adoptMeasuredQueue(it,scope,expected,list,System.currentTimeMillis())}
    fun retireOrphan(c:android.content.Context,expected:String,owner:String,live:()->Boolean)=
        update(c,live){CurrentOfficialResume.retireOrphanPrepared(it,expected,owner)}
    fun rememberNeutral(c:android.content.Context,expected:String,owner:String,neutral:CurrentOfficialResume.Neutral,live:()->Boolean)=
        update(c,live){CurrentOfficialResume.parkNeutral(it,expected,owner,neutral)}
    fun rememberLegacyNeutral(c:android.content.Context,fingerprint:String,neutral:CurrentOfficialResume.Neutral,live:()->Boolean)=
        update(c,live){CurrentOfficialResume.parkLegacyNeutral(it,fingerprint,neutral)}
    fun edge(c:android.content.Context,t:CurrentOfficialResume.Ticket,live:()->Boolean)=
        update(c,live){it?.let{old->CurrentOfficialResume.edgeState(old,t)}}
    fun dispatch(c:android.content.Context,t:CurrentOfficialResume.Ticket,accepted:Boolean)=
        update(c,{true}){it?.let{old->CurrentOfficialResume.dispatchState(old,t,accepted)}}
    fun releaseLocalRefusal(c:android.content.Context,t:CurrentOfficialResume.Ticket,edgeNotPhysicallyInvoked:Boolean)=
        update(c,{true}){it?.let{old->CurrentOfficialResume.noInput(old,t,edgeNotPhysicallyInvoked)}}
    fun baseline(c:android.content.Context,t:CurrentOfficialResume.Ticket,offer:CurrentOfficialResume.Offer,
        audit:List<CurrentOfficialResume.Audit>,live:()->Boolean)=update(c,live){old->
        old?.let{CurrentOfficialResume.baselineState(it,t,offer)}?.also{state->
            state.getJSONObject("active").put("historicalAudit",JSONArray(audit.take(8).map{it.json(offer.card)}))
        }
    }
    fun receipt(c:android.content.Context,t:CurrentOfficialResume.Ticket,before:CurrentOfficialResume.Offer,
        after:CurrentOfficialResume.Offer,live:()->Boolean)=
        update(c,live){it?.let{old->CurrentOfficialResume.receiptState(old,t,before,after)}}
    fun armNative(c:android.content.Context,t:CurrentOfficialResume.Ticket,offer:CurrentOfficialResume.Offer,kind:String,live:()->Boolean)=
        update(c,live){it?.let{old->CurrentOfficialResume.nativeActionState(old,t,offer,kind)}}
    fun nativeOutcome(c:android.content.Context,t:CurrentOfficialResume.Ticket,offer:CurrentOfficialResume.Offer,
        kind:String,state:String,live:()->Boolean={true})=
        update(c,live){it?.let{old->CurrentOfficialResume.nativeOutcomeState(old,t,offer,kind,state)}}
    fun verifyUncertainMaxReturn(c:android.content.Context,t:CurrentOfficialResume.Ticket,offer:CurrentOfficialResume.Offer,
        list:CurrentOfficialResume.ListReturn,live:()->Boolean)=update(c,live){old->
            old?.let{CurrentOfficialResume.verifiedUncertainMaxReturn(it,t,offer,list)}}
    fun firstProviderObserved(c:android.content.Context,t:CurrentOfficialResume.Ticket,window:Int,activity:String,event:Long,
        live:()->Boolean)=update(c,live){old->old?.let{CurrentOfficialResume.observedFirstProvider(it,t,window,activity,event)}}
    fun endedWatch(c:android.content.Context,t:CurrentOfficialResume.Ticket,offer:CurrentOfficialResume.Offer?,
        reason:String,live:()->Boolean)=update(c,live){it?.let{old->
            if(offer==null)CurrentOfficialResume.resumedProviderEnded(old,t,reason)
            else CurrentOfficialResume.watchEndedState(old,t,offer,reason)}}
    fun recoveredWatch(c:android.content.Context,t:CurrentOfficialResume.Ticket,offer:CurrentOfficialResume.Offer?,
        incident:String,live:()->Boolean)=update(c,live){it?.let{old->
            CurrentOfficialResume.recoveredWatchState(old,t,offer,incident,System.currentTimeMillis())}}
    fun acceptedUnknown(c:android.content.Context,t:CurrentOfficialResume.Ticket,offer:CurrentOfficialResume.Offer?,why:String):JSONObject? =
        read(c)?.optJSONObject("active")?.takeIf{it.optString("token")==t.token&&
            it.optString("owner")==t.scope.owner&&it.optString("phase")==CurrentOfficialResume.Phase.SENT.name}
            ?.let{active->if(offer==null)active.optJSONObject("firstProvider")
                else active.optJSONObject("nativeActions")?.optJSONObject("WATCH_"+offer.count)}?.takeIf{
                it.optString("phase")=="ACCEPTED"&&it.optString("endedUnknown")==why&&it.optLong("finishedAt")>=it.optLong("at")&&it.optLong("at")>0
            }
    fun routed(c:android.content.Context,t:CurrentOfficialResume.Ticket,list:CurrentOfficialResume.ListReturn,live:()->Boolean)=
        update(c,live){it?.let{old->CurrentOfficialResume.routeState(old,t,list,System.currentTimeMillis())}}
}
