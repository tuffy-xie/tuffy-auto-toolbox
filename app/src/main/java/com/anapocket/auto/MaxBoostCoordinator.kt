package com.anapocket.auto

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.security.MessageDigest

/** Read-only old MAX evidence captured on the exact genuinely clear original queue. */
internal data class RetiredMaxWitness(val binding:MaxBoostBinding,val row:String,val journal:String)
internal data class CurrentTravelQueueProof(val scope:CurrentOfficialResume.Scope,val session:String,val owner:UiOwnership.Token,
    val retiredRows:Map<String,String>,val retiredMax:RetiredMaxWitness?,val oldResumeEdge:String?,
    val recoveredWatches:Map<String,TaskRecoveryJournal.RecoveredWatch> = emptyMap(),val verifiedToday:Boolean=false) {
    fun live(svc:AutoAccessibilityService)=ReserveDay.active==null&&TokyoDate.of()==scope.day&&scope.owner==owner.run&&
        AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==owner.run&&
        CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&!AutoAccessibilityService.stopRequested&&
        NativeDailyLaunchRecovery.awakeUnlocked(svc)&&AccountSafetyStore.pending(svc)==null&&
        CurrentOfficialResumeStore.measuredQueueToken(svc,scope)==session&&
        (verifiedToday||NativeResumeEpisode.pendingEdgeFingerprint(svc)==oldResumeEdge)
    fun retireUnchanged(row:JSONObject)=retiredRows[row.optString("key")]==row.toString()
}

