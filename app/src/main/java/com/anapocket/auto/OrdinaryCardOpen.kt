package com.anapocket.auto

import org.json.JSONObject

/** The ordinary path's production coordinator. The durable send fence is entered only by the exact native
 * emit callback, after Android node/owner checks. "Not accepted" after that point is not a retry signal. */
internal object OrdinaryCardOpen {
    const val INTENT = "OPEN_INTENT"
    const val IN_FLIGHT = "OPEN_IN_FLIGHT"
    const val OPENED = "OPENED"

    fun mayStart(stage:String?)=stage==null||stage==INTENT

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

    class Accepted<P:Any> internal constructor(val edge:P)
    enum class Result { REFUSED_BEFORE_INPUT, FENCED_NO_INPUT, DISPATCHED_UNVERIFIED, DISPATCH_RESULT_UNKNOWN, BOUND }
    data class Outcome<B>(val result:Result,val binding:B?=null)

    suspend fun <T:Any,P:Any,B:Any> execute(intend:()->T?, reserve:(T)->Boolean,beforeEmit:(T)->P?,
        send:(T, (()->Boolean,()->Boolean)->Boolean)->Boolean,
        observeAndBind:suspend (T,Accepted<P>)->B?):Outcome<B> {
        val ticket=intend()?:return Outcome(Result.REFUSED_BEFORE_INPUT)
        var held=false
        var entered=false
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
            }
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
          catch(e:RuntimeException){if(!entered&&!held)throw e;false}
        if(!held)return Outcome(Result.REFUSED_BEFORE_INPUT)
        if(!entered)return Outcome(Result.FENCED_NO_INPUT)
        val receipt=accepted?.takeIf{sent}?:return Outcome(Result.DISPATCH_RESULT_UNKNOWN)
        val bound=observeAndBind(ticket,receipt)
        return if(bound!=null)Outcome(Result.BOUND,bound) else Outcome(Result.DISPATCHED_UNVERIFIED)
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

    /** Used just before the initial watch, including its ledger reservation. No binding means no Join. */
    suspend fun <B:Any> join(binding:B?,stillBound:(B)->Boolean,watch:suspend (B)->Boolean):Boolean =
        binding?.takeIf(stillBound)?.let{watch(it)}==true
}
