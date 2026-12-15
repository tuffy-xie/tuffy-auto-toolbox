package com.anapocket.auto

/** Classification alone is not permission to write a receipt or send the next viewing. */
internal object Cmd028ExactSettlement {
    enum class Route { HOLD, ORIGINAL_EXACT, QUOTA }
    enum class Handoff { CONFIRMED, CHECK_STABLE_QUOTA, HOLD }
    fun handoff(proof:DailyAdInlineNavigation.Frame,current:DailyAdInlineNavigation.Frame?):Handoff{
        if(!DailyAdInlineReview.sameWindow(proof,current))return Handoff.HOLD
        val count=current?.count?:return Handoff.HOLD
        if(count==proof.count)return Handoff.CONFIRMED
        return if(count==DAILY_AD_LIMIT)Handoff.CHECK_STABLE_QUOTA else Handoff.HOLD
    }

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