/** Navigation-only journal. Existing challenge rows and every advertisement remain read-only. */
object MaxBoostCompletionStore {
    private const val AREA="max_boost_completion_v1"
    internal const val RETIRED_AREA="max_boost_inactive_navigation_v1"
    private const val MEASURED_SESSION="measuredQueueSession"
    internal fun measuredSession(journal:JSONObject?):String? =
        (journal?.opt(MEASURED_SESSION) as? String)?.takeIf{it.isNotBlank()}
    internal fun allowsMaxIntent(journal:JSONObject,session:String?,number:Int):Boolean {
        val persisted=measuredSession(journal)
        return journal.optInt("attempts")==number-1&&number in 1..MaxBoostDialogPolicy.MAX_ATTEMPTS&&
            if(persisted!=null||session!=null)persisted!=null&&persisted==session&&number==1 else true
    }
    private fun digest(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it.toInt()and 255)}
    fun fromRow(row:JSONObject,today:String):MaxBoostBinding? {
        val ads=row.optJSONArray("ads")?:return null;val ad=ads.optJSONObject(ads.length()-1)?:return null
        val canonical=row.optString("cat")+"|"+row.optString("title")
        val originalKey=row.optString("key")
        if(originalKey!=canonical&&verifiedAliasMaxIdentity(row)==null)return null
        if(ad.optInt("index")!=ads.length()||!MaxBoostDialogPolicy.savedTask(row.optString("date"),today,canonical,row.optString("cat"),
            row.optString("title"),row.optInt("meters"),row.optBoolean("joined"),row.optInt("boost"),row.optString("state"),
            ad.optString("runId"),ad.optInt("index"),ad.optLong("startedAt"),ad.optBoolean("confirmed"),row.optInt("offeredReward")))return null
        val digest=MessageDigest.getInstance("SHA-256").digest(ads.toString().toByteArray()).joinToString(""){"%02x".format(it.toInt()and 255)}
        return MaxBoostBinding(today,row.getString("key"),row.getString("cat"),row.getString("title"),row.getInt("meters"),
            ad.getString("runId"),ad.getInt("index"),ad.getLong("startedAt"),row.getInt("offeredReward"),digest)
    }
    internal fun verifiedAliasMaxIdentity(row:JSONObject):OfficialChallengeIdentity? {
        val mission=row.optLong("independentOfficialAliasMission")
        val typed=row.optString("cat")+"|"+row.optString("title")+"|CURRENT_OFFICIAL_MISSION:"+mission
        val activeKey=mission>0&&row.optBoolean("todayActiveMissionSlot")&&
            row.optString("key")==OrdinaryCardOpen.activeMissionSlot(mission)&&row.optString("ordinaryLiveJoinNonce").isNotBlank()
        if(mission<=0||!(row.optString("key")==typed||activeKey)||row.optInt("boost")!=5)return null
        val ads=row.optJSONArray("ads")?:return null
        val first=ads.optJSONObject(0)?:return null
        val last=ads.optJSONObject(ads.length()-1)?:return null
        if(activeKey&&first.optString("ordinaryPhysicalJoinEdge")!=row.optString("ordinaryLiveJoinNonce"))return null
        if(!first.optBoolean("initialJoin")||last.optBoolean("initialJoin")||!first.optBoolean("confirmed")||
            !last.optBoolean("confirmed")||!OfficialChallengeBinding.valid(row,first)||!OfficialChallengeBinding.valid(row,last))
            return null
        val started=first.optJSONObject("officialBinding")?:return null
        val final=last.optJSONObject("officialBinding")?:return null
        val joined=first.optJSONObject("officialReceiptIdentity")?:return null
        val receipt=last.optJSONObject("officialReceiptIdentity")?:return null
        val participant=joined.optLong("participationId")
        if(participant<=0L||started.optLong("missionId")!=mission||final.optLong("missionId")!=mission||
            joined.optLong("missionId")!=mission||receipt.optLong("missionId")!=mission||
            final.optLong("participationId")!=participant||receipt.optLong("participationId")!=participant||
            final.optInt("boostBefore")!=4||joined.optString("source")!=OfficialChallengeBinding.SOURCE||
            receipt.optString("source")!=OfficialChallengeBinding.SOURCE)return null
        return OfficialChallengeIdentity(mission,participant,5)
    }
    internal fun json(v:MaxBoostBinding)=JSONObject().put("date",v.date).put("key",v.key).put("cat",v.cat).put("title",v.title).put("meters",v.meters)
        .put("adRun",v.adRun).put("adIndex",v.adIndex).put("adStarted",v.adStarted).put("reward",v.reward).put("adsDigest",v.adsDigest)
    internal fun decode(v:JSONObject)=MaxBoostBinding(v.getString("date"),v.getString("key"),v.getString("cat"),v.getString("title"),v.getInt("meters"),
        v.getString("adRun"),v.getInt("adIndex"),v.getLong("adStarted"),v.getInt("reward"),v.getString("adsDigest"))
    fun read(c:android.content.Context,v:MaxBoostBinding):JSONObject?=ReliableLedger.read(c,AREA,v.date,v.key){null}?.let{JSONObject(it)}
    /** The row's final max dialog was closed and its page verified (journal phase ROUTED). */
    fun routed(c:android.content.Context,date:String,key:String)=ReliableLedger.read(c,AREA,date,key){null}?.let{JSONObject(it).optString("phase")=="ROUTED"}==true
    /** Only the exact durable final receipt's journal, not a prior same-key ROUTED entry. */
    internal fun routedExactly(c:android.content.Context,v:MaxBoostBinding):Boolean =
        isExactlyRouted(read(c,v),v)
    internal fun isExactlyRouted(journal:JSONObject?,v:MaxBoostBinding):Boolean =
        try{journal?.let{it.optString("phase")=="ROUTED"&&it.optJSONObject("binding")?.let(::decode)==v}==true}
        catch(_:org.json.JSONException){false}
    /** The row's max journal phase, or null when it has none (Codex review A5: an unrouted 5/5 may own a prompt). */
    private fun payload(c:android.content.Context,date:String,key:String,readOnly:Boolean)=
        FixedReadPath.choose(readOnly,{ReliableLedger.readForDisplay(c,AREA,date,key)},{ReliableLedger.read(c,AREA,date,key){null}})
    fun phase(c:android.content.Context,date:String,key:String,readOnly:Boolean=false):String?=
        runCatching{payload(c,date,key,readOnly)?.let{JSONObject(it).optString("phase")}}.getOrElse{"UNREADABLE"}
    fun pending(c:android.content.Context,date:String,readOnly:Boolean=false):MaxBoostBinding? {
        val rows=FixedReadPath.choose(readOnly,{ReliableLedger.challengesForDisplay(c,date)},{ChallengeStore.rows(c,date)})
        val found=mutableListOf<MaxBoostBinding>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            // R5b: a finished evening pass's journal is history; the target day's own run is not held by it.
            if(ReserveDay.handedOver(row))continue
            val raw=payload(c,date,row.getString("key"),readOnly)?:continue
            val j=JSONObject(raw)
            if(j.optString("phase")!="ROUTED"&&!historicalOnly(c,date,row,raw))
                found.add(decode(j.getJSONObject("binding")))
        }
        check(found.size<=1){"MAX_BOOST_DIALOG_DISMISS_FAILED:multiple_pending_completions"}
        return found.singleOrNull()
    }
    private fun historicalOnly(c:android.content.Context,date:String,row:JSONObject,raw:String):Boolean {
        val marker=ReliableLedger.readForDisplay(c,RETIRED_AREA,date,row.optString("key"))?.let(::JSONObject)?:return false
        val successor=marker.optString("newKey").takeIf{it.isNotBlank()&&it!=row.optString("key")}?:return false
        val current=payload(c,date,successor,true)?.let(::JSONObject)?:return false
        val exact=current.optJSONObject("binding")?:return false
        return retiredMarkerMatches(marker,row,raw,exact,measuredSession(current))
    }
    internal fun retiredMarkerMatches(marker:JSONObject,row:JSONObject,raw:String,current:JSONObject,newSession:String?)=
        newSession!=null&&newSession==marker.optString("queueSession")&&
            marker.optString("state")=="INACTIVE_NAVIGATION_ONLY"&&marker.optString("oldRowDigest")==digest(row.toString())&&
            marker.optString("oldMaxDigest")==digest(raw)&&marker.optString("newMaxBinding")==digest(current.toString())
    internal fun retiredWitness(c:android.content.Context,v:MaxBoostBinding):RetiredMaxWitness? {
        val row=ReliableLedger.existingDayReviewRow(c,v.date,v.key)?:return null
        val raw=payload(c,v.date,v.key,true)?:return null
        val stored=JSONObject(raw)
        if(stored.optString("phase")=="ROUTED"||stored.optJSONObject("binding")?.let(::decode)!=v)return null
        return RetiredMaxWitness(v,row.toString(),raw)
    }
    internal fun retiredMarker(old:RetiredMaxWitness,fresh:MaxBoostBinding,session:String):JSONObject? {
        val past=old.binding
        if(session.isBlank()||past.key==fresh.key||past.date!=fresh.date)return null
        return JSONObject().put("state","INACTIVE_NAVIGATION_ONLY").put("queueSession",session)
            .put("oldRowDigest",digest(old.row)).put("oldMaxDigest",digest(old.journal))
            .put("newKey",fresh.key).put("newMaxBinding",digest(json(fresh).toString()))
    }
    internal fun beginOwnedQueue(svc:AutoAccessibilityService,v:MaxBoostBinding,
        queue:CurrentTravelQueueProof,exactOfficial:()->Boolean){
        synchronized(this){
            synchronized(ReliableLedger){
                fun currentBinding()=ReliableLedger.existingDayReviewRow(svc,v.date,v.key)?.let{fromRow(it,v.date)}==v
                check(queue.live(svc)&&exactOfficial()&&currentBinding()){"MAX_BOOST_DIALOG_DISMISS_FAILED:current_queue_max_not_verified"}
                val previous=pending(svc,v.date,readOnly=true)
                if(previous!=null&&previous!=v){
                    val witness=queue.retiredMax?.takeIf{it.binding==previous}?:error("MAX_BOOST_DIALOG_DISMISS_FAILED:other_active_completion")
                    check(retiredWitness(svc,previous)==witness&&queue.live(svc)&&exactOfficial()){
                        "MAX_BOOST_DIALOG_DISMISS_FAILED:prior_max_not_inactive_or_changed"}
                    val marker=retiredMarker(witness,v,queue.session)?:error("MAX_BOOST_DIALOG_DISMISS_FAILED:max_archive_binding_invalid")
                    ReliableLedger.put(svc,RETIRED_AREA,v.date,previous.key,marker.toString())
                    check(ReliableLedger.readForDisplay(svc,RETIRED_AREA,v.date,previous.key)==marker.toString()){
                        "MAX_BOOST_DIALOG_DISMISS_FAILED:max_archive_not_verified"}
                }
                check(queue.live(svc)&&exactOfficial()&&currentBinding()){"MAX_BOOST_DIALOG_DISMISS_FAILED:current_queue_max_binding_changed"}
                writeBegin(svc,v,queue.session)
            }
        }
    }
    fun diagnostics(c:android.content.Context,date:String):org.json.JSONArray=org.json.JSONArray().also{out->
        val rows=ChallengeStore.rows(c,date)
        for(i in 0 until rows.length())ReliableLedger.read(c,AREA,date,rows.getJSONObject(i).getString("key")){null}?.let{out.put(JSONObject(it))}
    }
    fun valid(c:android.content.Context,v:MaxBoostBinding)=ChallengeStore.find(c,v.date,v.key)?.let{fromRow(it,ReserveDay.ledgerDay())}==v
    /** The active-slot-only rotation preserves original bytes. It requires a genuinely new unjoined
     * current native detail and independently proven prior official MAX returned to the proper list. */
    internal fun archiveRoutedLiveMission(svc:AutoAccessibilityService,row:JSONObject,live:()->Boolean):Boolean {
        val day=row.optString("date");val mission=row.optLong("independentOfficialAliasMission")
        if(!row.optBoolean("todayActiveMissionSlot")||mission<=0||row.optString("key")!=OrdinaryCardOpen.activeMissionSlot(mission)||!live())
            return false
        val binding=fromRow(row,day)?:return false
        val journal=payload(svc,day,binding.key,true)?:return false
        if(!isExactlyRouted(runCatching{JSONObject(journal)}.getOrNull(),binding)||!live())return false
        return ReliableLedger.archiveRoutedTodayMission(svc,day,binding.key,row.optString("ordinaryLiveJoinNonce"),
            row.toString(),AREA,journal,live)
    }
    /** A true current Today MAX owns its own mission/participation and ledger binding. Old unrelated journal
     * rows are not consulted, written or retired on this route. */
    internal fun beginVerifiedToday(svc:AutoAccessibilityService,v:MaxBoostBinding,session:String,exact:()->Boolean) {
        synchronized(this){synchronized(ReliableLedger){
            check(session.isNotBlank()&&exact()&&
                ReliableLedger.existingDayReviewRow(svc,v.date,v.key)?.let{fromRow(it,v.date)}==v&&exact()){
                "MAX_BOOST_DIALOG_DISMISS_FAILED:today_current_binding_changed"
            }
            writeBegin(svc,v,session)
        }}
    }
    @Synchronized fun begin(c:android.content.Context,v:MaxBoostBinding){
        check(valid(c,v)){"MAX_BOOST_DIALOG_DISMISS_FAILED:saved_task_binding_changed"}
        val previous=pending(c,v.date);check(previous==null||previous==v){"MAX_BOOST_DIALOG_DISMISS_FAILED:another_completion_pending"}
        writeBegin(c,v)
    }
    private fun writeBegin(c:android.content.Context,v:MaxBoostBinding,measuredQueue:String?=null){
        ReliableLedger.mutate(c,AREA,v.date,v.key){old->
            val recorded=measuredSession(old)
            check((recorded==null||recorded==measuredQueue)&&(old==null||measuredQueue==null||recorded==measuredQueue||
                old.optInt("attempts")==0&&old.optString("phase")=="PENDING")){
                "MAX_BOOST_DIALOG_DISMISS_FAILED:exact_measured_max_lease_not_rebound"}
            val entry=if(old!=null){
                check(decode(old.getJSONObject("binding"))==v){"MAX_BOOST_DIALOG_DISMISS_FAILED:journal_binding_changed"}
                old
            }else JSONObject().put("binding",json(v)).put("attempts",0).put("phase","PENDING").put("createdAt",System.currentTimeMillis())
            if(measuredQueue!=null)entry.put(MEASURED_SESSION,measuredQueue)
            entry
        }
    }
    internal fun verifiedRouteState(old:JSONObject?,v:MaxBoostBinding,live:()->Boolean):JSONObject? {
        val current=old?:return null
        if(!live()||runCatching{decode(current.getJSONObject("binding"))}.getOrNull()!=v)return null
        if(!live())return null
        return JSONObject(current.toString()).put("phase","ROUTED")
    }
    @Synchronized internal fun routedVerified(c:android.content.Context,v:MaxBoostBinding,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,AREA,v.date,v.key){old->
            verifiedRouteState(old,v){runCatching{live()}.getOrDefault(false)}
        }!=null
    @Synchronized fun update(c:android.content.Context,v:MaxBoostBinding,change:(JSONObject)->Unit){
        ReliableLedger.mutate(c,AREA,v.date,v.key){old->
            check(old!=null&&decode(old.getJSONObject("binding"))==v){"MAX_BOOST_DIALOG_DISMISS_FAILED:journal_missing_or_changed"}
            change(old!!);old.put("updatedAt",System.currentTimeMillis())
        }
    }
}

