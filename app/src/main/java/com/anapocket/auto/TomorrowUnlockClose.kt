package com.anapocket.auto

/** Only the tomorrow CATEGORY UNLOCK loop. These counters describe this dispatch site, not all SDK actions.
 * A coordinate candidate cannot fall back to an ancestor/old node when its own live bounds check fails. */
internal class TomorrowUnlockClose {
    companion object {
        const val TITLE="ロックを解除しますか？"
        const val WATCH="動画を見てロックを解除"
        const val CANCEL="今はしない"
        fun exactPrompt(labels:List<String>)=listOf(TITLE,WATCH,CANCEL).all{copy->labels.count{it==copy}==1}
        /** A prior navigation selection never substitutes for the current painted category strip. */
        internal fun originalSelected(expected:Cat,tiles:List<TomorrowCategoryStart.Tile>)=
            tiles.singleOrNull{it.kind==TomorrowCategoryStart.Kind.SELECTED}?.cat==expected
        fun primaryPass(original:ReserveDay.Pass,current:ReserveDay.Pass?)=
            current===original&&original.manualUnit==null&&original.gridQuick==null&&original.gridContinue==null
    }
    class Checked(val width:Int,val height:Int,val tap:suspend ()->Boolean)
    private var stale=0;private var coordTrue=0;private var coordOther=0
    private var generalTrue=0;private var generalOther=0
    var adLikeSeen=false
        private set

    suspend fun candidate(observedOnly:Boolean,target:Checked?,click:suspend ()->Boolean){
        if(!observedOnly){if(click())generalTrue++ else generalOther++;return}
        if(target==null||target.width<=0||target.height<=0){stale++;return}
        // Ui.tap true is a gesture completion callback, not video dismissal or an official reward.
        if(target.tap())coordTrue++ else coordOther++ // false combines several kinds of refusal/cancellation/timeout
    }

    /** Same pre-existing return proof. Never use the dispatch counters as a substitute for native UI. */
    fun nativeDateReturn(inAd:Boolean,hasNativeDate:()->Boolean):Boolean{
        if(inAd){adLikeSeen=true;return false}
        return adLikeSeen&&hasNativeDate()
    }
    fun unreturned()=if(adLikeSeen)UnlockTap.STUCK else UnlockTap.NOT_DISPATCHED
    fun summary(outcome:UnlockTap,reason:String)="result=$outcome reason=$reason adLikeSeen=$adLikeSeen "+
        "observedInvalidSkipped=$stale coordGestureCompleted=$coordTrue coordUnconfirmed=$coordOther "+
        "generalCallTrue=$generalTrue generalUnconfirmed=$generalOther"
}
