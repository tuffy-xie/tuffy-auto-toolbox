package com.anapocket.auto

import org.json.JSONObject

/** Evidence from this reservation's original native receipt, never reconstructed from the terminal title. */
data class TomorrowReportOrigin(
    val day:String,val target:String,val owner:String,val child:String,val key:String,
    val mission:Long,val participation:Long,val originalStartedAt:Long
)

internal object TomorrowReportReconciliation {
    private fun nativeReceipt(row:JSONObject,ad:JSONObject,owner:String,day:String):OfficialChallengeIdentity?{
        if(!ad.optBoolean("confirmed")||ad.optString("state")!="REWARD_CONFIRMED"||
            ad.optString("dispatchPhase")!="DISPATCHED"||!ad.optBoolean("adDepartureObserved"))return null
        val bound=ad.optJSONObject("officialBinding")?:return null
        val exact=ad.optJSONObject("officialReceiptIdentity")?:return null
        if(bound.optString("controllerRun")!=owner||exact.optString("source")!=OfficialChallengeBinding.SOURCE||
            exact.optLong("observedAt")!=ad.optLong("receiptObservedAt")||
            exact.optLong("observedAt")<ad.optLong("startedAt")||TokyoDate.of(ad.optLong("startedAt"))!=day||TokyoDate.of(exact.optLong("observedAt"))!=day)return null
        return OfficialChallengeBinding.participation(row,ad)
    }
    fun origin(card:TomorrowCard,row:JSONObject?,day:String,target:String,owner:String,child:String):TomorrowReportOrigin?{
        row?:return null
        if(TomorrowReservePolicy.target(day)!=target||TomorrowReservePolicy.day(card.period)!=target)return null
        val regular=Cards.fromTitle(card.title)?.takeIf{it.cat==card.page}?:return null
        if(child.isBlank()||!row.optBoolean("joined")||row.optString("cat")!=card.page.name||
            row.optString("key")!=regular.key||!Cards.sameListTitle(row.optString("title"),card.title)||
            row.optString("date")!=target||row.optString("reserveRunDay")!=day||
            row.optString("reserveRun")!=owner||row.optString("reserveSource")!=ReserveDay.SOURCE||
            row.optString("runId")!=child)return null
        val first=row.optJSONArray("ads")?.optJSONObject(0)?:return null
        if(first.optInt("index")!=1||!first.optBoolean("initialJoin")||first.optString("runId")!=child)return null
        val identity=nativeReceipt(row,first,owner,day)?:return null
        return TomorrowReportOrigin(day,target,owner,child,regular.key,identity.missionId,identity.participationId?:return null,
            first.optLong("startedAt"))
    }
    fun finalBinding(card:TomorrowCard,row:JSONObject?,original:TomorrowReportOrigin):MaxBoostBinding?{
        row?:return null
        if(origin(card,row,original.day,original.target,original.owner,original.child)!=original)return null
        val ads=row.optJSONArray("ads")?:return null
        val last=ads.optJSONObject(ads.length()-1)?:return null
        val actual=nativeReceipt(row,last,original.owner,original.day)?:return null
        if(last.optBoolean("initialJoin")||last.optLong("startedAt")<=original.originalStartedAt||
            last.optJSONObject("officialBinding")?.optInt("boostBefore")!=4||
            actual.missionId!=original.mission||actual.participationId!=original.participation)return null
        // Same final confirmed attempt and the complete ad history are part of the MAX binding.
        return MaxBoostCompletionStore.fromRow(row,original.target)
    }

    fun reconcile(summary:TomorrowSummary,proved:(TomorrowCard,TomorrowReportOrigin)->Boolean):TomorrowSummary{
        val unique=summary.outcomes.groupingBy{it.card.page to it.id}.eachCount()
        val upgraded=mutableSetOf<Cat>()
        val out=summary.outcomes.map{o->
            val origin=o.origin
            if(o.result!="PARTIAL"||origin==null||origin.target!=summary.target||
                unique[o.card.page to o.id]!=1||!proved(o.card,origin))o
            else{
                upgraded+=o.card.page
                o.copy(result="RESERVED",reason="resumed_same_reservation_max_routed:boost=5")
            }
        }
        if(upgraded.isEmpty())return summary
        val pages=summary.pages.map{page->
            if(!summary.stoppedEarly&&page.cat in upgraded&&page.result=="PARTIAL"&&
                out.none{it.card.page==page.cat&&it.result in TomorrowSummary.UNSETTLED})page.copy(result="DONE") else page
        }
        return summary.copy(pages=pages,outcomes=out)
    }
}

