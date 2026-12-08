package com.anapocket.auto

/** Never a refreshed quota, receipt, review or permission for another ad. */
internal object VisibleDailyCounter {
    const val TAB="広告視聴"
    const val TITLE="毎日25回視聴可能！"
    const val TEXT="android.widget.TextView"
    const val SCROLL="android.widget.ScrollView"
    const val HOME="us.ana_pocket.ANAPocket.views.home.HomeActivity"
    private val count=Regex("(0|[1-9]|1[0-9]|2[0-5])/25")
    data class Label(val text:String,val type:String,val clickable:Boolean,val parent:Int?)
    data class Frame(val window:Int,val value:Int)
    data class Observation(val observed:Int,val relation:String)
    fun candidate(a:AdAttempt?,date:String):Boolean = a!=null&&a.date==date&&a.terminal&&
        a.state==AdState.UNCONFIRMED&&!a.completed&&!a.rewardConfirmed&&!a.adDepartureObserved&&
        a.dispatchPhase=="DISPATCHED"&&a.officialBefore in 0..24&&
        a.failureReason in setOf("ad_timeout_95s",AdSignals.NATIVE_LOADING_TIMEOUT)
    /** Parent indices refer to the same captured tree, not fixed positions. */
    fun parse(labels:List<Label>):Int? {
        fun text(n:Label)=n.type==TEXT&&!n.clickable
        val tab=labels.singleOrNull{it.text==TAB}?:return null
        if(!text(tab)||labels.getOrNull(tab.parent?:return null)?.type!="android.view.View")return null
        val title=labels.singleOrNull{it.text==TITLE}?:return null
        val n=labels.singleOrNull{count.matches(it.text)}?:return null
        if(!text(title)||!text(n)||title.parent!=n.parent||labels.getOrNull(n.parent?:return null)?.type!=SCROLL)return null
        return n.text.substringBefore('/').toInt()
    }
    /** The port has no input or business-store capability. A miss is not retried. */
    suspend fun observe(before:Int,frame:()->Frame?,now:()->Long,pause:suspend ()->Unit,emit:(Observation)->Unit) {
        if(before !in 0..24)return
        val first=frame()?:return
        if(first.window<0||first.value !in 0..25)return
        val baseline=DailyAdBaseline()
        val start=now()
        baseline.observe(start,first.value,true)
        repeat(3){
            pause()
            val sample=frame()?:return
            if(sample!=first)return
            val at=now()
            if(at<start||at-start>4500L)return
            val v=baseline.observe(at,sample.value,true)
            if(v!=null)emit(Observation(v,when{v<before->"regressed";v==before->"unchanged";else->"advanced_unattributed"}))
        }
    }
}
