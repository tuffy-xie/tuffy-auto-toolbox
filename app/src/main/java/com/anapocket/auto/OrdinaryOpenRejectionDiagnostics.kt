package com.anapocket.auto

/** Only tags/counts from the ordinary opener's existing exact proof. No card, window or coordinates are kept. */
internal object OrdinaryOpenRejectionDiagnostics {
    enum class Stage { INITIAL, FINAL_RECHECK }
    enum class Gate {
        SCOPE_NOT_LIVE, GENERATION_CHANGED, RESERVATION_ACTIVE, WRONG_NATIVE_ACTIVITY, FOCUSED_WINDOW_NOT_OWNED,
        TODAY_LIST_UNPROVEN, LIST_NOT_UNIQUE, VISIBLE_MODAL, TITLE_OR_DAY_NOT_UNIQUE, CARD_ITEM_UNPROVEN,
        CARD_PERIOD_NOT_UNIQUE, CONFLICTING_CARD_FIELD, CARD_ITEM_OUT_OF_SCOPE, CARD_DAY_MISMATCH, CARD_NOT_OWNED_BY_LIST,
        NO_EXACT_NATIVE_ACTION, MULTIPLE_NATIVE_ACTIONS, DIFFERENT_CLICKABLE_FIELD, EMPTY_BOUNDS,
        ACTION_DOES_NOT_CONTAIN_TITLE, ITEM_DOES_NOT_CONTAIN_ACTION, OUTSIDE_LIST_BOUNDS, EXACT_PROOF_CHANGED
    }
    data class Sample(val gate:Gate,val lists:Int=-1,val visibleTitles:Int=-1,val matchingTitles:Int=-1,
        val candidateActions:Int=-1,val clickableFields:Int=-1,val focusFailure:FocusedOwnedWindow.Failure?=null,
        val barBlock:NativeSystemBars.Block?=null) {
        fun fields(stage:Stage,cat:Cat):String {
            fun count(v:Int)=v.coerceIn(-1,31)
            return " check="+stage.name+" category="+cat.name+" reject="+gate.name+
                " list_nodes="+count(lists)+" visible_titles="+count(visibleTitles)+" title_candidates="+count(matchingTitles)+
                " candidate_actions="+count(candidateActions)+" clickable_fields="+count(clickableFields)+
                " focus_gate="+(focusFailure?.name?:"NOT_EVALUATED")+
                (barBlock?.let{" bar_check="+it.name}?:"")
        }
    }
    class Limit(private val perRun:Int=16,private val perReason:Int=2) {
        private var controller=""
        private var total=0
        private val counts=mutableMapOf<Triple<Stage,Cat,Gate>,Int>()
        @Synchronized fun allow(run:String,stage:Stage,cat:Cat,gate:Gate):Boolean {
            if(run.isBlank())return false
            if(controller!=run){controller=run;total=0;counts.clear()}
            if(total>=perRun)return false
            val key=Triple(stage,cat,gate)
            val used=counts[key]?:0
            if(used>=perReason)return false
            counts[key]=used+1;total++
            return true
        }
    }
    fun isPreInputRefusal(result:OrdinaryCardOpen.Result):Boolean =
        result==OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT||result==OrdinaryCardOpen.Result.FENCED_NO_INPUT
    val messages=Limit()
}