private data class MaxBoostUiSnapshot(val frame:MaxBoostFrame,val fields:Map<String,String>,val trace:String)
/** All AccessibilityNodeInfo objects are local to a fresh capture or click; only value snapshots survive a wait. */
private class MaxBoostUi(private val svc:AutoAccessibilityService) {
    private val ui=Ui(svc);private val pkg=MaxBoostDialogPolicy.PACKAGE
    private fun hasNativeContainer(text:AccessibilityNodeInfo?,windowId:Int):Boolean {
        var parent=text?.parent
        repeat(6){
            val current=parent?:return false
            if(current.windowId!=windowId)return false
            if(current.viewIdResourceName==pkg+":id/button_no")return true
            parent=current.parent
        }
        return false
    }
    fun capture(binding:MaxBoostBinding?=null,exactToday:CurrentOfficialResume.Card?=null):MaxBoostUiSnapshot {
        ui.refreshCache();val root=svc.rootInActiveWindow
        val rootId=root?.windowId?:-1
        val window=root?.let{r->svc.windows.singleOrNull{it.id==r.windowId&&(it.isActive||it.isFocused)}}
        val ns=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==rootId}
        val same=root?.packageName?.toString()==pkg&&window!=null
        val labels=ns.map{ui.label(it)};val ids=ns.mapNotNull{it.viewIdResourceName}.toSet()
        val fields=ns.filter{it.viewIdResourceName?.startsWith(pkg+":id/")==true}.groupBy{it.viewIdResourceName!!.substringAfterLast('/')}
            .mapNotNull{(id,n)->n.singleOrNull()?.let{id to ui.label(it)}}.toMap()
        val home=same&&MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity)
        val ok=ns.filter{it.viewIdResourceName==pkg+":id/button_no_text"&&ui.label(it)=="OK"}
        val container=ns.singleOrNull{it.viewIdResourceName==pkg+":id/button_no"}
        val rect=Rect();container?.getBoundsInScreen(rect)
        val windowRect=Rect();window?.getBoundsInScreen(windowRect)
        val textRect=Rect();ok.singleOrNull()?.getBoundsInScreen(textRect)
        val controlReady=container?.className?.toString() in setOf("android.view.ViewGroup","android.widget.Button","android.widget.FrameLayout")&&
            ok.singleOrNull()?.className?.toString() in setOf("android.widget.TextView","android.widget.Button")&&
            container?.isEnabled==true&&ok.singleOrNull()?.isEnabled==true&&rect.width()>0&&rect.height()>0&&
            hasNativeContainer(ok.singleOrNull(),rootId)&&textRect.width()>0&&textRect.height()>0&&windowRect.contains(rect)&&rect.contains(textRect)&&rect.left>=0&&rect.top>=0&&rect.right<=svc.resources.displayMetrics.widthPixels&&rect.bottom<=svc.resources.displayMetrics.heightPixels
        val core=home&&fields["title_count"]?.contains("チャレンジ達成後の報酬が")==true&&listOf("title_count","current_point","boost_list").all{pkg+":id/"+it in ids}&&ns.count{it.viewIdResourceName==pkg+":id/title_count"}==1
        val reward=fields["current_point"]?.removeSuffix("pt")?.replace(",","")?.toIntOrNull()
        val classified=MaxBoostDialogPolicy.classify(root?.packageName?.toString(),AutoAccessibilityService.foregroundActivity,same,ids,labels,fields,binding)
        // R5b review 11: the clean ANA list/home that closing last evening's reservation detail just verified (same window,
        // same day, 2 min) is taken as LIST/HOME even while the last event class is still our stale MainActivity.
        val staleClean=classified==MaxBoostPage.OTHER&&same&&binding!=null&&AutoAccessibilityService.foregroundActivity=="com.anapocket.auto.MainActivity"&&
            ReserveHandover.acceptsStaleCleanWindow(rootId,ids,labels)
        val explicitToday=exactToday!=null&&home&&classified !in setOf(MaxBoostPage.RESUME_PROMPT,MaxBoostPage.MAX_DIALOG)&&
            MaxBoostDialogPolicy.exactTodayDetailShape(ids,labels,fields,exactToday)
        val page=if(explicitToday)MaxBoostPage.DETAIL else if(!staleClean)classified
            else if(HomeNavigationPolicy.nativeHome(pkg,labels))MaxBoostPage.HOME else MaxBoostPage.LIST
        val signature="$page:${root?.windowId}:$rect:${ok.size}:$reward:${fields["text_name"]}:${fields["text_date"]}"
        val trusted=if(page==MaxBoostPage.MAX_DIALOG)core else same&&(home||page==MaxBoostPage.DETAIL||staleClean)
        val frame=MaxBoostFrame(page,root?.windowId?:-1,signature,trusted,ok.size,controlReady&&MaxBoostDialogPolicy.nativeShape(root?.packageName?.toString(),AutoAccessibilityService.foregroundActivity,same,ids,labels),reward)
        val trace="activity=${AutoAccessibilityService.foregroundActivity};window=${root?.windowId};active=${window?.isActive};focused=${window?.isFocused};page=$page;trusted=$trusted;OKs=${ok.size};bounds=$rect;ready=$controlReady;reward=$reward;button_no_clickable=${container?.isClickable};OK_clickable=${ok.singleOrNull()?.isClickable};text_bounds=$textRect;title_count=${fields["title_count"]};button_class=${container?.className};OK_class=${ok.singleOrNull()?.className};native_boost_list=${pkg+":id/boost_list" in ids}"
        return MaxBoostUiSnapshot(frame,fields,trace)
    }
    fun exactCurrentOk(expected:MaxBoostFrame):AccessibilityNodeInfo? {
        if(expected.page!=MaxBoostPage.MAX_DIALOG||!expected.trusted||!expected.ready||expected.controls!=1||
            capture().frame!=expected||FocusedOwnedWindow.window(svc,pkg)!=expected.windowId)return null
        val ns=ui.foregroundNodes().filter{it.isVisibleToUser&&it.isEnabled&&it.windowId==expected.windowId&&it.packageName?.toString()==pkg}
        val text=ns.singleOrNull{it.viewIdResourceName==pkg+":id/button_no_text"&&ui.label(it)=="OK"}?:return null
        val container=ns.singleOrNull{it.viewIdResourceName==pkg+":id/button_no"}?:return null
        if(!hasNativeContainer(text,expected.windowId))return null
        return listOf(container,text).firstOrNull{it.isClickable&&it.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_CLICK}}
    }

    suspend fun click(binding:MaxBoostBinding,expected:MaxBoostFrame,number:Int,mayDispatch:(()->Boolean)?=null):MaxBoostClick {
        val latest=capture(binding)
        if(latest.frame!=expected||!latest.frame.ready)return MaxBoostClick("NONE",false,null,"fresh_window_or_bounds_changed")
        if(!MaxBoostCompletionStore.valid(svc,binding))return MaxBoostClick("NONE",false,null,"durable_binding_changed")
        // R5b review 2: the OK itself is also inside the binding's day window (23:30 for a reservation).
        if(!ReserveDay.live(binding.date))return MaxBoostClick("NONE",false,null,"day_window_closed_before_action")
        ui.refreshCache();val ns=ui.foregroundNodes().filter{it.isVisibleToUser}
        val text=ns.singleOrNull{it.windowId==expected.windowId&&it.isEnabled&&it.viewIdResourceName==pkg+":id/button_no_text"&&ui.label(it)=="OK"}
            ?:return MaxBoostClick("NONE",false,null,"fresh_OK_missing")
        val button=ns.singleOrNull{it.windowId==expected.windowId&&it.isEnabled&&it.viewIdResourceName==pkg+":id/button_no"}
            ?:return MaxBoostClick("NONE",false,null,"fresh_container_missing")
        val rect=Rect();button.getBoundsInScreen(rect);val tr=Rect();text.getBoundsInScreen(tr)
        if(!rect.contains(tr)||!hasNativeContainer(text,expected.windowId)||!button.refresh()||!text.refresh())return MaxBoostClick("NONE",false,null,"node_refresh_failed")
        val refreshed=capture(binding)
        if(refreshed.frame!=expected)return MaxBoostClick("NONE",false,null,"layout_changed_before_action")
        // The observed native button_no is the actionable ancestor of the non-clickable OK TextView.
        val action=MaxBoostDialogPolicy.action(number,button.isClickable,text.isClickable)
        if(action!="GESTURE"){
            val target=if(action=="NATIVE_CONTAINER")button else text
            // This native click bypasses Ui, so it takes the same stop and account-safety boundary itself.
            if(UiStopGate.refuses(AutoAccessibilityService.isRunning,AutoAccessibilityService.stopRequested)||!AccountSafety.authorize(svc,"max_boost_ok"))
                return MaxBoostClick("NONE",false,null,"stop_or_account_safety_before_action")
            val sent=if(mayDispatch==null)target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                else synchronized(ReliableLedger){mayDispatch()&&target.performAction(AccessibilityNodeInfo.ACTION_CLICK)}
            return MaxBoostClick("NATIVE_ACTION_CLICK",sent,null,"actual_page_change_still_required")
        }
        val result=ui.tapObserved(rect.centerX(),rect.centerY(),mayDispatch)
        return MaxBoostClick("FRESH_BOUNDS_GESTURE",result.dispatched,result.completed,result.detail)
    }
}

