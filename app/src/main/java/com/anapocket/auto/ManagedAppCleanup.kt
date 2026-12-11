package com.anapocket.auto

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

object ManagedCleanupPolicy {
    /** Read the original surface inside the owner's dispatch, immediately before Recents. An unexecuted action is a refusal. */
    fun openOnOriginalSurface(dispatch:((()->Unit)->Boolean),original:()->Boolean,recents:()->Boolean):Boolean {
        var opened=false
        return dispatch { if(original())opened=recents() } && opened
    }
    /** Strict recovery already owns the exact ad; failed removal must not go Home or launch. */
    fun mayReturnHome(strict:Boolean)=!strict
    /** About 7 s for the recents screen (24 x 300 ms, as the travel recovery), then about 2.7 s to see the card gone. */
    const val RECENTS_POLLS=24
    const val REMOVAL_CHECKS=6
    fun cardLabel(description:String,aliases:Set<String>):Boolean {
        val t=description.trim()
        return aliases.any{t.startsWith(it+",")||t.startsWith(it+"\uFF0C")}
    }
    fun card(description:String,aliases:Set<String>):Boolean {
        val t=description.trim()
        return aliases.any{t.startsWith(it+",")||t.startsWith(it+"，")}&&
            (t.contains("未锁定")||t.contains("未加锁")||t.contains("Unlocked",true))&&!t.contains("已锁定")&&!t.contains("已加锁")
    }
    /** App label of an unlocked recents card that is not one of [keep]; null for Tuffy's own card, locked cards and non-cards. */
    fun otherCard(description:String,keep:Set<String>):String? {
        val t=description.trim();val cut=t.indexOfFirst{it==','||it=='，'}
        if(cut<=0)return null
        val label=t.substring(0,cut).trim()
        if(label.isBlank()||label in keep||!card(t,setOf(label)))return null
        return label
    }
}
/** HyperOS observed recents UI only. Never calls force-stop, root, shell, or removes Tuffy. */
object ManagedAppCleanup {
    internal suspend fun run(svc:AutoAccessibilityService,pkg:String,safe:()->Boolean,dispatch:((()->Unit)->Boolean)?=null,
        /** 12/06 Codex B18i-4: the tomorrow pass reads Recents only from the foreground launcher window (default off: unchanged). */
        foregroundOnly:Boolean=false,originalBeforeRecents:(()->Boolean)?=null,strictAdRecovery:Boolean=false,
        rememberRemoval:((()->Boolean)->Unit)?=null,
        recoveryReason:TaskRecoveryJournal.Reason=TaskRecoveryJournal.Reason.RECENTS_RECOVERY,
        recoveryTask:TaskRecoveryJournal.ClosingTask?=null,
        rememberIncident:((TaskRecoveryJournal.Ack)->Unit)?=null,
        onRecentsAccepted:(()->Unit)?=null,
        precommittedIncident:TaskRecoveryJournal.Ack?=null):JSONObject {
        val out=JSONObject().put("appId",pkg).put("returnedHome",false).put("recentTaskRemoved",false)
            .put("processState","PROCESS_NOT_VERIFIED").put("closeState","CLOSE_LIMITED").put("forceStopped",false)
        if(strictAdRecovery&&(!foregroundOnly||originalBeforeRecents==null))return out
        if(pkg==svc.packageName||pkg !in setOf(StartupPolicy.ANA,CheckinApp.RAKUTEN.pkg,CheckinApp.STEAK.pkg,CheckinApp.TIKTOK.pkg)||!safe())return out
        val ui=Ui(svc)
        val appLabel=runCatching{svc.packageManager.getApplicationLabel(svc.packageManager.getApplicationInfo(pkg,0)).toString()}.getOrDefault("")
        val aliases=setOf(appLabel,when(pkg){StartupPolicy.ANA->"ANA Pocket";CheckinApp.RAKUTEN.pkg->"楽天PointClub";CheckinApp.TIKTOK.pkg->"TikTok Lite";else->"いきなり！ステーキ"}).filter{it.isNotBlank()}.toSet()
        val incident=if(pkg==StartupPolicy.ANA){
            (precommittedIncident?:TaskRecoveryJournal.prepare(svc,recoveryReason,TaskRecoveryJournal.Action.RECENTS,recoveryTask,safe))
                ?.takeIf{TaskRecoveryJournal.beforePhysical(svc,it)}
                ?:return out.put("removalStage","RECOVERY_SNAPSHOT_NOT_COMMITTED")
        }else null
        if(incident!=null)rememberIncident?.invoke(incident)
        val verifyNativeRecents=strictAdRecovery||incident!=null
        var recentsEntered=false
        fun act(block:()->Unit):Boolean {
            fun liveInput()=safe()&&(incident==null||(if(recentsEntered)TaskRecoveryJournal.sameOwnerAfterPhysical(svc,incident)&&
                NativeRecentsSurface.current(svc,ui)!=null else TaskRecoveryJournal.beforePhysical(svc,incident)))
            if(!liveInput())return false
            var reached=false
            val handed=dispatch?.invoke({if(liveInput()){reached=true;block()}})?:run{
                if(liveInput()){reached=true;block()};true
            }
            return handed&&reached
        }
        fun requestRecents():Boolean {
            val accepted=svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            if(accepted){recentsEntered=true;onRecentsAccepted?.invoke()}
            return accepted
        }
        suspend fun swipe(x:Int,y:Int,ex:Int,ey:Int,duration:Long,edge:()->Boolean={true})=
            kotlinx.coroutines.suspendCancellableCoroutine<Boolean>{c->
                var entered=false
                val path=android.graphics.Path().apply{moveTo(x.toFloat(),y.toFloat());lineTo(ex.toFloat(),ey.toFloat())}
                val gesture=android.accessibilityservice.GestureDescription.Builder().addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path,0,duration)).build()
                val accepted=act{if(edge())entered=svc.dispatchGesture(gesture,object:AccessibilityService.GestureResultCallback(){
                    override fun onCompleted(g:android.accessibilityservice.GestureDescription){if(c.isActive)c.resumeWith(Result.success(true))}
                    override fun onCancelled(g:android.accessibilityservice.GestureDescription){if(c.isActive)c.resumeWith(Result.success(false))}
                },null)}
                if((!accepted||!entered)&&c.isActive)c.resumeWith(Result.success(false))
            }
        // 11/23 03:00: from a full-screen AppLovin ad the recents screen was not up 0.6 s after the request and the task
        // was left in place. Wait for it the way the travel recovery does (which removed the task at 01:12), count only
        // visible cards, and confirm the card is gone over a short window.
        var stage="RECENTS_NOT_OBSERVED"
        var originalRecents:NativeRecentsSurface.Frame?=null
        fun scopedRecents():NativeRecentsSurface.Frame?{
            val f=NativeRecentsSurface.current(svc,ui)?:return null
            val original=originalRecents
            if(original!=null&&(original.window!=f.window||original.container!=f.container))return null
            return f
        }
        suspend fun recents():List<android.view.accessibility.AccessibilityNodeInfo>? {
            repeat(ManagedCleanupPolicy.RECENTS_POLLS){
                if(!safe())return null
                ui.refreshCache()
                if(verifyNativeRecents){
                    val frame=scopedRecents()
                    if(frame!=null){originalRecents=frame;return frame.observed}
                }else{
                    val nodes=ui.activeNodes(pkg="com.miui.home",foregroundOnly=foregroundOnly).filter{it.isVisibleToUser}
                    if(nodes.any{it.viewIdResourceName=="com.miui.home:id/recents_view"})return nodes
                }
                delay(300)
            }
            return null
        }
        // Native daily only: a failed identity/ownership/Recents check exits the whole cleanup, including its HOME tail.
        if(originalBeforeRecents!=null&&!ManagedCleanupPolicy.openOnOriginalSurface(::act,originalBeforeRecents){
                requestRecents()
            })return out.put("removalStage","ORIGINAL_SURFACE_OR_RECENTS_NOT_CONFIRMED")
        withTimeoutOrNull(15_000){
            if(!safe())return@withTimeoutOrNull
            if(originalBeforeRecents==null){
                var sent=false
                if(!act{sent=requestRecents()}||!sent)return@withTimeoutOrNull
            }
            delay(600)
            repeat(3){
                val nodes=recents()?:return@withTimeoutOrNull
                val strict=originalRecents
                fun name(n:android.view.accessibility.AccessibilityNodeInfo)=n.contentDescription?.toString().orEmpty()
                fun ana(label:String)=ManagedCleanupPolicy.cardLabel(label,aliases)
                val preCards=if(verifyNativeRecents)strict?.let(NativeRecentsSurface::nativeCardLabels) else null
                if(verifyNativeRecents&&(strict==null||preCards?.count(::ana)!=1||
                        nodes.count{ana(name(it))}!=1))return@withTimeoutOrNull
                val cards=nodes.filter{it.isClickable&&(!verifyNativeRecents||it.isEnabled&&strict?.contains(it)==true)&&
                    ManagedCleanupPolicy.card(name(it),aliases)}
                stage="CARDS_"+cards.size
                if(cards.size!=1)return@withTimeoutOrNull
                val card=cards.single();val b=Rect();card.getBoundsInScreen(b);val width=svc.resources.displayMetrics.widthPixels
                fun sameCard():Boolean {
                    if(!verifyNativeRecents)return true
                    val view=scopedRecents()?:return false
                    if(view.window!=card.windowId||!card.refresh()||!card.isVisibleToUser||!card.isEnabled||!card.isClickable)return false
                    val fresh=view.observed.singleOrNull{ManagedCleanupPolicy.cardLabel(name(it),aliases)}
                    val now=Rect();card.getBoundsInScreen(now)
                    return fresh==card&&view.contains(card)&&ManagedCleanupPolicy.card(name(card),aliases)&&now==b&&
                        NativeRecentsSurface.nativeCardLabels(view)==preCards&&
                        FocusedOwnedWindow.window(svc,NativeRecentsSurface.LAUNCHER)==view.window
                }
                if(b.width()<width*.45||b.left<=0||b.right>=width){
                    stage="CARD_NOT_CENTERED"
                    val direction=if(b.centerX()>width/2)-1 else 1
                    if(strictAdRecovery)return@withTimeoutOrNull // only an already fully visible exact card
                    if(safe())swipe(b.centerX().coerceIn(width/5,width*4/5),b.centerY(),(b.centerX()+direction*width*.52).toInt().coerceIn(width/8,width*7/8),b.centerY(),350,::sameCard)
                    delay(700)
                }else{
                    if(!safe()||!card.refresh()||!ManagedCleanupPolicy.card(card.contentDescription?.toString().orEmpty(),aliases)){stage="CARD_CHANGED";return@withTimeoutOrNull}
                    stage="SWIPED"
                    val swiped=swipe(b.centerX(),b.centerY(),b.centerX(),(b.top-b.height()/4).coerceAtLeast(80),500,::sameCard)
                    if(verifyNativeRecents&&!swiped){stage="SWIPE_NOT_CONFIRMED";return@withTimeoutOrNull}
                    var absence=0
                    repeat(ManagedCleanupPolicy.REMOVAL_CHECKS){
                        delay(450);if(!safe())return@withTimeoutOrNull;ui.refreshCache()
                        val gone=if(verifyNativeRecents)scopedRecents()?.let{after->
                            after.window==card.windowId&&NativeRecentsSurface.sameObservedRemoval(preCards,
                                NativeRecentsSurface.nativeCardLabels(after),::ana)
                        }==true else{
                            val after=ui.activeNodes(pkg="com.miui.home",foregroundOnly=foregroundOnly).filter{it.isVisibleToUser}
                            after.any{it.viewIdResourceName=="com.miui.home:id/recents_view"}&&
                                after.none{ManagedCleanupPolicy.card(name(it),aliases)}
                        }
                        absence=if(gone)absence+1 else 0
                        if(absence>=(if(verifyNativeRecents)2 else 1)){
                            stage="REMOVED";out.put("recentTaskRemoved",true).put("closeState","RECENT_TASK_REMOVED")
                            if(verifyNativeRecents){
                                 out.put("recentsWindow",card.windowId)
                                 rememberRemoval?.invoke{
                                     ui.refreshCache()
                                     scopedRecents()?.let{frame->frame.window==card.windowId&&NativeRecentsSurface.sameObservedRemoval(
                                         preCards,NativeRecentsSurface.nativeCardLabels(frame),::ana)}==true
                                 }
                             }
                            return@withTimeoutOrNull}
                    }
                    return@withTimeoutOrNull
                }
            }
        }
        out.put("removalStage",stage)
        if(ManagedCleanupPolicy.mayReturnHome(strictAdRecovery||rememberRemoval!=null)&&safe()){act{svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)};delay(650);ui.refreshCache();
            val home=android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
            val homePkg=svc.packageManager.resolveActivity(home,0)?.activityInfo?.packageName
            out.put("returnedHome",ui.currentPackage()==homePkg)
        }
        return out
    }

    /** One unoccluded focused launcher window; a background Recents tree cannot authorize a swipe or launch. */
    internal fun focusedRecents(svc:AutoAccessibilityService):Int? {
        return NativeRecentsSurface.current(svc,Ui(svc))?.window
    }
    /**
     * End of a finished task: swipe away every unlocked recents card except Tuffy's own, then go home.
     * Uses the recents UI only, like [run]; cards the user locked are left alone.
     */
    suspend fun clearOthers(svc:AutoAccessibilityService,safe:()->Boolean,dispatch:((()->Unit)->Boolean)?=null):JSONObject {
        val keep=setOf(runCatching{svc.packageManager.getApplicationLabel(svc.applicationInfo).toString()}.getOrDefault(""),"Tuffy","Tuffy的自动百宝箱").filter{it.isNotBlank()}.toSet()
        val removed=org.json.JSONArray()
        val out=JSONObject().put("mode","CLEAR_ALL_EXCEPT_TUFFY").put("kept",org.json.JSONArray(keep.toList())).put("removed",removed).put("returnedHome",false).put("forceStopped",false)
        if(!safe())return out.put("closeState","NOT_SAFE")
        val ui=Ui(svc)
        fun act(block:()->Unit):Boolean {if(!safe())return false;return dispatch?.invoke(block)?:run{block();true}}
        suspend fun swipe(x:Int,y:Int,ex:Int,ey:Int,duration:Long){
            kotlinx.coroutines.suspendCancellableCoroutine<Unit>{c->
                val path=android.graphics.Path().apply{moveTo(x.toFloat(),y.toFloat());lineTo(ex.toFloat(),ey.toFloat())}
                val gesture=android.accessibilityservice.GestureDescription.Builder().addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path,0,duration)).build()
                val accepted=act{svc.dispatchGesture(gesture,object:AccessibilityService.GestureResultCallback(){override fun onCompleted(g:android.accessibilityservice.GestureDescription){if(c.isActive)c.resumeWith(Result.success(Unit))};override fun onCancelled(g:android.accessibilityservice.GestureDescription){if(c.isActive)c.resumeWith(Result.success(Unit))}},null)}
                if(!accepted&&c.isActive)c.resumeWith(Result.success(Unit))
            }
        }
        var state="RECENTS_NOT_OPENED"
        withTimeoutOrNull(60_000){
            if(!safe())return@withTimeoutOrNull
            act{svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)};delay(700)
            var idle=0
            repeat(30){
                if(!safe()){state="STOPPED";return@withTimeoutOrNull}
                ui.refreshCache();val nodes=ui.activeNodes(pkg="com.miui.home")
                if(nodes.none{it.viewIdResourceName=="com.miui.home:id/recents_view"}){if(state=="RECENTS_NOT_OPENED")return@withTimeoutOrNull;state="RECENTS_LEFT";return@withTimeoutOrNull}
                state="RECENTS_OPEN"
                val width=svc.resources.displayMetrics.widthPixels
                val cards=nodes.filter{it.isClickable}.mapNotNull{n->ManagedCleanupPolicy.otherCard(n.contentDescription?.toString().orEmpty(),keep)?.let{n to it}}
                if(cards.isEmpty()){state="ONLY_KEPT_OR_LOCKED_LEFT";return@withTimeoutOrNull}
                val full=cards.firstOrNull{(n,_)->val b=Rect();n.getBoundsInScreen(b);b.width()>=width*.45&&b.left>0&&b.right<width}
                if(full!=null){
                    val (card,label)=full;val b=Rect();card.getBoundsInScreen(b)
                    if(!card.refresh()||ManagedCleanupPolicy.otherCard(card.contentDescription?.toString().orEmpty(),keep)!=label)return@repeat
                    swipe(b.centerX(),b.centerY(),b.centerX(),(b.top-b.height()/4).coerceAtLeast(80),450);delay(650)
                    removed.put(label);idle=0
                }else{
                    if(++idle>6){state="CARD_NOT_REACHABLE";return@withTimeoutOrNull}
                    val (card,_)=cards.minByOrNull{(n,_)->val b=Rect();n.getBoundsInScreen(b);kotlin.math.abs(b.centerX()-width/2)}!!
                    val b=Rect();card.getBoundsInScreen(b)
                    val direction=if(b.centerX()>width/2)-1 else 1
                    swipe(b.centerX().coerceIn(width/5,width*4/5),b.centerY(),(b.centerX()+direction*width*.52).toInt().coerceIn(width/8,width*7/8),b.centerY(),350)
                    delay(450)
                }
            }
            state="ATTEMPT_LIMIT"
        }
        out.put("closeState",state)
        if(safe()){act{svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)};delay(650);ui.refreshCache()
            val home=android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
            val homePkg=svc.packageManager.resolveActivity(home,0)?.activityInfo?.packageName
            out.put("returnedHome",ui.currentPackage()==homePkg)
        }
        Logger.i("CLEANUP","clear others state=$state removed=${removed.length()} home=${out.optBoolean("returnedHome")}")
        return out
    }
}
