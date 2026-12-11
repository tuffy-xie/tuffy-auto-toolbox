package com.anapocket.auto

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/** Observe/restore one original ANA Recents card. This isn't task deletion, a receipt or a new viewing. */
object AdTaskReturn {
    private const val LAUNCHER=NativeRecentsSurface.LAUNCHER
    enum class Outcome{RESTORED,ABSENT,FAILED}
    private data class EmptyFrame(val window:Int,val container:AccessibilityNodeInfo,val bounds:Rect)
    private data class Frame(val window:Int,val container:AccessibilityNodeInfo,val cards:List<AccessibilityNodeInfo>,
        val nodes:List<AccessibilityNodeInfo>,val nativeRoles:List<String>?,val empty:EmptyFrame?)
    private data class Result(val state:Outcome,val empty:EmptyFrame?=null)

    suspend fun restore(svc:AutoAccessibilityService,date:String,run:String,mayNavigate:()->Boolean={true}):Boolean=
        returnOwned(svc,date,run,allowLaunchIfEmpty=false,mayNavigate=mayNavigate)
    suspend fun restoreOrRelaunchIfGone(svc:AutoAccessibilityService,date:String,run:String,mayNavigate:()->Boolean={true}):Boolean=
        returnOwned(svc,date,run,allowLaunchIfEmpty=true,mayNavigate=mayNavigate)

