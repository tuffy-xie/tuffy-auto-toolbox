package com.anapocket.auto

import kotlinx.coroutines.delay

/** Read-only interval following one accepted list action. No action or navigation port. */
internal object OrdinaryPanelSettlement {
    enum class Stop { OWNER_OR_CLOCK, FOCUS, FOCUS_GAP, WINDOW_CHANGED, SURFACE, TRANSITION, FIELDS, UNSTABLE, FINAL_READ }
    data class Focus(val window:Int?,val failure:FocusedOwnedWindow.Failure?=null,val passiveSystemGap:Boolean=false)
    private fun Focus.openingGap()=window==null&&passiveSystemGap&&failure==FocusedOwnedWindow.Failure.SYSTEM_OVERLAP
    fun transient(f:FocusedOwnedWindow.Failure?)=when(f){
        FocusedOwnedWindow.Failure.NO_ROOT,FocusedOwnedWindow.Failure.ROOT_NOT_VISIBLE,
        FocusedOwnedWindow.Failure.FOCUS_WINDOW_NOT_OWNED->true
        else->false
    }

    suspend fun <D:Any,P:Any> await(
        frames:Int, live:()->Boolean, focus:()->Focus, noForeignSurface:()->Boolean,
        read:((Stop)->Unit,((Focus)->Unit)?)->D?, windowOf:(D)->Int, bind:suspend (D)->P?,
        stopped:(Stop,FocusedOwnedWindow.Failure?)->Unit, pause:suspend ()->Unit={delay(300L)}
    ):P? {
        var previous:D?=null
        var panel:Int?=null
        var gaps=0
        var beforeRead=true
        var last=Stop.SURFACE
        var lastFocus:FocusedOwnedWindow.Failure?=null
        fun end(reason:Stop):P? {stopped(reason,lastFocus);return null}
        fun check(f:Focus):Stop? {
            lastFocus=f.failure
            if(f.window==null){
                // Only before the first detail read. A covered frame is never evidence or input authority.
                val openingGap=beforeRead&&f.openingGap()
                if((!openingGap&&!transient(f.failure))||gaps>=2||!noForeignSurface())return Stop.FOCUS
                previous=null
                gaps++
                last=Stop.FOCUS_GAP
            }else if(panel!=null&&panel!=f.window)return Stop.WINDOW_CHANGED
            return null
        }
        repeat(frames){i->
            if(!live())return end(Stop.OWNER_OR_CLOCK)
            val f=focus()
            check(f)?.let{return end(it)}
            if(f.window!=null){
                var early:Focus?=null
                var rejection:Stop?=null
                val detail=read({rejection=it},if(beforeRead){{early=it}}else null)
                beforeRead=false
                last=rejection?:Stop.SURFACE
                if(detail==null){
                    previous=null
                }else if(windowOf(detail)!=f.window){
                    if(panel!=null)return end(Stop.WINDOW_CHANGED)
                    previous=null
                    last=Stop.UNSTABLE
                }else{
                    panel=f.window
                    last=Stop.UNSTABLE
                    if(detail==previous){
                        if(!live())return end(Stop.OWNER_OR_CLOCK)
                        bind(detail)?.let{return it}
                        // The third read was invalidated. Discard both snapshots before observing again.
                        last=Stop.FINAL_READ
                        previous=null
                    }else previous=detail
                }
                if(previous==null){
                    if(!live())return end(Stop.OWNER_OR_CLOCK)
                    val post=focus()
                    // One gap, only when both the pre-field surface and its immediate recheck prove it.
                    beforeRead=detail==null&&rejection==null&&early?.openingGap()==true&&post.openingGap()
                    check(post)?.let{return end(it)}
                }
            }
            if(i+1<frames)pause()
        }
        return end(last)
    }
}
