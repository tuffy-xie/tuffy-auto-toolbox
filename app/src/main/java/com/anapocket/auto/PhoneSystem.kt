package com.anapocket.auto

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.net.Uri
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/**
 * What differs between phone brands. Xiaomi keeps its observed Recents screen (com.miui.home) unchanged; every other phone
 * closes an app from the system's own app-info page, whose layout is far more alike between brands than Recents.
 */
object PhoneSystem {
    const val MIUI_HOME="com.miui.home"
    @Volatile private var miui:Boolean?=null
    /** Xiaomi's launcher draws Recents even when another launcher is the default, so its presence decides. */
    fun miuiRecents(ctx:Context):Boolean=miui?:runCatching{ctx.packageManager.getApplicationInfo(MIUI_HOME,0).enabled}.getOrDefault(false).also{miui=it}
    fun homePackage(ctx:Context):String?=ctx.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),0)?.activityInfo?.packageName
    fun homePackages(ctx:Context):Set<String> =if(miuiRecents(ctx))setOf(MIUI_HOME) else setOfNotNull(homePackage(ctx))
    fun appInfo(pkg:String)=Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$pkg"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    fun settingsPackage(ctx:Context):String=ctx.packageManager.resolveActivity(appInfo(ctx.packageName),0)?.activityInfo?.packageName?:"com.android.settings"
    /** Sends the first step of closing an app: Recents on Xiaomi, otherwise [open] (the app-info page). */
    fun beginClose(svc:AutoAccessibilityService,open:()->Unit):Boolean =
        if(miuiRecents(svc))svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) else {open();true}
    /** The window every later closing step must be sent over. */
    fun closerInFront(svc:AutoAccessibilityService):Boolean {
        val front=svc.rootInActiveWindow?.packageName?.toString()?:return false
        return if(miuiRecents(svc))front==MIUI_HOME else front==settingsPackage(svc)
    }
    fun stopped(ctx:Context,pkg:String)=runCatching{ctx.packageManager.getApplicationInfo(pkg,0).flags and ApplicationInfo.FLAG_STOPPED!=0}.getOrDefault(false)
}

/** One readable control of the app-info page or its dialog. */
data class StopNode(val text:String,val id:String,val clickable:Boolean,val enabled:Boolean,val left:Int,val top:Int,val right:Int,val bottom:Int,
    /** Index of the nearest clickable ancestor within three steps (itself included), or -1. */
    val clickTarget:Int=-1)

/**
 * Which control stops an app. The approach is SD Maid SE's (github.com/d4rken-org/sdmaid-se), written anew here: the labels are
 * read from the phone's own Settings app in its current language, the button is matched by its exact text, and Android 15's
 * separate label and button are joined by column.
 */
object AppInfoStopPolicy {
    val BUTTON_NAMES=listOf("force_stop","common_force_stop","finish_application","oplus_force_stop")
    val TITLE_NAMES=listOf("force_stop_dlg_title","force_stop_dlg_text")
    val OK_NAMES=listOf("dlg_ok","okay","oplus_force_stop")
    /** Used beside the phone's own texts, in case a brand renamed the resource. */
    val KNOWN_BUTTONS=setOf("強制停止","强行停止","强制停止","結束操作","结束运行","Force stop","FORCE STOP","Force Stop")
    private fun n(s:String)=s.trim().trimEnd('?','？')
    private fun matches(s:String,labels:Set<String>)=s.isNotBlank()&&labels.any{n(it).equals(n(s),true)}
    enum class Kind{CLICK,DISABLED,NONE}
    data class Choice(val kind:Kind,val index:Int=-1)
    /** The stop button on the page. Never another action of the row (uninstall, disable). */
    fun button(nodes:List<StopNode>,labels:Set<String>):Choice {
        val i=nodes.indices.filter{matches(nodes[it].text,labels)&&nodes[it].right>nodes[it].left}.let{a->a.firstOrNull{nodes[it].clickable}?:a.firstOrNull()}?:return Choice(Kind.NONE)
        val label=nodes[i]
        // The column rule takes only an unnamed box that holds no other wording, and only when exactly one fits.
        fun unnamed(c:StopNode)=(c.text.isBlank()||matches(c.text,labels))&&nodes.none{it.text.isNotBlank()&&!matches(it.text,labels)&&
            it.left>=c.left&&it.right<=c.right&&it.top>=c.top&&it.bottom<=c.bottom}
        val target=if(label.clickTarget>=0)label.clickTarget else nodes.indices.filter{val c=nodes[it]
            c.clickable&&unnamed(c)&&(c.left+c.right)/2 in label.left..label.right&&(label.left+label.right)/2 in c.left..c.right&&
                c.bottom>=label.top-3*(label.bottom-label.top)&&c.top<=label.bottom&&c.bottom-c.top<8*(label.bottom-label.top)}
            .singleOrNull()?:-1
        if(target<0)return Choice(Kind.DISABLED,i)
        return if(nodes[target].enabled&&label.enabled)Choice(Kind.CLICK,target) else Choice(Kind.DISABLED,target)
    }
    /**
     * The confirming button of the stop dialog, only while that dialog is what is shown: its title or message is there, or the
     * platform's positive button carries the stop verb (ColorOS shows no title). Any other question is left unanswered.
     */
    fun confirm(nodes:List<StopNode>,buttons:Set<String>,titles:Set<String>,oks:Set<String>):Int {
        val positive=nodes.indices.firstOrNull{nodes[it].id=="android:id/button1"&&nodes[it].clickable&&matches(nodes[it].text,oks+buttons)}
        val dialog=nodes.any{it.text.isNotBlank()&&(titles.any{t->n(t).equals(n(it.text),true)}||it.id=="android:id/alertTitle"&&buttons.any{b->it.text.contains(n(b),true)})}
        if(positive!=null&&(dialog||matches(nodes[positive].text,buttons)))return positive
        if(!dialog)return -1
        return nodes.indices.firstOrNull{nodes[it].clickable&&nodes[it].enabled&&matches(nodes[it].text,oks+buttons)}
            ?:nodes.indices.firstOrNull{!matches(nodes[it].text,titles)&&matches(nodes[it].text,oks)&&nodes[it].clickTarget>=0}?.let{nodes[it].clickTarget}?:-1
    }
}

