package com.anapocket.auto

/** Only foreground evidence for an already admitted fixed sweep. Contains no wake, ticket, reward, tap or unlock authority. */
internal object FixedHomeGate {
    enum class Why{READY,SCREEN_OFF,KEYGUARD,CREDENTIAL_LOCK,ROOT_MISSING,DEFAULT_HOME_UNKNOWN,EXTERNAL_FOREGROUND,
        SYSTEM_TRANSITION,ANA_NOT_NEUTRAL,FOCUS_NOT_UNIQUE,INPUT_METHOD,ACCESSIBILITY_OVERLAY,OTHER_APP_ABOVE,
        SYSTEM_BLOCKS_WORKSPACE,OVERLAP_UNKNOWN,HOME_EVENT_MISSING,HOME_COMPONENT_MISMATCH,WORKSPACE_MISSING,
        RECENTS_FOLDER_OR_DRAWER,TREE_UNVERIFIED,TREE_REFRESH_FAILED,TREE_CHILD_MISSING,TREE_WINDOW_CHANGED,TREE_FOREIGN_VISIBLE,TREE_EDITABLE_VISIBLE,
        TREE_NODE_LIMIT,TREE_DEPTH_LIMIT,PROBE_API_UNAVAILABLE,CHANGED,SAMPLE_EXPIRED,OWNER_LOST,LAUNCH_REFUSED,STATIC_HOME_SOURCE_UNVERIFIED,STATIC_HOME_EVENT_CONFLICT,STATIC_HOME_PERMISSION_OR_PROFILE,STATIC_HOME_OS_TIMEOUT,STATIC_HOME_WM_INCOMPLETE,STATIC_HOME_ATM_INCOMPLETE,STATIC_HOME_OS_MISMATCH,
        WIDGET_SCOPE_UNKNOWN,WIDGET_ANCESTOR_UNPROVEN,WIDGET_ANCESTOR_INTERACTIVE,WIDGET_HOST_INTERACTIVE,WIDGET_GEOMETRY_UNPROVEN,WIDGET_SOURCE_CHANGED,
        WIDGET_CHILD_INTERACTIVE,WIDGET_UNKNOWN_ACTION,WIDGET_CLASS_UNPROVEN,WIDGET_TREE_INCOMPLETE,WIDGET_OVER_BUDGET,WIDGET_SECOND_BRANCH}
    data class Key(val window:Int,val epoch:Long,val pkg:String,val component:String,val legacy:Boolean=false,val system:StaticHomeAuthority.Match?=null,
        val widget:HostedWorkspaceView.Shape?=null,val widgetSystem:StaticHomeAuthority.Match?=null)
    data class Edge(val seq:Long,val at:Long)
    data class Result(val why:Why,val key:Key?=null,val edge:Edge?=null)
    data class Facts(val window:Int,val root:String,val defaultPkg:String?,val defaultClass:String?,val nativeEvent:String?,
                     val epoch:Long,val ids:Set<String>,val exclusive:Boolean,val obstruction:Why?,val legacy:Boolean=false,val system:StaticHomeAuthority.Match?=null)
    fun classify(f:Facts):Result{
        val dp=f.defaultPkg;val dc=f.defaultClass
        if(dp.isNullOrEmpty()||dc.isNullOrEmpty())return Result(Why.DEFAULT_HOME_UNKNOWN)
        if(f.root!=dp)return Result(when(f.root){StartupPolicy.ANA->Why.ANA_NOT_NEUTRAL;"android","com.android.systemui"->Why.SYSTEM_TRANSITION;else->Why.EXTERNAL_FOREGROUND})
        if(f.window<0||!f.exclusive)return Result(Why.FOCUS_NOT_UNIQUE)
        f.obstruction?.let{return Result(it)}
        val sys=f.system
        if(sys!=null&&(f.nativeEvent!=null||f.legacy||dp!="com.miui.home"||dc!="com.miui.home.launcher.Launcher"||
           sys.activity.pkg!=dp||sys.activity.cls!=dc))return Result(Why.HOME_COMPONENT_MISMATCH)
        val activity=f.nativeEvent?:sys?.activity?.cls?:return Result(Why.HOME_EVENT_MISSING)
        if(activity!=dc)return Result(Why.HOME_COMPONENT_MISMATCH)
        // Reuse only the neutral real HOME fact, not the old advertisement relaunch ticket or its state machine.
        if(f.ids.any{val r=it.lowercase();r.contains("recents")||r.contains("overview")||r.contains("folder_content")||r.contains("all_apps")})
            return Result(Why.RECENTS_FOLDER_OR_DRAWER)
        if(f.legacy){
            // An existing D4-positive other launcher still needs its exact global activity+window AND demonstrably neutral workspace.
            if(f.root=="com.miui.home"||f.root+":id/workspace" !in f.ids)return Result(Why.WORKSPACE_MISSING)
        }else if(!NativeDailyLaunch.launcherHome(f.root,dp,activity,f.ids))return Result(Why.WORKSPACE_MISSING)
        return Result(Why.READY,Key(f.window,f.epoch,dp,dc,f.legacy,sys))
    }
    fun bindHosted(base:Result,h:HostedWorkspaceView.Shape?,os:StaticHomeAuthority.Match?):Result{
        if(h==null||base.key==null)return base
        val k=base.key
        if(os==null||h.window!=k.window||k.legacy||k.pkg!="com.miui.home"||k.component!="com.miui.home.launcher.Launcher"||
            os.activity.pkg!=k.pkg||os.activity.cls!=k.component||k.system!=null&&k.system!=os)
            return Result(Why.STATIC_HOME_SOURCE_UNVERIFIED)
        return base.copy(key=k.copy(widget=h,widgetSystem=os))
    }
    fun source(r:Result):String?=r.key?.let{if(it.widget!=null)"hosted_workspace_system_pair" else if(it.system!=null)"system_focused_home" else "exact_home_event"}
    fun screen(interactive:Boolean,locked:Boolean,secure:Boolean):Why?=when{
        !interactive->Why.SCREEN_OFF;locked&&secure->Why.CREDENTIAL_LOCK;locked->Why.KEYGUARD;else->null}
    enum class Layer{SYSTEM,APP,IME,A11Y,OTHER}
    fun obstruction(kind:Layer,focusedOrActive:Boolean,above:Boolean,overlap:Boolean?,visible:Boolean?):Why?=when{
        kind==Layer.IME->Why.INPUT_METHOD;kind==Layer.A11Y->Why.ACCESSIBILITY_OVERLAY
        focusedOrActive->Why.FOCUS_NOT_UNIQUE
        !above->null
        kind==Layer.APP->Why.OTHER_APP_ABOVE
        overlap==false->null
        overlap!=true||visible!=true->Why.OVERLAP_UNKNOWN
        else->Why.SYSTEM_BLOCKS_WORKSPACE
    }
    fun finalEdge(e:Edge?,seq:Long,now:Long,sourceLive:Boolean):Why?=when{
        e==null||!sourceLive||e.seq!=seq->Why.CHANGED
        now-e.at !in 0..500L->Why.SAMPLE_EXPIRED
        else->null
    }
    interface Port {fun current():Boolean;fun quick():Boolean;fun edge(result:Result):Why?;fun observe():Result;suspend fun pause();fun open(probe:()->Result?,last:(Result)->Boolean):Boolean}
    suspend fun enter(p:Port):Why{
        if(!p.current())return Why.OWNER_LOST
        val a=p.observe();val k=a.key?:return a.why
        p.pause()
        if(!p.current())return Why.OWNER_LOST
        val b=p.observe();if(b.key!=k)return if(b.key==null)b.why else Why.CHANGED
        if(!p.current())return Why.OWNER_LOST
        var refused=Why.LAUNCH_REFUSED
        return if(p.open({
            val v=p.observe()
            when{v.key==null->{refused=v.why;null};v.key!=k->{refused=Why.CHANGED;null};else->v}
        },{v->
            // The final system read/remote tree walk has finished. Under STOP+safety locks only fast reads remain.
            refused=if(!p.quick())Why.OWNER_LOST else p.edge(v)?:Why.LAUNCH_REFUSED
            refused==Why.LAUNCH_REFUSED
        }))Why.READY else refused
    }
}
/** Used by production and the STOP/safety concurrency tests. Never put capture or slow settings reads inside either lock. */
internal object FixedHomeCommit {
    fun <T:Any> run(stopLatch:Any,safetyLatch:Any,probe:()->T?,last:(T)->Boolean,send:()->Boolean):Boolean{
        val frozen=probe()?:return false
        return synchronized(stopLatch){synchronized(safetyLatch){last(frozen)&&send()}}
    }
}
