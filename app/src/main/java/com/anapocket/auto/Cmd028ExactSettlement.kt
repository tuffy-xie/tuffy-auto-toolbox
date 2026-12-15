package com.anapocket.auto

/** Classification alone is not permission to write a receipt or send the next viewing. */
internal object Cmd028ExactSettlement {
    enum class Route { HOLD, ORIGINAL_EXACT, QUOTA }
    fun bindRefresh(official:Int?,current:DailyAdInlineNavigation.Frame?):DailyAdInlineNavigation.Frame? =
        current?.takeIf{it.page==DailyAdInlineNavigation.Page.ADS&&official!=null&&it.count==official}
    enum class Handoff { CONFIRMED, CHECK_STABLE_QUOTA, HOLD }
    fun handoff(proof:DailyAdInlineNavigation.Frame,current:DailyAdInlineNavigation.Frame?):Handoff{
        if(!DailyAdInlineReview.sameWindow(proof,current))return Handoff.HOLD
        val count=current?.count?:return Handoff.HOLD
        if(count==proof.count)return Handoff.CONFIRMED
        return if(count==DAILY_AD_LIMIT)Handoff.CHECK_STABLE_QUOTA else Handoff.HOLD
    }

    /** Caller must first hold stable same-window proof. A final drift revokes publication. */
    fun quotaFrame(proof:DailyAdInlineNavigation.Frame,current:DailyAdInlineNavigation.Frame?) =
        current?.takeIf{it.count==DAILY_AD_LIMIT&&DailyAdInlineReview.sameWindow(proof,it)}

    /** Invoked only by the bounded passive path, with the same lock used by requestStop. */
    fun commit(stopped:()->Boolean,stillBound:()->Boolean,save:()->Boolean):Boolean =
        synchronized(ReliableLedger){!stopped()&&stillBound()&&!stopped()&&save()}
    fun classify(baseline:Int,native:Int):Route=when{
        baseline !in 0 until DAILY_AD_LIMIT->Route.HOLD
        native==DAILY_AD_LIMIT->Route.QUOTA
        native==baseline+1->Route.ORIGINAL_EXACT
        else->Route.HOLD
    }
}