/** Stops one app from the system's app-info page. Success is only the system's own "stopped" flag. */
object AppInfoStop {
    private fun texts(ctx:Context,settings:String,names:List<String>):Set<String> = runCatching{
        val r=ctx.packageManager.getResourcesForApplication(settings)
        names.mapNotNull{name->r.getIdentifier(name,"string",settings).takeIf{it!=0}?.let{runCatching{r.getString(it)}.getOrNull()}}.filter{it.isNotBlank()}.toSet()
    }.getOrDefault(emptySet())

    /** Returns the last stage reached; "STOPPED" is the only success. */
    suspend fun stop(svc:AutoAccessibilityService,pkg:String,appNames:Set<String>,safe:()->Boolean,act:(()->Unit)->Boolean):String {
        val settings=PhoneSystem.settingsPackage(svc)
        val buttons=texts(svc,settings,AppInfoStopPolicy.BUTTON_NAMES)+AppInfoStopPolicy.KNOWN_BUTTONS
        val titles=texts(svc,settings,AppInfoStopPolicy.TITLE_NAMES)
        val oks=texts(svc,settings,AppInfoStopPolicy.OK_NAMES)+setOf(svc.getString(android.R.string.ok))
        fun read():Pair<List<StopNode>,List<AccessibilityNodeInfo>>? {
            if(android.os.Build.VERSION.SDK_INT>=33)runCatching{svc.clearCache()}
            val root=svc.rootInActiveWindow?:return null
            if(root.packageName?.toString()!=settings)return null
            val raw=ArrayList<AccessibilityNodeInfo>();val parents=ArrayList<Int>()
            fun walk(x:AccessibilityNodeInfo?,parent:Int,depth:Int){if(x==null||depth>40||raw.size>=800)return
                val me=raw.size;raw.add(x);parents.add(parent);for(i in 0 until x.childCount)walk(x.getChild(i),me,depth+1)}
            walk(root,-1,0)
            val nodes=raw.mapIndexed{i,x->val b=Rect();x.getBoundsInScreen(b);var p=i;var steps=0
                while(p>=0&&!raw[p].isClickable&&steps<3){p=parents[p];steps++}
                val seen=x.isVisibleToUser
                StopNode(if(seen)(x.text?:x.contentDescription)?.toString().orEmpty() else "",x.viewIdResourceName.orEmpty(),seen&&x.isClickable,x.isEnabled,b.left,b.top,b.right,b.bottom,if(p>=0&&raw[p].isClickable&&raw[p].isVisibleToUser)p else -1)}
            return nodes to raw
        }
        var opened=false
        if(!safe()||!act{opened=runCatching{svc.startActivity(PhoneSystem.appInfo(pkg))}.isSuccess}||!opened)return "APP_INFO_NOT_SENT"
        var stage="APP_INFO_NOT_OBSERVED";var pressed=false;var disabled=0
        for(i in 0 until 40){
            delay(300);if(!safe())return "STOPPED_BY_CALLER"
            val (nodes,raw)=read()?:continue
            // The page must name this very app before anything on it is pressed.
            if(nodes.none{it.text.trim() in appNames})continue
            val c=AppInfoStopPolicy.button(nodes,buttons)
            stage="STOP_BUTTON_"+c.kind
            if(c.kind==AppInfoStopPolicy.Kind.DISABLED){if(PhoneSystem.stopped(svc,pkg))return "STOPPED";if(++disabled>=8)return stage}
            if(c.kind!=AppInfoStopPolicy.Kind.CLICK)continue
            var sent=false
            if(!act{sent=raw[c.index].performAction(AccessibilityNodeInfo.ACTION_CLICK)})return "STOP_NOT_SENT"
            if(sent){pressed=true;break}
        }
        if(!pressed)return stage
        stage="CONFIRMATION_NOT_OBSERVED";var confirmed=false
        for(i in 0 until 20){
            delay(300);if(!safe())return "STOPPED_BY_CALLER"
            if(PhoneSystem.stopped(svc,pkg))return "STOPPED" // a brand without a confirmation
            val (nodes,raw)=read()?:continue
            val k=AppInfoStopPolicy.confirm(nodes,buttons,titles,oks);if(k<0)continue
            var sent=false
            if(!act{sent=raw[k].performAction(AccessibilityNodeInfo.ACTION_CLICK)})return "CONFIRM_NOT_SENT"
            if(sent){confirmed=true;break}
        }
        if(!confirmed)return stage
        repeat(20){delay(250);if(PhoneSystem.stopped(svc,pkg))return "STOPPED"}
        return "STOP_NOT_CONFIRMED_BY_SYSTEM"
    }
}