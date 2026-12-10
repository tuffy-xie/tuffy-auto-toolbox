package com.anapocket.auto

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/** Authority is one already-admitted original TM run, never an OS wake or a reward/receipt. */
internal object GridOriginalFront {
    data class Scene(val run:String,val window:Int,val seq:Long,val safety:Long)
    data class Ticket(val scene:Scene,val entry:()->Boolean,val ongoing:()->Boolean,val onBegin:()->Unit)
    fun clear(s:AutoAccessibilityService,w:Int):Boolean {
        val root=s.rootInActiveWindow?:return false
        if(root.windowId!=w||root.packageName?.toString()!=StartupPolicy.ANA||!root.isVisibleToUser)return false
        val r=android.graphics.Rect();root.getBoundsInScreen(r);if(r.isEmpty)return false
        val wins=s.windows
        val focus=wins.singleOrNull{it.id==w&&it.isFocused&&it.isActive&&it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION}?:return false
        return wins.none{it.id!=w&&(it.isFocused||it.isActive||it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD||
            it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY||
            it.layer>=focus.layer&&FixedHomeProbe.area(it,r)!=null)}
    }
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
        val nodes=u.activeNodes(pkg=StartupPolicy.ANA,foregroundOnly=true).filter{it.isVisibleToUser&&it.isEnabled&&it.windowId==v.window}
        fun labels(n:AccessibilityNodeInfo):Set<String>{
            val out=mutableSetOf<String>();var count=0
            fun visit(x:AccessibilityNodeInfo,depth:Int):Boolean{
                if(depth>4||++count>64||x.windowId!=v.window||x.packageName?.toString()!=StartupPolicy.ANA)return false
                if(!x.isVisibleToUser)return true
                val text=u.label(x).trim();if(text.isNotEmpty())out+=text
                for(i in 0 until x.childCount)if(!visit(x.getChild(i)?:return false,depth+1))return false
                return true
            }
            return if(visit(n,0))out else emptySet()
        }
        fun navigation(n:AccessibilityNodeInfo,label:String):AccessibilityNodeInfo?{
            if(u.label(n).trim()!=label)return null
            var x=n
            repeat(3){
                if(x.isClickable){
                    val parent=x.parent?:return null
                    val all=labels(parent)
                    val isTab=when(label){
                        "ためる"->"ホーム" in all&&"ためる" in all
                        "チャレンジ"->setOf("チャレンジ","歩数","広告視聴","レシート","アンケート","ボーナス").all{it in all}
                        "参加可能"->setOf("参加可能","参加中","履歴").all{it in all}
                        else->false}
                    return x.takeIf{isTab&&!it.isSelected&&labels(it)==setOf(label)&&it.isEnabled&&it.isVisibleToUser}
                };x=x.parent?:return null
            };return null
        }
        var sent=false
        for(label in listOf("チャレンジ","参加可能","ためる")){
            val n=nodes.singleOrNull{it.childCount==0&&u.label(it).trim()==label}?:continue
            val target=navigation(n,label)?:continue
            val serial=v.seq;val now=SystemClock.elapsedRealtime()
            if(!edge(s,v,owner)||!target.refresh()||!n.refresh()||navigation(n,label)!=target)return false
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