    private suspend fun returnOwned(svc:AutoAccessibilityService,date:String,run:String,allowLaunchIfEmpty:Boolean,
        mayNavigate:()->Boolean={true}):Boolean {
        val ui=Ui(svc)
        val controller=AutoAccessibilityService.currentRunId
        val owner=CheckinRuntime.ownership.owner()?:return false
        val risk=AccountSafetyStore.changeSerial
        fun live()=mayNavigate()&&!RewardClaimPolicy.nativeRetained(svc,date)&&AutoAccessibilityService.instance===svc&&AutoAccessibilityService.isRunning&&
            !AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&AccountSafetyStore.pending(svc)==null&&
            AccountSafetyStore.changeSerial==risk&&NativeDailyLaunchRecovery.awakeUnlocked(svc)&&
            owner.app=="ANA"&&owner.run==controller&&AutoAccessibilityService.currentRunId==controller&&
            CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())
        fun nativeAna():Boolean {
            val w=FocusedOwnedWindow.window(svc,StartupPolicy.ANA)?:return false
            val (cls,ownerPkg,id)=AutoAccessibilityService.foregroundStamp
            return w==id&&ownerPkg==StartupPolicy.ANA&&
                (MaxBoostDialogPolicy.nativeHost(cls)||AdSdkWindows.contains(cls))&&live()
        }
        fun recents():Frame? {
            ui.refreshCache()
            val v=NativeRecentsSurface.current(svc,ui)?:return null
            val cards=v.observed.filter{v.contains(it)&&AdTaskReturnPolicy.observedAnaNavigationCard(it.contentDescription?.toString().orEmpty())}
            val complete=NativeRecentsSurface.nativeCardLabels(v)
            val trueEmpty=complete?.isEmpty()==true&&AdTaskReturnPolicy.emptyFrame(
                v.observed.any{AdTaskReturnPolicy.cardRole(it.contentDescription?.toString().orEmpty())||
                    v.contains(it)&&it.isClickable&&!it.contentDescription.isNullOrBlank()},
                v.observed.filter{it.className?.toString()=="android.widget.TextView"&&!it.isClickable&&v.contains(it)}.map{ui.label(it)},
                v.observed.map{ui.label(it)})
            val bounds=Rect().also{v.container.getBoundsInScreen(it)}
            val empty=if(trueEmpty&&cards.isEmpty()&&!bounds.isEmpty)EmptyFrame(v.window,v.container,bounds) else null
            return Frame(v.window,v.container,cards,v.observed,complete,empty)
        }
        fun action(block:()->Boolean):Boolean=synchronized(ReliableLedger){synchronized(AccountSafetyStore) riskEdge@{
            if(!live())return@riskEdge false
            var sent=false
            val admitted=CheckinRuntime.ownership.action(owner,SystemClock.elapsedRealtime(),false){if(live())sent=block()}
            admitted&&sent
        }}
        fun allowedStartingSurface():Boolean {
            val home=FocusedOwnedWindow.window(svc,LAUNCHER)
            if(home!=null){
                val (activity,homePkg,window)=AutoAccessibilityService.foregroundStamp
                val ids=ui.activeNodes(pkg=LAUNCHER,foregroundOnly=true).filter{it.windowId==home&&it.isVisibleToUser}
                    .mapNotNull{it.viewIdResourceName}.toSet()
                return homePkg==LAUNCHER&&home==window&&FocusedOwnedWindow.window(svc,LAUNCHER)==home&&
                    NativeDailyLaunch.launcherHome(LAUNCHER,LAUNCHER,activity,ids)
            }
            val own=FocusedOwnedWindow.window(svc,svc.packageName)?:return false
            return AutoAccessibilityService.foregroundStamp==Triple(MainActivity::class.java.name,svc.packageName,own)
        }
        if(!live())return false
        if(nativeAna())return true
        if(!AccountSafety.authorize(svc,"original_ana_task_return"))return false
        if(recents()==null&&(!allowedStartingSurface()||!ManagedCleanupPolicy.openOnOriginalSurface({block->action{block();true}},::allowedStartingSurface){
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            }))return false
        fun signature(f:Frame) = OpaqueRecoveryPolicy.treeDigest(f.nodes.filter{it.isClickable}
            .joinToString("|"){n->n.contentDescription?.toString().orEmpty()+Rect().also{n.getBoundsInScreen(it)}})
        suspend fun horizontal(f:Frame,direction:Int,anchor:AccessibilityNodeInfo?):Boolean {
            val area=Rect().also{f.container.getBoundsInScreen(it)}
            val cl=svc.resources.displayMetrics
            if(area.width()<cl.widthPixels*.8||area.height()<cl.heightPixels*.4)return false
            val key=signature(f)
            val y=area.centerY().coerceIn(cl.heightPixels/3,cl.heightPixels*2/3)
            val x=if(direction==1)cl.widthPixels/4 else cl.widthPixels*3/4
            return ui.swipe(x,y,cl.widthPixels-x,y,350){send->
                action {
                    val fresh=recents()
                    fresh?.window==f.window&&fresh.container==f.container&&signature(fresh)==key&&
                         fresh.nativeRoles!=null&&fresh.nativeRoles==f.nativeRoles&&
                        Rect().also{fresh.container.getBoundsInScreen(it)}==area&&
                        (if(anchor==null)fresh.cards.isEmpty() else fresh.cards.singleOrNull()==anchor)&&live()&&send()
                }
            }
        }
        suspend fun navigate():Result {
            var searches=0;var partialMoves=0;var previous:String?=null
            repeat(ManagedCleanupPolicy.RECENTS_POLLS){
                if(!live())return Result(Outcome.FAILED)
                delay(300)
                val f=recents()?:return@repeat
                val roles=f.nativeRoles?:return@repeat
                if(f.cards.size>1||roles.count(AdTaskReturnPolicy::possibleAnaCard)>1)return Result(Outcome.FAILED)
                val node=f.cards.singleOrNull()
                if(node==null){
                    val empty=f.empty
                    if(empty!=null){
                        delay(350)
                        val two=recents()
                        if(AdTaskReturnPolicy.verifiedEmptyEdge(live(),f.window,two?.window,true,two?.empty==empty))
                            return Result(Outcome.ABSENT,empty)
                        return Result(Outcome.FAILED)
                    }
                    val current=signature(f)
                    if(f.nodes.none{it.isClickable&&!it.contentDescription.isNullOrBlank()})return@repeat
                    if(current==previous||!AdTaskReturnPolicy.maySearch(true,f.cards.size,searches,live()))return Result(Outcome.FAILED)
                    previous=current;searches++
                    if(!horizontal(f,1,null))return Result(Outcome.FAILED)
                    delay(650);return@repeat
                }
                val bounds=Rect();node.getBoundsInScreen(bounds)
                val w=svc.resources.displayMetrics.widthPixels
                if(bounds.width()<w*.45||bounds.left<=0||bounds.right>=w){
                    val current=signature(f)
                    if(current==previous||partialMoves++>=3)return Result(Outcome.FAILED)
                    previous=current
                    if(!horizontal(f,if(bounds.centerX()>w/2)-1 else 1,node))return Result(Outcome.FAILED)
                    delay(650);return@repeat
                }
                val sent=action{
                    val fresh=recents()?.takeIf{it.window==f.window&&it.container==f.container&&
                         it.nativeRoles==roles&&AdTaskReturnPolicy.exactOriginalCount(it.nativeRoles)}?.cards?.singleOrNull()
                    if(fresh!=node||!node.refresh()||!node.isVisibleToUser||!node.isEnabled||!node.isClickable||
                        node.actionList.none{it.id==AccessibilityNodeInfo.ACTION_CLICK}||
                        Rect().also{node.getBoundsInScreen(it)}!=bounds||!live())false
                    else node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                if(!sent)return Result(Outcome.FAILED)
                repeat(24){if(!live())return Result(Outcome.FAILED);delay(250);if(nativeAna())return Result(Outcome.RESTORED)}
                return Result(Outcome.FAILED)
            }
            return Result(Outcome.FAILED)
        }
        val result=navigate()
        if(result.state==Outcome.RESTORED)return true
        val empty=result.empty
        if(!allowLaunchIfEmpty||result.state!=Outcome.ABSENT||empty==null||!live())return false
        val launched=action{
            recents()?.empty==empty&&live()&&ui.launchApp(StartupPolicy.ANA)
        }
        if(!launched)return false
        Logger.i("ADRETURN","run=$run verified_empty_recents normal_launcher_only original_reward_unknown")
        repeat(24){
            if(!live())return false
            delay(250)
            if(nativeAna()&&!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return true
        }
        return false
    }
}
object AdTaskReturnPolicy {
    private val ANA_CARDS=setOf("ANA Pocket,未加锁","ANA Pocket,Unlocked","ANA Pocket,ロック解除",
        "ANA Pocket,已加锁","ANA Pocket,Locked","ANA Pocket,ロック")
    fun observedAnaNavigationCard(text:String)=text.trim() in ANA_CARDS
    internal fun possibleAnaCard(text:String)=ManagedCleanupPolicy.cardLabel(text,setOf("ANA Pocket"))
    internal fun exactOriginalCount(roles:List<String>?)=roles?.count(::possibleAnaCard)==1
    /** A bounded horizontal search can find an existing task, never prove its absence. */
    fun maySearch(recents:Boolean,matchingCards:Int,pages:Int,live:Boolean)=recents&&matchingCards==0&&pages in 0..3&&live
    internal fun verifiedEmptyEdge(live:Boolean,window:Int,currentWindow:Int?,first:Boolean,second:Boolean)=
        live&&currentWindow==window&&first&&second
    val EMPTY_RECENTS=setOf("近期没有任何内容","最近没有任何内容","No recent items","最近のアイテムはありません")
    fun emptyRecents(cardSignature:String,labels:List<String>)=
        cardSignature.isBlank()&&labels.count{it.trim() in EMPTY_RECENTS}==1
    internal fun cardRole(description:String):Boolean {
        val marked=description.trim().substringAfterLast(',').substringAfterLast('，').trim()
        return marked in setOf("未锁定","未加锁","Unlocked","ロック解除","已锁定","已加锁","Locked","ロック")&&marked!=description.trim()
    }
    internal fun emptyFrame(hasCardRole:Boolean,containerCopy:List<String>,wholeCopy:List<String>)=
        !hasCardRole&&emptyRecents("",containerCopy)&&emptyRecents("",wholeCopy)
}
