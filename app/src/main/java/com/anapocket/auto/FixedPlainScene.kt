package com.anapocket.auto
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
/** RAM-only continuation for one sheet opened by an FX. Never adopted after process restart/user input. */
internal object FixedPlainScene{
    data class Stamp(val svc:AutoAccessibilityService,val original:String,val date:String,val key:String,val mission:Long,val window:Int,val until:Long)
    private var mark:Stamp?=null
    @Synchronized fun remember(s:AutoAccessibilityService,run:String,day:String,key:String,m:Long,w:Int){
        if(m>0&&w>=0&&AutoAccessibilityService.currentRunId==run)mark=Stamp(s,run,day,key,m,w,SystemClock.elapsedRealtime()+3*60*60_000L)
    }
    @Synchronized fun clear(){mark=null}
    @Synchronized fun matches(s:AutoAccessibilityService,d:FixedPlainGuard.Debt,day:String,w:Int):Boolean{
        val m=mark?:return false
        return m.svc===s&&m.original==d.run&&m.date==day&&m.key==d.key&&m.mission==d.mission&&m.window==w&&SystemClock.elapsedRealtime()<=m.until
    }
    @Synchronized fun event(s:AutoAccessibilityService,event:AccessibilityEvent){
        val m=mark?:return
        if(m.svc!==s||event.packageName?.toString()!=StartupPolicy.ANA||event.windowId!=m.window||
            event.eventType in setOf(AccessibilityEvent.TYPE_VIEW_CLICKED,AccessibilityEvent.TYPE_VIEW_SCROLLED,
                AccessibilityEvent.TYPE_VIEW_FOCUSED,AccessibilityEvent.TYPE_TOUCH_INTERACTION_START))mark=null
    }
}