object MaxBoostCoordinator {
    private class CurrentOfficialRouted:IllegalStateException()
    /** Own false delivery is only recovered by the original exact native joined task visibly at five. */
    private fun stillNativeHost(before:ForegroundActivityEvent?,now:ForegroundActivityEvent?)=
        before!=null&&now!=null&&before.pkg==StartupPolicy.ANA&&now.pkg==before.pkg&&
            before.component==now.component&&MaxBoostDialogPolicy.nativeHost(now.component)&&
            (now==before||now.sequence==before.sequence+1&&now.atUptime>before.atUptime)
    private suspend fun uncertainDetail(svc:AutoAccessibilityService,capture:()->MaxBoostUiSnapshot,ui:Ui,
        original:MaxBoostUiSnapshot,title:String,day:String,expected:OfficialChallengeIdentity?,
        sameOwner:()->Boolean):(() -> Boolean)? {
        if(expected?.participationId==null||original.frame.page!=MaxBoostPage.DETAIL||!original.frame.trusted)return null
        val activity=svc.activityEvent?:return null
        val generation=DetailEvents.generation()
        val safety=AccountSafetyStore.changeSerial
        fun nativeFive(frame:MaxBoostUiSnapshot)=ChallengeDetailReceipt.maxMatches(title,day,
            frame.fields["text_name"],frame.fields["text_date"],frame.fields["text_attended"],
            frame.fields["boost_count_text"],frame.fields["text_point_value"]?.replace(",","")?.toIntOrNull())
        fun still():Boolean {
            if(!sameOwner()||svc.activityEvent!=activity||DetailEvents.generation()!=generation||
                AccountSafetyStore.changeSerial!=safety||activity.pkg!=StartupPolicy.ANA||
                !MaxBoostDialogPolicy.nativeHost(activity.component)||
                FocusedOwnedWindow.window(svc,StartupPolicy.ANA)!=original.frame.windowId)return false
            val measured=capture()
            return measured.frame==original.frame&&nativeFive(measured)&&DetailEvents.generation()==generation&&
                svc.activityEvent==activity&&sameOwner()
        }
        if(!still())return null
        val first=ui.officialChallengeIdentity()
        if(!MaxBoostEdge.OWN_ENTERED_UNCERTAIN.exactReturnedDetail(expected,first,true)||!still())return null
        delay(350L)
        if(!still())return null
        val again=ui.officialChallengeIdentity()
        return (::still).takeIf{it()&&first==again&&
            MaxBoostEdge.OWN_ENTERED_UNCERTAIN.exactReturnedDetail(expected,again,true)}
    }

