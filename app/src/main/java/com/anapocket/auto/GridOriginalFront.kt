package com.anapocket.auto

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/** Authority is one already-admitted original TM run, never an OS wake or a reward/receipt. */
internal object GridOriginalFront {
    data class Scene(val run:String,val window:Int,val seq:Long,val safety:Long)
    data class Ticket(val scene:Scene,val entry:()->Boolean,val ongoing:()->Boolean,val onBegin:()->Unit)
    fun clear(s:AutoAccessibilityService,w:Int):Boolean=FocusedOwnedWindow.window(s,StartupPolicy.ANA)==w
    fun shape(s:AutoAccessibilityService):Int?=ManualTomorrow.navigationFrame(s)?.takeIf{clear(s,it)}
    fun page(s:AutoAccessibilityService):Boolean=(ManualTomorrow.nativeShape(s,true)?:ManualTomorrow.navigationFrame(s))?.let{clear(s,it)}==true
    fun edge(s:AutoAccessibilityService,v:Scene?,owner:()->Boolean):Boolean{
        if(v==null||!owner()||s.observedGridRun!=v.run||s.fixedEventSeq.get()!=v.seq||AccountSafetyStore.changeSerial!=v.safety)return false
        return shape(s)==v.window&&owner()&&s.fixedEventSeq.get()==v.seq&&AccountSafetyStore.changeSerial==v.safety
    }
    suspend fun prepare(s:AutoAccessibilityService,run:String,owner:()->Boolean):Scene?{
        if(!owner())return null
        FixedSweepWake.wake(s,owner)?.let{Logger.i("TOMORROW","grid_no_start "+it);return null}
        if(shape(s)==null){
            val reason=FixedHomeGate.enter(object:FixedHomeGate.Port{
                override fun current()=owner()
                override fun quick()=owner()
                override fun observe()=FixedHomeProbe.observe(s)
                override fun edge(result:FixedHomeGate.Result)=FixedHomeProbe.edge(s,result)
                override suspend fun pause(){delay(300)}
                override fun open(probe:()->FixedHomeGate.Result?,last:(FixedHomeGate.Result)->Boolean)=ManualTomorrow.launchFixedFromHome(s,owner,probe,last)
            })
            if(reason!=FixedHomeGate.Why.READY){Logger.i("TOMORROW","grid_no_start native_"+reason.name);return null}
        }
        repeat(20){
            if(!owner())return null
            val seq=s.fixedEventSeq.get();val w=shape(s)
            if(w!=null){val a=Scene(run,w,seq,AccountSafetyStore.changeSerial);delay(180);if(edge(s,a,owner))return a}
            delay(180)
        }
        return null
    }
    /** Verify only an existing neutral original navigation control; never use coordinate, Back, dismiss, ad or purchase. */
    suspend fun enter(s:AutoAccessibilityService,v:Scene,owner:()->Boolean):Boolean{
        if(!edge(s,v,owner))return false
        val u=Ui(s)
        var sent=false
        for(label in listOf("チャレンジ","参加可能","ためる")){
            val target=NativeEarnNavigation.read(u,v.window,label)?:continue
            val serial=v.seq;val now=SystemClock.elapsedRealtime()
            if(!edge(s,v,owner)||!target.refresh()||NativeEarnNavigation.read(u,v.window,label)!=target)return false
            // Slow tree sampling/indexing is done above. STOP and an account-risk change cannot pass this edge.
            sent=synchronized(ReliableLedger){synchronized(AccountSafetyStore){
                owner()&&s.observedGridRun==v.run&&serial==s.fixedEventSeq.get()&&AccountSafetyStore.changeSerial==v.safety&&
                    SystemClock.elapsedRealtime()-now in 0..500L&&target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }};break
        }
        if(!sent)return false
        Logger.i("TOMORROW","grid_neutral_navigation_dispatched not_a_reservation_receipt")
        repeat(18){if(!owner())return false;delay(200);if(shape(s)==v.window){val a=s.fixedEventSeq.get();delay(180);if(shape(s)==v.window&&a==s.fixedEventSeq.get()&&owner())return true}}
        return false
    }
}
