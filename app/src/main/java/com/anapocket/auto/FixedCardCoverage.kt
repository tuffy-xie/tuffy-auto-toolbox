package com.anapocket.auto

/** Independently fingerprint the native reserve sheet and terminal inventory. Never one row for two cards. */
internal object FixedCardCoverage{
    fun key(target:String,page:Cat,card:ChallengeCard,period:String?):String?{
        val normalized=period?.let{Dist.normalize(it).trim()}?.takeIf{it.isNotEmpty()&&it.length<=180}?:return null
        if(TomorrowReservePolicy.day(normalized)!=target||card.cat!=page||card.title.isBlank()||card.meters==null||card.meters<=0)return null
        return DayReviewFacts.sha(listOf(target,page.name,card.key,normalized,card.meters.toString()).joinToString("\u001f"))
    }
    internal inline fun <T> optional(read:()->T):T?=try{read()}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:RuntimeException){null}
    fun nativeSheetKey(pass:ReserveDay.Pass,card:ChallengeCard,sheetDate:String?,labels:List<String>):String?{
        if(TomorrowReservePolicy.target(pass.runDay)!=pass.target||!ReserveDay.detailDate(sheetDate,labels,pass.target,pass))return null
        // Exactly one whole-day start; do not strip times or guess dates. Same-fragment mission is still required separately.
        return key(pass.target,card.cat,card,"明日から "+pass.target.replace('-','/'))
    }
    /** Crosswalk only the same opened ordinary daily card. Preserve the list's entire period fingerprint;
     * start/end must both be the target single calendar day, never erase a time or longer interval. */
    fun linkedListKey(pass:ReserveDay.Pass,card:ChallengeCard,opened:TomorrowCard?,sheetDate:String?,labels:List<String>):String?{
        if(opened==null||pass.manualUnit!=null&&pass.gridQuick==null||TomorrowReservePolicy.target(pass.runDay)!=pass.target||opened.page!=card.cat||
            Dist.normalize(opened.title).trim()!=Dist.normalize(card.title).trim()||Cards.fromTitle(opened.title)?.key!=card.key||
            !ReserveDay.listPeriod(opened.period,pass.target)||!ReserveDay.detailDate(sheetDate,labels,pass.target,pass))return null
        return key(pass.target,opened.page,card,opened.period)
    }
    fun paired(out:List<String?>,ledger:List<String?>):Boolean{
        if(out.any{it==null}||ledger.any{it==null}||out.size!=ledger.size)return false
        return out.size==out.distinct().size&&ledger.size==ledger.distinct().size&&out.toSet()==ledger.toSet()
    }
}
