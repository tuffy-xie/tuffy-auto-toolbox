package com.anapocket.auto

/** The ordinary path's production coordinator. The durable send fence is entered only by the exact native
 * emit callback, after Android node/owner checks. "Not accepted" after that point is not a retry signal. */
internal object OrdinaryCardOpen {
    const val INTENT = "OPEN_INTENT"
    const val IN_FLIGHT = "OPEN_IN_FLIGHT"
    const val OPENED = "OPENED"

    fun mayStart(stage:String?)=stage==null||stage==INTENT

    data class Card(val day:String,val category:Cat,val title:String,val meters:Int)
    fun episodeKey(controller:String,card:Card):String = "ordinary-"+java.util.UUID.nameUUIDFromBytes(
        listOf(controller,card.day,card.category.name,card.meters.toString(),Dist.normalize(card.title).trim())
            .joinToString("|").toByteArray(Charsets.UTF_8))
    fun matches(expected:Card,observed:Card):Boolean = expected.day==observed.day&&
        expected.category==observed.category&&expected.meters==observed.meters&&Cards.sameListTitle(expected.title,observed.title)

    enum class Result { REFUSED_BEFORE_INPUT, DISPATCHED_UNVERIFIED, DISPATCH_RESULT_UNKNOWN, BOUND }
    data class Outcome<B>(val result:Result,val binding:B?=null)

    suspend fun <T:Any,B:Any> execute(intend:()->T?, reserve:(T)->Boolean,
        send:(T, (()->Boolean,()->Boolean)->Boolean)->Boolean,
        observeAndBind:suspend (T)->B?):Outcome<B> {
        val ticket=intend()?:return Outcome(Result.REFUSED_BEFORE_INPUT)
        var held=false
        val sent=try {
            send(ticket){stillExact,emit->
                if(held||!stillExact()||!reserve(ticket))false else {
                    held=true
                    stillExact()&&emit()
                }
            }
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
          catch(e:RuntimeException){if(!held)throw e;false}
        if(!held)return Outcome(Result.REFUSED_BEFORE_INPUT)
        // Even false/uncertain can have reached Android. A genuine detail can be consumed; never emit again.
        val bound=observeAndBind(ticket)
        return if(bound!=null) Outcome(Result.BOUND,bound)
            else Outcome(if(sent)Result.DISPATCHED_UNVERIFIED else Result.DISPATCH_RESULT_UNKNOWN)
    }

    /** Used just before the initial watch, including its ledger reservation. No binding means no Join. */
    suspend fun <B:Any> join(binding:B?,stillBound:(B)->Boolean,watch:suspend (B)->Boolean):Boolean =
        binding?.takeIf(stillBound)?.let{watch(it)}==true
}
