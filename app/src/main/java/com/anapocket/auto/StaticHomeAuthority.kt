package com.anapocket.auto

/** Parses only ABI witnessed on the current primary-user handset. No historical or nested WM copy is a source. */
internal object StaticHomeAuthority {
    fun user(supported:Boolean,system:Boolean,foreground:Boolean,unlocked:Boolean,managed:Boolean)=supported&&system&&foreground&&unlocked&&!managed
    data class Activity(val token:String,val pkg:String,val cls:String,val task:String)
    data class Match(val activity:Activity,val windowToken:String)
    private const val cmp="([A-Za-z][A-Za-z0-9_.]*)/([.A-Za-z][A-Za-z0-9_.$]*)"
    private val focus=Regex("^mCurrentFocus=Window\\{([a-fA-F0-9]+) u0 "+cmp+"\\}$")
    private val activity=Regex("^(?:mFocusedApp|topResumedActivity)=ActivityRecord\\{([a-fA-F0-9]+) u0 "+cmp+" t([0-9]+)\\}$")
    private val display=Regex("^Display: mDisplayId=([0-9]+)(?:\\s.*)?$")
    private val stack=Regex("^Display #([0-9]+) \\(activities from top to bottom\\):$")
    private fun cls(pkg:String,s:String)=if(s.startsWith("."))pkg+s else s
    internal class Fields(val wm:Boolean){
        private var displays=0;private var topDisplay=0;private var focused=0;private var activitySeen=0;private var bad=false
        private var wmSec="";private var d=false;private var tokens=false;private var windows=false;private var trace=false;private var tail=false
        private var am=false;private var stackOpen=false;private var afterStack=false;private var task=false;private var nested=false;private var prev=""
        private var amHist=false
        var windowToken:String?=null;private set
        var focusPkg:String?=null;private set
        var focusName:String?=null;private set
        var record:Activity?=null;private set
        private fun row(source:String,ok:Boolean){
            val m=activity.matchEntire(source)
            if(!ok||++activitySeen!=1||m==null){bad=true;return}
            val v=m.groupValues;record=Activity(v[1],v[2],cls(v[2],v[3]),v[4])
        }
        fun line(input:String){
            val s=input.trim();val i=input.indexOfFirst{it!=' '};if(i<0)return
            if(s.contains("DUMP TIMEOUT")||s.startsWith("Permission Denial:")||s.startsWith("Can't find service:")||s.startsWith("DUMP OF SERVICE TIMED OUT")||s.startsWith("Exception occurred")){bad=true;return}
            if(wm){
                if(i==0&&s.startsWith("WINDOW MANAGER ")){
                    wmSec=s.substringBefore(" (").removeSuffix(":")
                    when(wmSec){
                        "WINDOW MANAGER DISPLAY CONTENTS"->{if(d||windows)bad=true;d=true}
                        "WINDOW MANAGER TOKENS"->{if(!d||tokens||focused!=1||activitySeen!=1)bad=true;tokens=true}
                        "WINDOW MANAGER WINDOWS"->{if(!tokens||windows)bad=true;windows=true}
                        "WINDOW MANAGER TRACE"->{if(!windows||trace||topDisplay!=1)bad=true;trace=true}
                    }
                    return
                }
                if(s.startsWith("Display: mDisplayId=")&&wmSec=="WINDOW MANAGER DISPLAY CONTENTS"){
                    if(i!=2||++displays!=1||display.matchEntire(s)?.groupValues?.get(1)!="0")bad=true;return
                }
                val displayScope=i==2&&wmSec=="WINDOW MANAGER DISPLAY CONTENTS"&&displays==1
                if(s.startsWith("mCurrentFocus=")){
                    val m=focus.matchEntire(s)
                    if(!displayScope||++focused!=1||m==null){bad=true;return}
                    windowToken=m.groupValues[1];focusPkg=m.groupValues[2];focusName=cls(m.groupValues[2],m.groupValues[3]);return
                }
                if(s.startsWith("mFocusedApp=")){row(s,displayScope);return}
                if(s.startsWith("mTopFocusedDisplayId=")){
                    if(i!=2||wmSec!="WINDOW MANAGER WINDOWS"||++topDisplay!=1||s!="mTopFocusedDisplayId=0")bad=true;return
                }
                if(wmSec=="WINDOW MANAGER CONSTANTS"&&i==2&&s.startsWith("system_gestures_excluded_by_pre_q_sticky_immersive="))tail=trace
            }else{
                if(i==0&&s.startsWith("ACTIVITY MANAGER ACTIVITIES")){if(am)bad=true;am=true;return}
                if(s.startsWith("Display #")){
                    if(!am||i!=0||++displays!=1||stack.matchEntire(s)?.groupValues?.get(1)!="0")bad=true
                    stackOpen=true;return
                }
                if(stackOpen&&i==0){
                    if(!s.startsWith("ActivityTaskSupervisor")){bad=true;return}
                    stackOpen=false;afterStack=true;return
                }
                if(s.startsWith("topResumedActivity="))row(s,stackOpen&&task&&nested&&i==6&&prev=="AWAKE")
                if(stackOpen){
                    if(i==2){task=s.startsWith("* Task{");nested=false}
                    if(i==4)nested=task&&s.startsWith("* Task{")
                    if(activitySeen==1&&i==6&&(s.startsWith("* Hist #")||s.startsWith("Hist #")))amHist=true
                    prev=if(i==6&&s=="isSleeping=false")"AWAKE" else ""
                }
            }
        }
        fun valid()=!bad&&displays==1&&activitySeen==1&&if(wm)d&&tokens&&windows&&trace&&tail&&topDisplay==1&&focused==1 else am&&afterStack&&amHist
    }
    fun agree(w:Fields,a:Fields,pkg:String,klass:String):Match?{
        if(!w.wm||a.wm||!w.valid()||!a.valid())return null
        val r=a.record?:return null
        if(r!=w.record||r.pkg!=pkg||r.cls!=klass||w.focusPkg!=pkg||w.focusName!=klass)return null
        return Match(r,w.windowToken?:return null)
    }
}