    /** Common MAX completion protocol, bound here to the newly witnessed native session rather than a legacy ad row. */
    internal suspend fun finishCurrent(svc:AutoAccessibilityService,engine:AutomationEngine,scope:CurrentOfficialResume.Scope,
        offer:CurrentOfficialResume.Offer,live:()->Boolean,exactMax:suspend ()->Boolean,
        dispatch:(String,AccessibilityNodeInfo,()->Boolean)->MaxBoostEdge):SharedChallengeContinuation.ListStamp? {
        if(!offer.max||!offer.valid(scope)||!live()||!exactMax())return null
        val screen=MaxBoostUi(svc)
        val ui=Ui(svc)
        val pass=ReserveDay.active?.takeIf{it.target==scope.target}
        val first=screen.capture().frame
        if(first.page!=MaxBoostPage.MAX_DIALOG||first.windowId!=offer.window||first.reward!=offer.points)return null
        var attempts=0
        var ackAccepted=false
        var currentEdge:MaxBoostEdge?=null;var edgeGeneration=-1L
        var edgeForeign=-1L;var edgeSession="";var sentActivity="";var sentEvent:ForegroundActivityEvent?=null
        var exactUncertainReturn:(()->Boolean)?=null
        var list:SharedChallengeContinuation.ListStamp?=null
        fun captureMaxReturn()=screen.capture(exactToday=offer.card.takeIf{scope.rail==CurrentOfficialResume.Rail.TODAY&&
            currentEdge==MaxBoostEdge.OWN_ENTERED_UNCERTAIN})
        fun allowed()=live()&&AccountSafetyStore.pending(svc)==null
        suspend fun sameDetail(snap:MaxBoostUiSnapshot):Boolean {
            if(!snap.frame.trusted||snap.frame.page!=MaxBoostPage.DETAIL||
                !Cards.sameListTitle(snap.fields["text_name"].orEmpty(),offer.card.title)||
                !ReserveDay.detailDate(snap.fields["text_date"],emptyList(),scope.target)||
                !ChallengeDetailReceipt.attendedOn(snap.fields["text_attended"],scope.target))return false
            val id=if(offer.card.mission!=null||offer.card.participant!=null)ui.officialChallengeIdentity()?:return false else null
            return (id==null||offer.card.mission?.let{it==id.missionId}!=false&&offer.card.participant?.let{it==id.participationId}!=false)&&
                allowed()&&screen.capture().frame==snap.frame
        }
        val port=object:MaxBoostCompletionPort {
            override fun now()=SystemClock.elapsedRealtime()
            override fun allowed()=live()&&AccountSafetyStore.pending(svc)==null
            override suspend fun ensureDurableBinding(){check(offer.max&&offer.valid(scope)&&exactMax())}
            override fun persistedAttempts()=attempts
            override suspend fun frame()=captureMaxReturn().frame.let{f->
                // These are the only two real postconditions. A HOME launch is not return to the filtered list.
                if(f.page==MaxBoostPage.HOME||f.page==MaxBoostPage.DETAIL&&attempts==0)f.copy(trusted=false) else f}
            override suspend fun reserveAttempt(number:Int){
                check(number==1&&exactMax()){"current_max_once_or_control_changed"}
                attempts=number
            }
            override suspend fun click(frame:MaxBoostFrame,number:Int):MaxBoostClick {
                if(number!=1||!exactMax())return MaxBoostClick("NONE",false,null,"current_official_max_changed")
                val epoch=DetailEvents.generation()
                val n=screen.exactCurrentOk(frame)?:return MaxBoostClick("NONE",false,null,"current_official_MAX_OK_missing")
                val foreign=svc.anaForeignWindowSequence.get();val session=svc.resumeObservationSession
                val host=AutoAccessibilityService.foregroundActivity;val rawEvent=svc.activityEvent
                val edge=dispatch("MAX",n){
                    allowed()&&frame.windowId==offer.window&&DetailEvents.generation()==epoch&&screen.exactCurrentOk(frame)==n
                }
                ackAccepted=edge==MaxBoostEdge.ACCEPTED
                currentEdge=edge;edgeGeneration=epoch;edgeForeign=foreign;edgeSession=session;sentActivity=host;sentEvent=rawEvent
                return edge.asClick()
            }
            override suspend fun actionResult(number:Int,result:MaxBoostClick){}
            override suspend fun reconsiderUnsent(number:Int,result:MaxBoostClick):Boolean {
                if(scope.rail!=CurrentOfficialResume.Rail.TODAY||pass!=null||number!=1||attempts!=1||
                    result.method!="NONE"||!allowed())return false
                attempts=0;return true
            }
            override suspend fun dismissed(page:MaxBoostPage){}
            override suspend fun restoreCategory(cat:String,page:MaxBoostPage):Boolean =
                // A false Android return is not an acknowledgement. Only our actual invocation followed
                // in the same owned session by the exact fresh official detail can recover its routing.
                (ackAccepted||scope.rail==CurrentOfficialResume.Rail.TODAY&&page==MaxBoostPage.DETAIL&&
                    currentEdge?.postProved(DetailEvents.generation()>edgeGeneration,allowed()&&
                        svc.anaForeignWindowSequence.get()==edgeForeign&&svc.resumeObservationSession==edgeSession,true)==true)&&
                    SharedChallengeContinuation.returnToMeasuredList(page,{
                    val snap=captureMaxReturn()
                    if(ackAccepted){if(!sameDetail(snap))return@returnToMeasuredList false}
                    else{
                        val m=offer.card.mission?:return@returnToMeasuredList false
                        val p=offer.card.participant?:return@returnToMeasuredList false
                        fun continuous()=allowed()&&DetailEvents.generation()>edgeGeneration&&
                            svc.anaForeignWindowSequence.get()==edgeForeign&&svc.resumeObservationSession==edgeSession&&
                            AutoAccessibilityService.foregroundActivity==sentActivity&&stillNativeHost(sentEvent,svc.activityEvent)
                        exactUncertainReturn=uncertainDetail(svc,::captureMaxReturn,ui,snap,offer.card.title,scope.target,
                            OfficialChallengeIdentity(m,p,5),::continuous)?:return@returnToMeasuredList false
                    }
                    val n=ui.foregroundNodes().singleOrNull{it.windowId==snap.frame.windowId&&
                        it.packageName?.toString()==MaxBoostDialogPolicy.PACKAGE&&it.isVisibleToUser&&it.isEnabled&&it.isClickable&&
                        it.viewIdResourceName==MaxBoostDialogPolicy.PACKAGE+":id/close"&&
                        it.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_CLICK}}?:return@returnToMeasuredList false
                    val epoch=DetailEvents.generation()
                    if(dispatch("DETAIL",n){allowed()&&(ackAccepted||exactUncertainReturn?.invoke()==true)&&DetailEvents.generation()==epoch&&
                            FocusedOwnedWindow.window(svc,MaxBoostDialogPolicy.PACKAGE)==snap.frame.windowId&&
                            captureMaxReturn().frame==snap.frame}!=MaxBoostEdge.ACCEPTED)return@returnToMeasuredList false
                    delay(1300L);true
                },{
                    list=engine.observeSharedCategoryStamp(offer.card.cat,scope.target,::allowed,pass,menu=pass==null&&scope.rail==CurrentOfficialResume.Rail.TODAY)
                    list!=null
                })
            override suspend fun routed(){}
            override suspend fun failure(code:String,detail:String){Logger.w("MAXBOOST","run="+scope.owner+" current_only "+code+" "+detail)}
            override suspend fun pause(ms:Long){delay(ms)}
        }
        return try{MaxBoostCompletionFlow(offer.points,offer.card.cat.name,port).run();list}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:IllegalStateException){null}
    }
    fun visible(svc:AutoAccessibilityService):Boolean {
        // Cheap candidate check on ordinary pages: no bitmap, full tree dump, value map or trace allocation.
        val ui=Ui(svc);val root=svc.rootInActiveWindow?:return false
        if(root.packageName?.toString()!=MaxBoostDialogPolicy.PACKAGE||!MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity))return false
        val id=root.windowId;val prefix=MaxBoostDialogPolicy.PACKAGE+":id/"
        fun relevant(n:AccessibilityNodeInfo)=n.isVisibleToUser&&n.windowId==id
        val title=root.findAccessibilityNodeInfosByViewId(prefix+"title_count").filter{relevant(it)}
        if(title.size!=1||!ui.label(title.single()).contains("チャレンジ達成後の報酬が"))return false
        val suffix=root.findAccessibilityNodeInfosByText("最大値に到達しました").filter{relevant(it)}
        if(!MaxBoostDialogPolicy.hasCopy(title.map{ui.label(it)}+suffix.map{ui.label(it)}))return false
        if(svc.windows.none{it.id==id&&(it.isActive||it.isFocused)})return false
        return listOf("current_point","boost_list").all{name->root.findAccessibilityNodeInfosByViewId(prefix+name).count{relevant(it)}==1}
    }
    fun hasPending(svc:AutoAccessibilityService,date:String,readOnly:Boolean=false)=MaxBoostCompletionStore.pending(svc,date,readOnly)!=null
    suspend fun recover(svc:AutoAccessibilityService,engine:AutomationEngine,run:String,date:String,allowLogin:Boolean=false){
        val journal=MaxBoostCompletionStore.pending(svc,date)
        if(journal!=null&&MaxBoostCompletionStore.measuredSession(MaxBoostCompletionStore.read(svc,journal))!=null)
            throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","strict_owned_max_kept_without_same_live_queue")
        // R5b review 4/5/6: last evening's reservation may have left an ordinary Boost prompt or its max dialog: a dialog
        // bound to it by ANA's own ids is only closed, before today's journal or any other binding looks at the screen.
        // Proven to be the reservation's but not verified closed: nobody else acts on it (stop, scene kept).
        // R5b review 7/8/9: on a day after a reservation pass, before today's journal is driven: (1) ANA's check-in offer in
        // front is handled once through the normal startup gate, submitted only by the full daily routine ([allowLogin]) and
        // within the usual login gate; (2) then a reservation's own detail left under it is closed natively. The journal never
        // runs over either.
        suspend fun readyForJournal(){
            if(journal==null||ReserveDay.active!=null||!ReserveHandover.hasHandover(svc,date))return
            if(ReserveHandover.checkinInFront(svc)){
                val allow=allowLogin&&OfficialAdStore.attempts(svc,date).none{!it.terminal||it.state==AdState.UNCONFIRMED}&&
                    !TravelSelection.hasUnresolvedAd(svc,date)&&!RewardClaimPolicy.loginOpen(LoginBonusStore.read(svc,date)?.optString("state"))
                val gate=StartupFlow(svc).prepare(run+"_handover_login",launch=false,allowLoginSubmission=allow)
                if(!gate.ok||ReserveHandover.checkinInFront(svc))
                    throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","reserve_handover_checkin_unresolved")
            }
            if(!ReserveHandover.leaveReservationDetail(svc,date,journal.title))
                throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","reserve_handover_detail_left_open")
        }
        suspend fun handover():Boolean {
            if(!ReserveHandover.dialogVisible(svc))return false
            return when(ReserveHandover.closeLeftover(svc,run)){
                ReserveHandover.Close.NOT_OURS->false
                ReserveHandover.Close.OWNED_OPEN->throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","reserve_handover_dialog_close_unverified")
                ReserveHandover.Close.CLOSED->{readyForJournal();true}
            }
        }
        if(handover()&&journal==null)return
        readyForJournal()
        if(journal==null&&!visible(svc))return
        if(journal!=null&&Ui(svc).currentPackage()!=MaxBoostDialogPolicy.PACKAGE){
            // Restore the existing system task only; a failed completion never grants a blind launcher reset.
            if(!AdTaskReturn.restore(svc,date,run))throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","existing_completion_task_unavailable")
            handover()
            readyForJournal()
        }
        val snapshot=MaxBoostUi(svc).capture(journal)
        val rows=ChallengeStore.rows(svc,date)
        val visibleBinding=if(journal==null)(0 until rows.length()).map{rows.getJSONObject(it)}.filterNot{ReserveDay.handedOver(it)}
            .mapNotNull{MaxBoostCompletionStore.fromRow(it,date)}.singleOrNull{
            MaxBoostDialogPolicy.sameTitle(snapshot.fields,it)&&AnaCalendarDate.same(snapshot.fields["text_date"],it.date)&&
                ChallengeDetailReceipt.attendedOn(snapshot.fields["text_attended"],it.date)
        } else null
        val binding=journal?:visibleBinding?:if(journal==null)confirmLateMax(svc,run,date,snapshot) else null
        if(binding==null){
            FaultStore.maxBoostFailure(svc,run,"MAX_BOOST_DIALOG_DISMISS_FAILED:binding_required_no_reward_amount_guess",snapshot.trace)
            throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","binding_required_no_reward_amount_guess")
        }
        finish(svc,engine,run,binding)
    }
    private fun lateRow(row:JSONObject,date:String):LateMaxRow {
        val ads=row.optJSONArray("ads");val ad=ads?.optJSONObject(ads.length()-1)
        return LateMaxRow(row.optString("key"),row.optString("date"),row.optString("state"),row.optBoolean("joined"),row.optInt("boost",-1),
            PendingInitialJoinStore.isolated(row,date),ad?.optInt("index",-1)?:-1,ads?.length()?:0,ad?.optBoolean("initialJoin",true)?:true,
            ad?.optBoolean("confirmed")?:false,ad?.optBoolean("adDepartureObserved")?:false,ad?.optString("dispatchPhase").orEmpty(),
            ad?.optString("reason").orEmpty(),ad?.optInt("expectedOfferedAfter",-1)?:-1,row.optInt("offeredReward",-1))
    }
    /** User-approved 11/19 (see LateMaxDialogPolicy): bind ANA's own max dialog to the single matching late 5th Boost. */
    private suspend fun confirmLateMax(svc:AutoAccessibilityService,run:String,date:String,snapshot:MaxBoostUiSnapshot):MaxBoostBinding? {
        val frame=snapshot.frame
        if(frame.page!=MaxBoostPage.MAX_DIALOG||!frame.trusted||TokyoDate.of()!=date)return null
        // R5b review 3: last evening's reservations never take part in today's late-receipt uniqueness, and are never written.
        fun list(rows:org.json.JSONArray)=(0 until rows.length()).map{rows.getJSONObject(it)}
        fun lastBinding(r:JSONObject)=r.optJSONArray("ads")?.let{it.optJSONObject(it.length()-1)}?.optJSONObject("officialBinding")
        fun allRowsPick(rows:org.json.JSONArray)=LateMaxDialogPolicy.pick(list(rows).map{lateRow(it,date)},TokyoDate.of(),frame.reward)
        // R5b review 4/6: ANA's own ids decide first. Complete ids that name exactly one today row's last dispatch binding make
        // that row the only candidate (the policy then checks it alone, so another same-amount 5/5 cannot block it). Complete
        // ids that name no today row bind nothing. Without complete ids: the old all-rows uniqueness, reservations included.
        val official=Ui(svc).officialChallengeIdentity()
        fun idRows(rows:org.json.JSONArray)=if(official?.participationId==null)emptyList() else list(rows).filterNot{ReserveDay.handedOver(it)}.filter{r->
            lastBinding(r)?.let{it.optLong("missionId")==official.missionId&&it.optLong("participationId",-1L)==official.participationId}==true}
        val byIds=official?.participationId!=null
        // R5b review 7: the all-rows rule keeps reservations in the ambiguity check but never selects (or writes) one.
        fun todayOnly(rows:org.json.JSONArray,k:String?)=k?.takeIf{key->list(rows).none{it.optString("key")==key&&ReserveDay.handedOver(it)}}
        fun choose(rows:org.json.JSONArray):String? {
            if(byIds){
                // R5b review 8: one hit binds it alone; several hits are ambiguous (stop); only zero hits may fall back.
                val hits=idRows(rows)
                if(hits.size>1)return null
                if(hits.size==1)return LateMaxDialogPolicy.pick(listOf(lateRow(hits.single(),date)),TokyoDate.of(),frame.reward)
                // Old rows saved before dispatch bindings existed: the old all-rows rule, only with no reservation around.
                if(list(rows).any{ReserveDay.handedOver(it)})return null
                return todayOnly(rows,allRowsPick(rows))?.takeIf{k->list(rows).firstOrNull{it.optString("key")==k}?.let{lastBinding(it)}==null}
            }
            if(official!=null&&ReserveHandover.owner(list(rows),official.missionId,official.participationId,date)!=null)return null
            return todayOnly(rows,allRowsPick(rows))
        }
        val key=choose(ChallengeStore.rows(svc,date))?:return null
        // The same max dialog window and amount again before anything is written.
        val again=MaxBoostUi(svc).capture(null).frame
        if(again.page!=MaxBoostPage.MAX_DIALOG||!again.trusted||again.windowId!=frame.windowId||again.reward!=frame.reward)return null
        val saved=ReliableLedger.updateChallenge(svc,date,key){current->
            // Re-check inside the same transaction: nothing else may have changed since the dialog was read (without
            // complete ids, still the all-rows rule, reservations included).
            if(choose(ReliableLedger.challenges(svc,date))!=key||ReserveDay.handedOver(current,date))return@updateChallenge null
            val ads=current.getJSONArray("ads");val ad=ads.getJSONObject(ads.length()-1);val now=System.currentTimeMillis()
            ad.put("previousFailure",ad.optString("reason")).put("state",AdState.REWARD_CONFIRMED.name).put("confirmed",true)
                .put("afterSerial",current.getInt("boost")+2).put("offeredAfter",ad.getInt("expectedOfferedAfter"))
                .put("reason","late_official_max_dialog_unique_pending_exact_reward").put("receiptObservedAt",now)
                .put("firstUnconfirmedAt",ad.optLong("finishedAt")).put("finishedAt",now).put("lateMaxReviewRunId",run)
            // Codex review B8/A8 (3): the late 5/5 leaves the same pending-route mark as the normal one (owner until ROUTED).
            current.put("boost",5).put("state","BOOST_MAX_CONFIRMED").put("maxFinalPending",true).put("offeredReward",ad.getInt("expectedOfferedAfter"))
            current.remove("error");current
        }?:return null
        Logger.i("MAXBOOST","run=$run late_official_max_dialog_bound key=$key reward=${frame.reward}")
        Evidence.write(svc,"late_max_dialog_"+run+".txt","key="+key+";reward="+frame.reward+";JST="+TokyoDate.time()+"\n"+snapshot.trace+"\n"+saved)
        return MaxBoostCompletionStore.fromRow(saved,date)
    }
    internal suspend fun finish(svc:AutoAccessibilityService,engine:AutomationEngine,run:String,row:JSONObject,manualPass:ReserveDay.Pass?=null,
        shared:SharedChallengeContinuation.Original?=null,sharedLive:(()->Boolean)?=null,
        currentQueue:CurrentTravelQueueProof?=null){
        val binding=(if(shared==null)MaxBoostCompletionStore.fromRow(row,ReserveDay.ledgerDay()) else shared.completedBinding(row))
            ?:throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","saved_boost5_receipt_not_bound")
        finish(svc,engine,run,binding,manualPass,shared,sharedLive,currentQueue)
    }
    private suspend fun finish(svc:AutoAccessibilityService,engine:AutomationEngine,run:String,binding:MaxBoostBinding,manualPass:ReserveDay.Pass?=null,
        shared:SharedChallengeContinuation.Original?=null,sharedLive:(()->Boolean)?=null,
        currentQueue:CurrentTravelQueueProof?=null){
        val screen=MaxBoostUi(svc)
        val protectedFrame=if(shared==null)null else screen.capture(binding).frame
        val todayRow=if(shared==null&&manualPass==null&&ReserveDay.active==null&&
            (currentQueue==null||currentQueue.verifiedToday)&&AutoAccessibilityService.nativeTodayScopeDay()==binding.date)
            ReliableLedger.existingDayReviewRow(svc,binding.date,binding.key)
                ?.takeIf{it.optString("ordinaryLiveJoinNonce").isNotBlank()&&MaxBoostCompletionStore.fromRow(it,binding.date)==binding}
        else null
        val todayOwner=todayRow?.let{row->
            val last=row.optJSONArray("ads")?.optJSONObject(binding.adIndex-1)
            CheckinRuntime.ownership.owner()?.takeIf{token->
                token.app=="ANA"&&token.run==AutoAccessibilityService.currentRunId&&last!=null&&last.optBoolean("confirmed")&&
                    last.optJSONObject("officialBinding")?.optString("controllerRun")==token.run
            }
        }
        val strictOwner=todayOwner?:currentQueue?.owner
        val strictSession=currentQueue?.session?:todayOwner?.let{owner->owner.run+":"+todayRow?.optString("ordinaryLiveJoinNonce")}
        val queueIdentity=if(strictOwner==null)null else{
            val row=(todayRow?:ChallengeStore.find(svc,binding.date,binding.key))
                ?:throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","current_q_saved_row_missing")
            val last=row.optJSONArray("ads")?.optJSONObject(binding.adIndex-1)
                ?:throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","current_q_saved_receipt_missing")
            OfficialChallengeBinding.participation(row,last)?.copy(boostCount=5)
                ?:throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","current_q_saved_participation_unverified")
        }
        suspend fun currentQueueMax(frame:MaxBoostFrame):Boolean {
            val owner=strictOwner?:return false
            fun own()=CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&owner.run==AutoAccessibilityService.currentRunId&&
                (currentQueue==null||currentQueue.live(svc))&&
                (todayOwner==null||ReserveDay.active==null&&AutoAccessibilityService.nativeTodayScopeDay()==binding.date)
            val identity=queueIdentity?:return false
            val generation=DetailEvents.generation()
            if(!own()||frame.page!=MaxBoostPage.MAX_DIALOG||!frame.trusted||!frame.ready||
                frame.reward!=binding.reward||!GridOriginalFront.clear(svc,frame.windowId))return false
            val actual=Ui(svc).officialChallengeIdentity()?:return false
            return actual.boostCount==5&&identity.sameParticipation(actual)&&own()&&
                screen.capture(binding).frame==frame&&DetailEvents.generation()==generation
        }
        suspend fun exactSharedMax(frame:MaxBoostFrame):Boolean {
            val original=shared?:return true
            if(protectedFrame?.windowId!=frame.windowId||!frame.trusted||frame.page!=MaxBoostPage.MAX_DIALOG||
                sharedLive?.invoke()!=true||!GridOriginalFront.clear(svc,frame.windowId))return false
            val official=Ui(svc).officialChallengeIdentity()?:return false
            return official.boostCount==5&&original.identity.sameParticipation(official)&&
                sharedLive?.invoke()==true&&screen.capture(binding).frame==frame
        }
        if(protectedFrame!=null&&!exactSharedMax(protectedFrame))
            throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","shared_original_max_identity_unverified")
        suspend fun currentManual()=manualPass!=null&&ReserveDay.active===manualPass&&binding.date==manualPass.target&&
            ReserveDay.beforeNewUnit(binding.date)&&ReserveDay.active===manualPass
        fun liveNow()=(shared==null||sharedLive?.invoke()==true)&&(currentQueue==null||currentQueue.live(svc))&&
            (todayOwner==null||todayOwner.run==AutoAccessibilityService.currentRunId&&
                CheckinRuntime.ownership.valid(todayOwner,SystemClock.elapsedRealtime())&&ReserveDay.active==null&&
                AutoAccessibilityService.nativeTodayScopeDay()==binding.date)&&
            !AutoAccessibilityService.stopRequested&&ReserveDay.live(binding.date)&&AutoAccessibilityService.isConnected()&&
            !(svc.getSystemService(android.content.Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked
        fun safeMeasuredFrame(f:MaxBoostFrame,generation:Long,safety:Long):Boolean =
            liveNow()&&DetailEvents.generation()==generation&&AccountSafetyStore.changeSerial==safety&&
                GridOriginalFront.clear(svc,f.windowId)&&screen.capture(binding).frame==f&&
                runCatching{AccountRiskPolicy.detect(AccountSafety.frame(svc))==null}.getOrDefault(false)&&
                DetailEvents.generation()==generation&&AccountSafetyStore.changeSerial==safety&&liveNow()
        var issuedTodayMax:Pair<TodayMaxInput.Key,String>?=null
        var todayPhysical:MaxBoostEdge?=null;var todayGeneration=-1L;var todayForeign=-1L;var todaySession=""
        var todayActivity="";var todayEvent:ForegroundActivityEvent?=null;var uncertainPost:Pair<MaxBoostFrame,()->Boolean>?=null
        var verifiedTodayList:(()->Boolean)?=null
        val port=object:MaxBoostCompletionPort {
            override fun now()=SystemClock.elapsedRealtime()
            override fun allowed()=liveNow()&&AccountSafety.authorize(svc,"max_boost_completion")
            override suspend fun ensureDurableBinding(){
                if(strictOwner==null){MaxBoostCompletionStore.begin(svc,binding);return}
                val start=screen.capture(binding).frame
                val generation=DetailEvents.generation()
                val safety=AccountSafetyStore.changeSerial
                if(!currentQueueMax(start)||!allowed())
                    throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","current_queue_true_max_identity_unverified")
                if(todayOwner!=null)MaxBoostCompletionStore.beginVerifiedToday(svc,binding,checkNotNull(strictSession)){
                    safeMeasuredFrame(start,generation,safety)
                }else MaxBoostCompletionStore.beginOwnedQueue(svc,binding,checkNotNull(currentQueue)){
                    safeMeasuredFrame(start,generation,safety)
                }
            }
            override fun persistedAttempts()=MaxBoostCompletionStore.read(svc,binding)!!.optInt("attempts")
            override fun persistedResumeRequested()=MaxBoostCompletionStore.read(svc,binding)!!.optBoolean("finalResumeRequested")
            override suspend fun frame():MaxBoostFrame {
                val snap=screen.capture(binding);val f=snap.frame
                val action=todayPhysical
                if((todayOwner==null&&currentQueue?.verifiedToday!=true)||!MaxBoostDialogPolicy.safePost(f.page)||
                    action==null||action==MaxBoostEdge.ACCEPTED)return f
                fun sameOwner()=allowed()&&DetailEvents.generation()>todayGeneration&&
                    svc.anaForeignWindowSequence.get()==todayForeign&&svc.resumeObservationSession==todaySession&&
                    AutoAccessibilityService.foregroundActivity==todayActivity&&stillNativeHost(todayEvent,svc.activityEvent)
                if(action!=MaxBoostEdge.OWN_ENTERED_UNCERTAIN||f.page!=MaxBoostPage.DETAIL||!sameOwner())return f.copy(trusted=false)
                val existing=uncertainPost
                if(existing?.first==f&&existing.second())return f
                val proof=uncertainDetail(svc,{screen.capture(binding)},Ui(svc),snap,binding.title,binding.date,queueIdentity,::sameOwner)
                    ?:return f.copy(trusted=false)
                uncertainPost=f to proof
                return f
            }
            override suspend fun reserveAttempt(number:Int){
                if(strictOwner!=null&&number!=1)
                    throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","current_queue_single_max_input_only")
                if(manualPass!=null&&!currentManual())throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","manual_authority_expired")
                check(MaxBoostCompletionStore.valid(svc,binding)){"MAX_BOOST_DIALOG_DISMISS_FAILED:binding_changed_before_action"}
                // R5b review 8: on a day after a reservation pass, a same-amount max dialog may be the reservation's. Today's
                // journal spends no attempt and taps nothing unless ANA's own ids prove the dialog is its row's.
                if(todayOwner==null&&ReserveDay.active==null&&ReserveHandover.hasHandover(svc,binding.date)&&!ReserveHandover.journalOwnsNow(svc,binding.key,binding.date))
                    throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","reserve_handover_dialog_owner_unproven")
                MaxBoostCompletionStore.update(svc,binding){j->
                    check(MaxBoostCompletionStore.allowsMaxIntent(j,strictSession,number)){
                        "MAX_BOOST_DIALOG_DISMISS_FAILED:exact_measured_max_intent_not_authorized"}
                    val actions=j.optJSONArray("actions")?:org.json.JSONArray().also{j.put("actions",it)}
                    actions.put(JSONObject().put("attempt",number).put("intentAt",System.currentTimeMillis()).put("result","PENDING"))
                    j.put("attempts",number).put("phase","DISMISS_PENDING")
                }
            }
            override suspend fun click(frame:MaxBoostFrame,number:Int):MaxBoostClick {
                if(manualPass!=null&&!currentManual())throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","manual_authority_expired")
                if(strictOwner!=null){
                    val generation=DetailEvents.generation()
                    val safety=AccountSafetyStore.changeSerial
                    if(number!=1||!allowed()||!currentQueueMax(frame)||!safeMeasuredFrame(frame,generation,safety))
                        return MaxBoostClick("NONE",false,null,"current_queue_max_changed")
                    val node=screen.exactCurrentOk(frame)?:return MaxBoostClick("NONE",false,null,"current_native_OK_missing")
                    fun exact()=safeMeasuredFrame(frame,generation,safety)&&screen.exactCurrentOk(frame)==node
                    val ui=Ui(svc)
                    if(todayOwner!=null||currentQueue?.verifiedToday==true){
                        val same=queueIdentity?:return MaxBoostClick("NONE",false,null,"current_native_MAX_identity_missing")
                        val key=Cat.ofName(binding.cat)?.let{TodayMaxInput.Key.of(binding.date,it,binding.title,binding.meters,same.missionId,same.participationId)}
                            ?:return MaxBoostClick("NONE",false,null,"current_native_MAX_identity_missing")
                        var edge=TodayMaxInput.Result.KNOWN_ZERO
                        val foreign=svc.anaForeignWindowSequence.get();val session=svc.resumeObservationSession
                        val host=AutoAccessibilityService.foregroundActivity;val rawEvent=svc.activityEvent
                        ui.clickExactSemanticOwnedAtBoundary(node,strictOwner,::exact){live,emit->
                            val nonce=java.util.UUID.randomUUID().toString()
                            edge=TodayMaxInput.send(svc,key,nonce,live,emit)
                            if(edge==TodayMaxInput.Result.ACCEPTED||edge==TodayMaxInput.Result.OWN_ENTERED_UNCERTAIN)
                                issuedTodayMax=key to nonce
                            edge==TodayMaxInput.Result.ACCEPTED
                        }
                        val typed=when(edge){
                            TodayMaxInput.Result.KNOWN_ZERO->MaxBoostEdge.KNOWN_ZERO
                            TodayMaxInput.Result.HELD_OR_UNCERTAIN->MaxBoostEdge.HELD_OR_UNCERTAIN
                            TodayMaxInput.Result.OWN_ENTERED_UNCERTAIN->MaxBoostEdge.OWN_ENTERED_UNCERTAIN
                            TodayMaxInput.Result.ACCEPTED->MaxBoostEdge.ACCEPTED
                        }
                        todayPhysical=typed;todayGeneration=generation;todayForeign=foreign;todaySession=session;todayActivity=host;todayEvent=rawEvent
                        return typed.asClick()
                    }
                    val sent=ui.clickExactSemanticOwned(node,strictOwner,::exact)
                    return MaxBoostClick("NATIVE_ACTION_CLICK",sent,null,"fresh_official_postcondition_still_required")
                }
                if(shared==null)return screen.click(binding,frame,number)
                val generation=DetailEvents.generation()
                if(!exactSharedMax(frame)||DetailEvents.generation()!=generation)
                    throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","shared_original_max_identity_changed")
                return screen.click(binding,frame,number){
                    allowed()&&DetailEvents.generation()==generation&&GridOriginalFront.clear(svc,frame.windowId)
                }
            }
            override suspend fun actionResult(number:Int,result:MaxBoostClick){
                MaxBoostCompletionStore.update(svc,binding){j->
                    val actions=j.getJSONArray("actions")
                    val action=actions.getJSONObject(if(todayOwner!=null||currentQueue?.verifiedToday==true)actions.length()-1 else number-1)
                    action.put("method",result.method).put("dispatched",result.dispatched).put("completed",result.completed?:JSONObject.NULL).put("detail",result.detail).put("result","OBSERVED")
                }
                Logger.i("MAXBOOST","run=$run key=${binding.key} attempt=$number outcome=$result")
            }
            override suspend fun reconsiderUnsent(number:Int,result:MaxBoostClick):Boolean {
                if((todayOwner==null&&currentQueue?.verifiedToday!=true)||strictSession==null||number!=1||
                    result.method!="NONE"||!allowed())return false
                var cleared=false
                MaxBoostCompletionStore.update(svc,binding){j->
                    val actions=j.optJSONArray("actions")?:return@update
                    val last=actions.optJSONObject(actions.length()-1)?:return@update
                    if(allowed()&&MaxBoostCompletionStore.measuredSession(j)==strictSession&&j.optInt("attempts")==1&&
                        last.optString("result")=="OBSERVED"&&last.optString("method")=="NONE"&&
                        !last.optBoolean("dispatched")&&last.optInt("attempt")==1&&
                        (0 until actions.length()-1).none{actions.optJSONObject(it)?.optString("result")=="KNOWN_ZERO"}){
                        last.put("result","KNOWN_ZERO");j.put("attempts",0);cleared=true
                    }
                }
                return cleared&&MaxBoostCompletionStore.read(svc,binding)?.optInt("attempts")==0
            }
            override suspend fun resumeFinalDialog():Boolean {
                if(shared!=null||manualPass!=null||currentQueue!=null)return false
                val active=ReserveDay.active
                if(active?.gridContinue!=null||active?.manualUnit!=null)return false
                val day=active?.runDay?:binding.date
                val audit=CurrentOfficialResume.Audit(binding.date,binding.title,binding.meters,null,null,
                    binding.adRun+"|"+binding.adIndex+"|"+binding.adStarted,"historical_MAX_binding")
                return when(ChallengeTaskController(svc).resumeCurrentOfficial(day,engine,NativeResumeHandler.Entry.MAX_FINAL,
                    active,listOf(audit),ingressCaps=currentQueue?.scope?.limits,mayProceed=::allowed)){
                    CurrentOfficialResume.Outcome.ROUTED->throw CurrentOfficialRouted()
                    CurrentOfficialResume.Outcome.HELD->throw NativeResumeEpisode.PendingOutcome()
                    CurrentOfficialResume.Outcome.NOT_SENT->false
                }
            }
            override suspend fun dismissed(page:MaxBoostPage){
                if(todayPhysical==MaxBoostEdge.OWN_ENTERED_UNCERTAIN)return // No pre-route legacy writes for false delivery.
                check(MaxBoostCompletionStore.valid(svc,binding)){"MAX_BOOST_DIALOG_DISMISS_FAILED:binding_changed_after_close"}
                MaxBoostCompletionStore.update(svc,binding){it.put("phase","DISMISSED").put("verifiedPage",page.name)}
                // Codex review A5: the final dialog closed and verified ends any interruption this row counted (row account only).
                runCatching{ReliableLedger.updateChallenge(svc,binding.date,binding.key){cur->ResumeQuota.settle(cur);cur}}
                Logger.i("MAXBOOST","run=$run key=${binding.key} closed_verified=true page=$page")
            }
            override suspend fun restoreCategory(cat:String,page:MaxBoostPage):Boolean {
                val c=Cat.ofName(cat)?:return false
                if(manualPass!=null)return ManualTomorrowPolicy.observedMaxReturn(page,::currentManual){engine.manualReturnedCategory(c)}
                if(shared!=null||strictOwner!=null){
                    val strictIdentity=shared?.identity?:queueIdentity?:return false
                    return SharedChallengeContinuation.returnToMeasuredList(page,{
                        val actual=screen.capture(binding).frame
                        val generation=DetailEvents.generation()
                        val safety=AccountSafetyStore.changeSerial
                        if(!actual.trusted||actual.page!=MaxBoostPage.DETAIL||!allowed()||
                            !GridOriginalFront.clear(svc,actual.windowId))return@returnToMeasuredList false
                        val ui=Ui(svc)
                        val official=ui.officialChallengeIdentity()?:return@returnToMeasuredList false
                        fun exactDetail()=if(strictOwner!=null)safeMeasuredFrame(actual,generation,safety)&&
                             (todayPhysical!=MaxBoostEdge.OWN_ENTERED_UNCERTAIN||uncertainPost?.second?.invoke()==true)
                            else allowed()&&DetailEvents.generation()==generation&&
                                GridOriginalFront.clear(svc,actual.windowId)&&screen.capture(binding).frame==actual
                        if(!strictIdentity.sameParticipation(official)||!exactDetail())return@returnToMeasuredList false
                        val close=ui.foregroundNodes().singleOrNull{it.windowId==actual.windowId&&
                            it.viewIdResourceName==MaxBoostDialogPolicy.PACKAGE+":id/close"&&
                            it.isVisibleToUser&&it.isEnabled&&it.isClickable}?:return@returnToMeasuredList false
                        val sent=if(strictOwner==null)ui.clickSemanticSent(close,::exactDetail)
                            else ui.clickExactSemanticOwned(close,strictOwner,::exactDetail)
                        if(!sent)return@returnToMeasuredList false
                        delay(1300)
                        true
                    },{
                        if(strictOwner==null)engine.observeSharedCategory(c,binding.date,::allowed,ReserveDay.active?.takeIf{it.target==binding.date})
                        else{
                            val list=engine.measureCurrentOfficialList(setOf(c),binding.date,live=::allowed)
                             val accepted=list!=null&&engine.acceptCurrentOfficialList(list,live=::allowed)
                             if(!accepted||list==null)false
                             else if(todayPhysical==MaxBoostEdge.OWN_ENTERED_UNCERTAIN){
                                 val current=engine.observeSharedCategoryStamp(c,binding.date,::allowed,menu=true)
                                 verifiedTodayList=current?.let{engine.pinTodaySharedList(it,::allowed)}
                                 verifiedTodayList?.invoke()==true
                             }else true
                        }
                    })
                }
                var attempt=0
                while(true){
                    if(!allowed()||visible(svc))return false
                    attempt++
                    // R5b: a reserved card's final OK returns to the same category on the 明日 page, re-verified there.
                    try{
                        if(ReserveDay.reserving(binding.date))return engine.prepareTomorrowCategory(c)
                        if(page==MaxBoostPage.DETAIL){
                            val actual=screen.capture(binding).frame
                            if(actual.page==MaxBoostPage.DETAIL&&actual.trusted){
                                val ui=Ui(svc)
                                val close=ui.foregroundNodes().singleOrNull{it.windowId==actual.windowId&&
                                    it.viewIdResourceName==MaxBoostDialogPolicy.PACKAGE+":id/close"&&
                                    it.isVisibleToUser&&it.isEnabled&&it.isClickable}
                                if(close!=null&&ui.clickSemanticSent(close){allowed()&&screen.capture(binding).frame==actual})delay(1300)
                            }
                        }
                        if(!allowed()||visible(svc))return false
                        return engine.keepTodayCategory(c)||engine.prepareFilteredCategory(c,allowLoginSubmission=false)
                    }
                    catch(t:MaxBoostCompletionFailure){throw t}
                    catch(t:Exception){
                        Logger.w("MAXBOOST","category restore failed: "+t.message+" attempt=$attempt")
                        if(!MaxBoostDialogPolicy.retryCategoryRestore(attempt,t.message))return false
                        delay(1500)
                    }
                }
            }
            override suspend fun routed(){
                fun still()=liveNow()&&(todayPhysical!=MaxBoostEdge.OWN_ENTERED_UNCERTAIN||verifiedTodayList?.invoke()==true)
                check(still()){"MAX_BOOST_CATEGORY_RESTORE_FAILED:actual_owned_list_no_longer_same"}
                if(!MaxBoostCompletionStore.routedVerified(svc,binding,::still))
                    throw MaxBoostCompletionFailure("MAX_BOOST_CATEGORY_RESTORE_FAILED","actual_owned_list_no_longer_same")
                issuedTodayMax?.let{(key,nonce)->TodayMaxInput.routed(svc,key,nonce,::still)}
                Logger.i("MAXBOOST","run=$run key=${binding.key} category=${binding.cat} today_verified=true continue_scan=true")
            }
            override suspend fun failure(code:String,detail:String){
                MaxBoostCompletionStore.update(svc,binding){it.put("phase","FAILED").put("failure","$code:$detail")}
                FaultStore.maxBoostFailure(svc,run,"$code:$detail","key=${binding.key};"+screen.capture(binding).trace+";actions="+MaxBoostCompletionStore.read(svc,binding)?.optJSONArray("actions"))
            }
            override suspend fun pause(ms:Long){delay(ms)}
        }
        try{MaxBoostCompletionFlow(binding,port).run()}
        catch(_:CurrentOfficialRouted){return} // current scoped outcome is not a verified receipt for the old MAX binding
        catch(t:MaxBoostCompletionFailure){throw t}
        catch(t:Exception){
            if(t is kotlinx.coroutines.CancellationException||t is NativeResumeEpisode.PendingOutcome)throw t
            FaultStore.maxBoostFailure(svc,run,"MAX_BOOST_DIALOG_DISMISS_FAILED:"+t.javaClass.simpleName,screen.capture(binding).trace)
            throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED",t.message?:t.javaClass.simpleName)
        }
    }
    fun refuseGenericNavigation(svc:AutoAccessibilityService):Nothing {
        FaultStore.maxBoostFailure(svc,AutoAccessibilityService.currentRunId,"MAX_BOOST_DIALOG_DISMISS_FAILED:still_visible_before_navigation",MaxBoostUi(svc).capture().trace)
        throw MaxBoostCompletionFailure("MAX_BOOST_DIALOG_DISMISS_FAILED","still_visible_before_navigation")
    }
}
