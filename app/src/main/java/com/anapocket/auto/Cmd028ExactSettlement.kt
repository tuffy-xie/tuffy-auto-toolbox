package com.anapocket.auto

/** Classification alone is not permission to write a receipt or send the next viewing. */
internal object Cmd028ExactSettlement {
    enum class Route { HOLD, ORIGINAL_EXACT, QUOTA }
    fun bindRefresh(official:Int?,current:DailyAdInlineNavigation.Frame?):DailyAdInlineNavigation.Frame? =
        current?.takeIf{it.page==DailyAdInlineNavigation.Page.ADS&&official!=null&&it.count==official}
    /**
     * Optional evidence alongside the original stable reader. Missing or re-bound native samples
     * never alter the ordinary scalar result, and cannot be repaired by one later matching label.
     */
    class RefreshWitness(private val native:()->DailyAdInlineNavigation.Frame?){
        private var retired=false
        private var last:DailyAdInlineNavigation.Frame?=null
        private var verified:DailyAdInlineNavigation.Frame?=null
        private fun read():DailyAdInlineNavigation.Frame?=try{native()}
            catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
            catch(_:RuntimeException){null}
        private fun retire(){retired=true;last=null;verified=null}
        fun sample(scalar:Int?){
            if(retired)return
            val current=bindRefresh(scalar,read())?:run{retire();return}
            if(last?.let{!DailyAdInlineReview.sameWindow(it,current)}==true){retire();return}
            last=current
        }
        fun settled(scalar:Int){
            if(retired)return
            val stable=last
            if(stable==null||stable.count!=scalar||read()!=stable){retire();return}
            verified=stable
        }
        fun afterEvidence():DailyAdInlineNavigation.Frame?{
            val stable=verified?:return null
            if(retired||read()!=stable){retire();return null}
            return stable
        }
    }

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
