package com.anapocket.auto

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

object ManagedCleanupPolicy {
    /** About 7 s for the recents screen (24 x 300 ms, as the travel recovery), then about 2.7 s to see the card gone. */
    const val RECENTS_POLLS=24
    const val REMOVAL_CHECKS=6
    fun card(description:String,aliases:Set<String>):Boolean {
        val t=description.trim()
        return aliases.any{t.startsWith(it+",")||t.startsWith(it+"，")}&&
            (t.contains("未锁定")||t.contains("未加锁")||t.contains("Unlocked",true)||t.contains("ロック解除"))&&!t.contains("已锁定")&&!t.contains("已加锁")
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
/** Xiaomi: the observed recents UI only. Other phones: the system app-info page ([AppInfoStop]). Never root, shell, or Tuffy itself. */
object ManagedAppCleanup {
    suspend fun run(svc:AutoAccessibilityService,pkg:String,safe:()->Boolean,dispatch:((()->Unit)->Boolean)?=null,
        /** 12/06 Codex B18i-4: the tomorrow pass reads Recents only from the foreground launcher window (default off: unchanged). */
        foregroundOnly:Boolean=false):JSONObject {
        val out=JSONObject().put("appId",pkg).put("returnedHome",false).put("recentTaskRemoved",false)
            .put("processState","PROCESS_NOT_VERIFIED").put("closeState","CLOSE_LIMITED").put("forceStopped",false)
        if(pkg==svc.packageName||(pkg!=StartupPolicy.ANA&&CheckinApp.entries.none{it.pkg==pkg})||!safe())return out
        val ui=Ui(svc)
        val appLabel=runCatching{svc.packageManager.getApplicationLabel(svc.packageManager.getApplicationInfo(pkg,0)).toString()}.getOrDefault("")
        val aliases=setOf(appLabel,when(pkg){StartupPolicy.ANA->"ANA Pocket";CheckinApp.RAKUTEN.pkg->"楽天PointClub";CheckinApp.STEAK.pkg->"いきなり！ステーキ";else->CheckinApp.entries.first{it.pkg==pkg}.title}).filter{it.isNotBlank()}.toSet()
        fun act(block:()->Unit):Boolean {if(!safe())return false;return dispatch?.invoke(block)?:run{block();true}}
        suspend fun swipe(x:Int,y:Int,ex:Int,ey:Int,duration:Long){
            kotlinx.coroutines.suspendCancellableCoroutine<Unit>{c->
                val path=android.graphics.Path().apply{moveTo(x.toFloat(),y.toFloat());lineTo(ex.toFloat(),ey.toFloat())}
                val gesture=android.accessibilityservice.GestureDescription.Builder().addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path,0,duration)).build()
                val accepted=act{svc.dispatchGesture(gesture,object:AccessibilityService.GestureResultCallback(){override fun onCompleted(g:android.accessibilityservice.GestureDescription){if(c.isActive)c.resumeWith(Result.success(Unit))};override fun onCancelled(g:android.accessibilityservice.GestureDescription){if(c.isActive)c.resumeWith(Result.success(Unit))}},null)}
                if(!accepted&&c.isActive)c.resumeWith(Result.success(Unit))
            }
        }
        // 11/23 03:00: from a full-screen AppLovin ad the recents screen was not up 0.6 s after the request and the task
        // was left in place. Wait for it the way the travel recovery does (which removed the task at 01:12), count only
        // visible cards, and confirm the card is gone over a short window.
        var stage="RECENTS_NOT_OBSERVED"
        suspend fun recents():List<android.view.accessibility.AccessibilityNodeInfo>? {
            repeat(ManagedCleanupPolicy.RECENTS_POLLS){
                if(!safe())return null
                ui.refreshCache();val nodes=ui.activeNodes(pkg="com.miui.home",foregroundOnly=foregroundOnly).filter{it.isVisibleToUser}
                if(nodes.any{it.viewIdResourceName=="com.miui.home:id/recents_view"})return nodes
                delay(300)
            }
            return null
        }
        if(!PhoneSystem.miuiRecents(svc))withTimeoutOrNull(30_000){
            stage="APP_INFO_TIMEOUT";stage=AppInfoStop.stop(svc,pkg,aliases,safe){block->act(block)}
            if(stage=="STOPPED")out.put("recentTaskRemoved",true).put("closeState","APP_INFO_STOPPED").put("forceStopped",true)
        }else withTimeoutOrNull(15_000){
            if(!safe())return@withTimeoutOrNull
            act{svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)};delay(600)
            repeat(3){
                val nodes=recents()?:return@withTimeoutOrNull
                val cards=nodes.filter{it.isClickable&&ManagedCleanupPolicy.card(it.contentDescription?.toString().orEmpty(),aliases)}
                stage="CARDS_"+cards.size
                if(cards.size!=1)return@withTimeoutOrNull
                val card=cards.single();val b=Rect();card.getBoundsInScreen(b);val width=svc.resources.displayMetrics.widthPixels
                if(b.width()<width*.45||b.left<=0||b.right>=width){
                    stage="CARD_NOT_CENTERED"
                    val direction=if(b.centerX()>width/2)-1 else 1
                    if(safe())swipe(b.centerX().coerceIn(width/5,width*4/5),b.centerY(),(b.centerX()+direction*width*.52).toInt().coerceIn(width/8,width*7/8),b.centerY(),350)
                    delay(700)
                }else{
                    if(!safe()||!card.refresh()||!ManagedCleanupPolicy.card(card.contentDescription?.toString().orEmpty(),aliases)){stage="CARD_CHANGED";return@withTimeoutOrNull}
                    stage="SWIPED"
                    swipe(b.centerX(),b.centerY(),b.centerX(),(b.top-b.height()/4).coerceAtLeast(80),500)
                    repeat(ManagedCleanupPolicy.REMOVAL_CHECKS){
                        delay(450);if(!safe())return@withTimeoutOrNull;ui.refreshCache()
                        val after=ui.activeNodes(pkg="com.miui.home",foregroundOnly=foregroundOnly).filter{it.isVisibleToUser}
                        if(after.any{it.viewIdResourceName=="com.miui.home:id/recents_view"}&&after.none{ManagedCleanupPolicy.card(it.contentDescription?.toString().orEmpty(),aliases)}){
                            stage="REMOVED";out.put("recentTaskRemoved",true).put("closeState","RECENT_TASK_REMOVED");return@withTimeoutOrNull}
                    }
                    return@withTimeoutOrNull
                }
            }
        }
        out.put("removalStage",stage)
        // Some brands leave the app-info page by themselves once the app is stopped: already Home, nothing left to send.
        if(out.optBoolean("forceStopped")){delay(400);ui.refreshCache();if(safe()&&ui.currentPackage()==PhoneSystem.homePackage(svc))return out.put("returnedHome",true)}
        if(safe()){act{svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)};delay(650);ui.refreshCache();
            val home=android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
            val homePkg=svc.packageManager.resolveActivity(home,0)?.activityInfo?.packageName
            // Other phones: an app opened while Home is still arriving can end up behind it (Android 16 emulator), so wait for Home.
            if(!PhoneSystem.miuiRecents(svc)){var steady=0;for(i in 0 until 20){if(!safe())break
                steady=if(ui.currentPackage()==homePkg)steady+1 else 0;if(steady>=3)break;delay(250);ui.refreshCache()}}
            out.put("returnedHome",ui.currentPackage()==homePkg)
        }
        return out
    }

    /**
     * End of a finished task: swipe away every unlocked recents card except Tuffy's own, then go home.
     * Uses the recents UI only, like [run]; cards the user locked are left alone.
     * Phones other than Xiaomi: only [used], the app this task worked in, is closed.
     */
    suspend fun clearOthers(svc:AutoAccessibilityService,used:String,safe:()->Boolean,dispatch:((()->Unit)->Boolean)?=null):JSONObject {
        val keep=setOf(runCatching{svc.packageManager.getApplicationLabel(svc.applicationInfo).toString()}.getOrDefault(""),"Tuffy","Tuffy的自动百宝箱").filter{it.isNotBlank()}.toSet()
        val removed=org.json.JSONArray()
        val out=JSONObject().put("mode","CLEAR_ALL_EXCEPT_TUFFY").put("kept",org.json.JSONArray(keep.toList())).put("removed",removed).put("returnedHome",false).put("forceStopped",false)
        if(!safe())return out.put("closeState","NOT_SAFE")
        val ui=Ui(svc)
        if(!PhoneSystem.miuiRecents(svc)){
            if(PhoneSystem.stopped(svc,used))return out.put("closeState","ALREADY_STOPPED")
            val closed=run(svc,used,safe,dispatch)
            if(closed.optBoolean("recentTaskRemoved"))removed.put(used)
            Logger.i("CLEANUP","close used app state=${closed.optString("removalStage")} home=${closed.optBoolean("returnedHome")}")
            return out.put("mode","CLOSE_USED_APP").put("closeState",closed.optString("removalStage"))
                .put("forceStopped",closed.optBoolean("forceStopped")).put("returnedHome",closed.optBoolean("returnedHome"))
        }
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
