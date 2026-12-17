package com.anapocket.auto

/** Pure completion protocol. No advertisement dispatch or ledger mutation is exposed by this port. */
enum class MaxBoostPage { MAX_DIALOG, RESUME_PROMPT, DETAIL, LIST, HOME, OTHER }
data class MaxBoostBinding(val date:String,val key:String,val cat:String,val title:String,val meters:Int,
    val adRun:String,val adIndex:Int,val adStarted:Long,val reward:Int,val adsDigest:String)
data class MaxBoostFrame(val page:MaxBoostPage,val windowId:Int,val signature:String,val trusted:Boolean=true,
    val controls:Int=1,val ready:Boolean=true,val reward:Int?=null)
data class MaxBoostClick(val method:String,val dispatched:Boolean,val completed:Boolean?,val detail:String="")
data class MaxBoostCompletionResult(val page:MaxBoostPage,val attempts:Int,val categoryVerified:Boolean=true)
class MaxBoostCompletionFailure(val code:String,detail:String):IllegalStateException("$code:$detail")

object MaxBoostDialogPolicy {
    const val PACKAGE="us.ana_pocket.ANAPocket"
    const val ACTIVITY="us.ana_pocket.ANAPocket.views.home.HomeActivity"
    const val MAX_ATTEMPTS=3
    const val CLOSED_UNROUTED="CLOSED_ROUTE_UNVERIFIED"
    fun closedToday(phase:String?)=phase=="ROUTED"||phase==CLOSED_UNROUTED
    /** Restoring the category filter only re-selects a native filter chip; nothing is submitted, so one fresh try is safe. */
    const val CATEGORY_RESTORE_ATTEMPTS=2
    private val retryableCategory=Regex("^(category_selection_not_verified_|category_icon_not_found_|category_strip_|category_all_reset_not_observed|native_category_strip_not_observed)")
    fun retryCategoryRestore(attempt:Int,message:String?)=
        attempt<CATEGORY_RESTORE_ATTEMPTS&&message!=null&&retryableCategory.containsMatchIn(message)
    /**
     * 12/17 12:43: once a category has no card left for tomorrow ANA draws its icon grey, so it can no longer be selected.
     * The reserved card's dialog was already verified closed; the pass opens its next card by title and needs no such filter.
     */
    fun reservedCategoryGone(reserving:Boolean,cat:String,message:String?)=reserving&&message=="category_strip_no_movement_"+cat
    /** A reservation whose final dialog was verified closed holds no later card, whatever its category route did. */
    fun reservationClosed(reserved:Boolean,verifiedPage:String)=reserved&&verifiedPage.isNotEmpty()
    const val RESUME_COPY="ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？"
    fun nativeHost(eventClass:String)=eventClass in setOf(ACTIVITY,"androidx.activity.ComponentDialog","android.app.AlertDialog","androidx.appcompat.app.AlertDialog")
    fun resumeShape(pkg:String?,activity:String,foreground:Boolean,ids:Set<String>,labels:List<String>)=
        pkg==PACKAGE&&nativeHost(activity)&&foreground&&RESUME_COPY in labels&&"再開する" in labels&&"やめる" in labels&&
            setOf("android:id/message","android:id/button1","android:id/button2").all{it in ids}
    fun completedRestartAllowed(sameDay:Boolean,bound:Boolean,unresolved:Boolean,sdk:Boolean,used:Boolean,daily:Int,live:Boolean)=
        sameDay&&bound&&!unresolved&&!sdk&&!used&&daily<3&&live
    /** Codex review B4: ANA's own title of the bound card, compared as the full normalized title (full-width digits too). */
    fun sameTitle(fields:Map<String,String>,binding:MaxBoostBinding)=fields["text_name"]?.let{Cards.sameListTitle(it,binding.title)}==true
    /**
     * The native detail sheet's ids (same set as [HomeNavigationPolicy.nativeDetail]) showing the bound card's own title
     * as a visible label, with no system dialog over it.
     */
    fun boundDetailShape(ids:Set<String>,labels:List<String>,fields:Map<String,String>,binding:MaxBoostBinding):Boolean {
        val localIds=ids.map{it.substringAfterLast('/')}.toSet()
        return localIds.containsAll(setOf("design_bottom_sheet","text_name","text_date","close"))&&!localIds.contains("image_close")&&
            ids.none{it=="android:id/message"||it.startsWith("android:id/button")}&&
            !AdSignals.receipt(labels)&&sameTitle(fields,binding)&&labels.any{Cards.sameListTitle(it,binding.title)}
    }
    fun resumeIdentity(fields:Map<String,String>,binding:MaxBoostBinding)=
        sameTitle(fields,binding)&&AnaCalendarDate.same(fields["text_date"],binding.date)&&
            ChallengeDetailReceipt.attendedOn(fields["text_attended"],binding.date)
    fun finalResumeAllowed(bound:Boolean,sameDay:Boolean,unresolved:Boolean,sdk:Boolean,used:Boolean,visibleIdentity:Boolean)=
        bound&&sameDay&&!unresolved&&!sdk&&!used&&visibleIdentity
    const val DISMISS_MS=18_000L
    fun hasCopy(labels:List<String>):Boolean {
        val text=labels.joinToString("").replace(Regex("\\s+"),"")
        return text.contains("チャレンジ達成後の報酬が最大値に到達しました！") ||
            text.contains("チャレンジ達成後の報酬が最大値に到達しました!")
    }
    fun nativeShape(pkg:String?,activity:String,foreground:Boolean,ids:Set<String>,labels:List<String>):Boolean =
        pkg==PACKAGE&&nativeHost(activity)&&foreground&&hasCopy(labels)&&
            listOf("title_count","current_point","boost_list","button_no","button_no_text").all{PACKAGE+":id/"+it in ids}
    fun savedTask(date:String,today:String,key:String,cat:String,title:String,meters:Int,joined:Boolean,boost:Int,
        state:String,adRun:String,index:Int,start:Long,lastConfirmed:Boolean,reward:Int):Boolean =
        date==today&&key==cat+"|"+title&&cat in setOf("WALK","BIKE","CAR","MOV_ANY","SHINKANSEN","FLIGHT")&&
            title.isNotBlank()&&meters>0&&joined&&boost==5&&state in setOf("BOOST_MAX_CONFIRMED","JOINED")&&
            adRun.startsWith("CH")&&index>0&&start>0&&lastConfirmed&&reward>0
    fun action(number:Int,containerClickable:Boolean,textClickable:Boolean):String =
        if(number==1&&containerClickable)"NATIVE_CONTAINER" else if(number==1&&textClickable)"NATIVE_TEXT" else "GESTURE"
    fun classify(pkg:String?,activity:String,foreground:Boolean,ids:Set<String>,labels:List<String>,fields:Map<String,String>,binding:MaxBoostBinding?):MaxBoostPage {
        if(pkg!=PACKAGE||!foreground)return MaxBoostPage.OTHER
        val localIds=ids.map{it.substringAfterLast('/')}.toSet()
        // Codex review B5 (6): ANA's detail sheet of the bound card whose title carries a tag (e.g. 【クーポン】…), which the
        // strict list title reader does not accept, is the same sheet when its full normalized title is the bound one.
        // Codex review B6 (6): with a binding, only the bound gate (bound title, no system dialog, no receipt) decides; the
        // older list-title reader alone never makes a sheet with a system dialog over it this card's DETAIL.
        val detail=if(binding!=null)boundDetailShape(ids,labels,fields,binding) else HomeNavigationPolicy.nativeDetail(pkg,labels,localIds)
        // Restoring an existing ANA task may leave our MainActivity as the last event class.
        // Only the exact saved native detail can override that stale controller event.
        if(!nativeHost(activity))return if(activity=="com.anapocket.auto.MainActivity"&&binding!=null&&detail&&
            resumeIdentity(fields,binding)&&!hasCopy(labels)&&RESUME_COPY !in labels&&
            ids.none{it=="android:id/message"||it.startsWith("android:id/button")})MaxBoostPage.DETAIL else MaxBoostPage.OTHER
        if(resumeShape(pkg,activity,foreground,ids,labels))return MaxBoostPage.RESUME_PROMPT
        if(hasCopy(labels))return MaxBoostPage.MAX_DIALOG
        if(detail)return if(binding==null||
            sameTitle(fields,binding)&&ReserveDay.detailDate(fields["text_date"],labels,binding.date))MaxBoostPage.DETAIL else MaxBoostPage.OTHER
        if(ids.any{it in setOf("android:id/message","android:id/button1","android:id/button2",PACKAGE+":id/image_close",PACKAGE+":id/title_count",PACKAGE+":id/title_join",PACKAGE+":id/button_no",PACKAGE+":id/button_no_text")})return MaxBoostPage.OTHER
        if(labels.any{it in setOf("参加可能","参加中","履歴")}&&ids.any{it==PACKAGE+":id/list"||it==PACKAGE+":id/category_filter_compose_view"})return MaxBoostPage.LIST
        if(HomeNavigationPolicy.nativeHome(pkg,labels))return MaxBoostPage.HOME
        return MaxBoostPage.OTHER
    }
    fun blocksRoutine(result:String,pending:Boolean)=pending||result.contains("MAX_BOOST_")
    fun safePost(page:MaxBoostPage)=page in setOf(MaxBoostPage.DETAIL,MaxBoostPage.LIST,MaxBoostPage.HOME)
    fun canDeferFromCurrentPage(dismissed:MaxBoostPage,current:MaxBoostPage,stalled:Int):Boolean =
        dismissed in setOf(MaxBoostPage.HOME,MaxBoostPage.LIST)&&current in setOf(MaxBoostPage.HOME,MaxBoostPage.LIST)&&
            (dismissed!=MaxBoostPage.LIST||current!=MaxBoostPage.LIST||stalled==CATEGORY_RESTORE_ATTEMPTS)
    fun minimalFits(existing:Long,bytes:Int)=existing>=0&&bytes in 1..8192&&existing+bytes<=64L*1024
}
interface MaxBoostCompletionPort {
    fun now():Long
    fun allowed():Boolean
    suspend fun ensureDurableBinding()
    fun persistedAttempts():Int
    fun persistedResumeRequested():Boolean = false
    suspend fun frame():MaxBoostFrame
    suspend fun reserveAttempt(number:Int)
    suspend fun click(frame:MaxBoostFrame,number:Int):MaxBoostClick
    suspend fun actionResult(number:Int,result:MaxBoostClick)
    suspend fun resumeFinalDialog():Boolean = false
    /** Codex review A4: the last refusal was the shared 再開 quota or another card's open interruption, not identity. */
    fun resumeHeldByQuota():Boolean = false
    suspend fun dismissed(page:MaxBoostPage)
    suspend fun restoreCategory(cat:String,page:MaxBoostPage):Boolean
    /** Not a successful route: only the live today sweep can defer a verified closed LIST. */
    suspend fun deferClosedList(window:Int):Boolean = false
    suspend fun deferClosedHome(window:Int):Boolean = false
    suspend fun routed()
    suspend fun failure(code:String,detail:String)
    suspend fun pause(ms:Long)
}
class MaxBoostCompletionFlow(private val binding:MaxBoostBinding,private val port:MaxBoostCompletionPort) {
    private suspend fun fail(code:String,detail:String):Nothing {
        port.failure(code,detail);throw MaxBoostCompletionFailure(code,detail)
    }
    suspend fun run():MaxBoostCompletionResult {
        port.ensureDurableBinding() // A failed durable save must prevent every click.
        var attempts=port.persistedAttempts();val start=port.now()
        var signature="";var stableSince=start;var lastClick=-10_000L;var otherSince:Long?=null;var resumed=port.persistedResumeRequested()
        while(port.now()-start<MaxBoostDialogPolicy.DISMISS_MS){
            if(!port.allowed())fail("MAX_BOOST_DIALOG_DISMISS_FAILED","stopped_date_permission_or_safety_changed")
            val f=port.frame()
            if(f.signature!=signature){signature=f.signature;stableSince=port.now()}
            when(f.page){
                MaxBoostPage.MAX_DIALOG -> {
                    otherSince=null
                    if(!f.trusted||f.reward!=binding.reward)fail("MAX_BOOST_DIALOG_DISMISS_FAILED","window_or_bound_reward_mismatch")
                    if(f.controls>1)fail("MAX_BOOST_DIALOG_DISMISS_FAILED","ambiguous_ok_controls")
                    if(f.controls==1&&f.ready&&port.now()-stableSince>=300&&port.now()-lastClick>=2500){
                        if(attempts>=MaxBoostDialogPolicy.MAX_ATTEMPTS)fail("MAX_BOOST_DIALOG_DISMISS_FAILED","attempt_budget_exhausted")
                        if(port.now()-start>MaxBoostDialogPolicy.DISMISS_MS-3500)fail("MAX_BOOST_DIALOG_DISMISS_FAILED","insufficient_time_for_bounded_gesture")
                        attempts++;port.reserveAttempt(attempts)
                        val outcome=port.click(f,attempts);port.actionResult(attempts,outcome)
                        // Dispatch/callback success is only telemetry. The next native page is the postcondition.
                        lastClick=port.now();signature=""
                    }
                }
                MaxBoostPage.RESUME_PROMPT -> {
                    otherSince=null
                    if(!f.trusted)fail("MAX_BOOST_DIALOG_DISMISS_FAILED","untrusted_final_resume_window")
                    if(port.now()-stableSince>=300){
                        if(resumed||!port.resumeFinalDialog())fail("MAX_BOOST_DIALOG_DISMISS_FAILED",
                            if(!resumed&&port.resumeHeldByQuota())"final_resume_held_by_tap_quota_or_other_interruption" else "final_resume_identity_or_dispatch_not_verified")
                        resumed=true;signature="";port.pause(650)
                    }
                }
                MaxBoostPage.DETAIL,MaxBoostPage.LIST,MaxBoostPage.HOME -> {
                    otherSince=null
                    if(!f.trusted)fail("MAX_BOOST_DIALOG_DISMISS_FAILED","untrusted_post_window")
                    if(port.now()-stableSince>=300){
                        if(resumed&&f.page!=MaxBoostPage.DETAIL)fail("MAX_BOOST_DIALOG_DISMISS_FAILED","resumed_task_detail_identity_not_verified")
                        port.dismissed(f.page)
                        if(!port.restoreCategory(binding.cat,f.page)){
                            if(f.windowId>=0&&port.allowed()&&when(f.page){
                                MaxBoostPage.LIST->port.deferClosedList(f.windowId)
                                MaxBoostPage.HOME->port.deferClosedHome(f.windowId)
                                else->false
                            })
                                return MaxBoostCompletionResult(f.page,attempts,categoryVerified=false)
                            fail("MAX_BOOST_CATEGORY_RESTORE_FAILED","native_category_or_today_not_verified")
                        }
                        if(!port.allowed())fail("MAX_BOOST_CATEGORY_RESTORE_FAILED","stopped_date_permission_or_safety_changed_before_continuation")
                        port.routed();return MaxBoostCompletionResult(f.page,attempts)
                    }
                }
                MaxBoostPage.OTHER -> {
                    if(otherSince==null)otherSince=port.now()
                    if(port.now()-otherSince!!>=3000)fail("MAX_BOOST_DIALOG_DISMISS_FAILED","unknown_post_page_no_back_or_relaunch")
                }
            }
            port.pause(250)
        }
        fail("MAX_BOOST_DIALOG_DISMISS_FAILED","bounded_wait_expired")
    }
}
