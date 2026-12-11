package com.anapocket.auto

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** How far ahead a claim deadline may lie for the card to be claimed now (user, 11/23: judged by the deadline). */
enum class RewardRange(val days:Int?,val label:String){
    TODAY(0,"今天到期"),WEEK(7,"7天内到期"),MONTH(30,"30天内到期"),ALL(null,"全部");
    companion object{fun of(name:String?)=values().firstOrNull{it.name==name}?:TODAY}
}

/**
 * ANA ためる → チャレンジ → 参加中 → 報酬未受取, observed 11/23 22:00 on the phone:
 * - each card: text_name, text_status 「11/24まで報酬を受け取りましょう！」, text_period 「参加日：2026/10/25」;
 *   the list runs from the oldest participation (earliest deadline) to the newest, with MAX native ads in between;
 * - the card opens a sheet: button_receive 「報酬を受け取る」, text_period 「受取期限：2026/11/24」;
 * - 報酬を受け取る opens 「受け取りたい報酬を選んでください」 with button_reward_ad (「動画を見て」 「250pt」) or
 *   button_reward (「200pt」); the ad option played a Google rewarded ad, then 「報酬を受け取りました おつかれさまでした!」
 *   with an OK (close_button), and the sheet turned to text_status 「報酬受け取り済み」. Points went 35,350 → 35,600.
 */
object RewardClaimPolicy {
    private fun n(s:String)=s.replace(Regex("[\\s　]"),"").map{c->if(c in '０'..'９')'0'+(c-'０') else c}.joinToString("")
    private val cardStatus=Regex("^(\\d{1,2})/(\\d{1,2})まで報酬を受け取りましょう[！!]?$")
    private val detailPeriod=Regex("^受取期限[：:](\\d{4})/(\\d{1,2})/(\\d{1,2})$")

    /** The card's deadline. It carries no year: the one nearest to today is meant (a December list read in January). */
    fun cardDeadline(status:String,today:LocalDate):LocalDate? {
        val m=cardStatus.matchEntire(n(status))?:return null
        val d=runCatching{LocalDate.of(today.year,m.groupValues[1].toInt(),m.groupValues[2].toInt())}.getOrNull()?:return null
        return when{d.isBefore(today.minusDays(180))->d.plusYears(1);d.isAfter(today.plusDays(185))->d.minusYears(1);else->d}
    }
    fun detailDeadline(label:String):LocalDate? = detailPeriod.matchEntire(n(label))?.let{m->
        runCatching{LocalDate.of(m.groupValues[1].toInt(),m.groupValues[2].toInt(),m.groupValues[3].toInt())}.getOrNull()}
    fun daysLeft(deadline:LocalDate,today:LocalDate)=ChronoUnit.DAYS.between(today,deadline)
    fun inRange(deadline:LocalDate,today:LocalDate,range:RewardRange):Boolean {
        val d=daysLeft(deadline,today);return d>=0&&(range.days==null||d<=range.days)
    }
    /** Past the range. The list is ordered by deadline, so a page of only these ends the search. */
    fun beyond(deadline:LocalDate,today:LocalDate,range:RewardRange)=range.days!=null&&daysLeft(deadline,today)>range.days
    fun claimed(status:String)=n(status)=="報酬受け取り済み"
    fun receiptDialog(labels:List<String>)=labels.any{n(it).startsWith("報酬を受け取りました")}
    fun choiceSheet(labels:List<String>)=labels.any{n(it)=="受け取りたい報酬を選んでください"}
    /** 11/24 16:35: the choice sheet an earlier run left open. Its own header × (id close) shuts it without choosing; never over an ad. */
    fun closableChoiceSheet(fgPkg:String?,labels:List<String>,ids:Set<String>,adWindow:Boolean)=
        fgPkg=="us.ana_pocket.ANAPocket"&&!adWindow&&choiceSheet(labels)&&"close" in ids&&"headerLayout" in ids
    /**
     * 11/24 20:38: a finished challenge's reward sheet (🏅デイリーチャレンジ, 報酬を受け取る, 受取期限：2026/11/25) left open
     * blocked the travel scan and the daily ads. Its own header × closes it; nothing is received. Never over an ad.
     */
    fun closableDetailSheet(fgPkg:String?,labels:List<String>,ids:Set<String>,adWindow:Boolean)=
        fgPkg=="us.ana_pocket.ANAPocket"&&!adWindow&&!choiceSheet(labels)&&
            listOf("design_bottom_sheet","headerLayout","close","text_period").all{it in ids}&&labels.any{detailDeadline(it)!=null}&&
            ("button_receive" in ids&&labels.any{receiveButton(it)}||labels.any{claimed(it)})
    fun receiveButton(label:String)=n(label)=="報酬を受け取る"
    fun points(label:String)=Regex("^([\\d,]{1,7})pt$").matchEntire(n(label))?.groupValues?.get(1)?.replace(",","")?.toIntOrNull()
    /** Plain points are taken instead of the ad only when the ad cannot be had and the reward would expire today. */
    fun plainFallback(adOffered:Boolean,adAttempts:Int,daysLeft:Long)=daysLeft==0L&&(!adOffered||adAttempts>=MAX_AD_ATTEMPTS)
    const val MAX_AD_ATTEMPTS=2
    /**
     * 11/24 (user): ANA restarts for a choice sheet left after the ad; once per card, at most this many a day.
     * 4 ran out at 20:49 with six cards still open (動物園 skipped), so it now covers a full list of open cards.
     */
    const val SHEET_RESTART_LIMIT=10
    /** [loginOpen]: a login ad still being confirmed needs its original ANA task (AdTaskReturn), so ANA is not restarted. */
    fun sheetRestartAllowed(usedForCard:Boolean,usedToday:Int,adWindow:Boolean,loginOpen:Boolean)=
        !usedForCard&&!adWindow&&!loginOpen&&usedToday<SHEET_RESTART_LIMIT
    fun loginOpen(state:String?)=state in setOf("UNCONFIRMED","AD_OPENING","AD_PLAYING")
    /**
     * 11/26 02:37: a reward ad was still on its end card after 300 s with no close recognized, and the whole step ended there
     * (user: a screen that does not go away, restart ANA). ANA is restarted over that ad, the card is left for a later run.
     * Its own budget, separate from the sheet restarts.
     */
    const val STUCK_RESTART_LIMIT=2
    fun stuckRestartAllowed(usedToday:Int,loginOpen:Boolean)=!loginOpen&&usedToday<STUCK_RESTART_LIMIT
    /**
     * 11/25 00:08: the login ad timed out and the startup restart already removed its ANA task, so the login stayed
     * UNCONFIRMED all day with nothing left to return to; that alone no longer holds the reward restart back.
     */
    fun loginHoldsRestart(state:String?,loginTaskRelaunched:Boolean)=loginOpen(state)&&!(state=="UNCONFIRMED"&&loginTaskRelaunched)
    /** Only the user's reward switch: with no travel category and no daily ads, the run is for the rewards alone. */
    fun rewardsOnly(s:AppSettings)=s.rewardEnabled&&!s.adEnabled&&Cat.values().none{s.catOn(it)}
    /**
     * 11/27 (user-approved): 217 reward ads were tapped from 03:40 to 07:34 and 181 never started (no fill), 45 s each.
     * After this many in a row the step pauses; RoutineRetry comes back later (45/60/90 min). Every card stays claimable.
     */
    const val NO_FILL_PAUSE=8
    const val NO_FILL_REASON="reward_ad_no_fill"
    const val LIST_UNREACHABLE_REASON="unclaimed_list_unreachable"
    /** Pauses the later reward retries may pick up: nothing was left open, the cards simply wait. */
    fun laterRetry(detail:String?)=detail==NO_FILL_REASON||detail==LIST_UNREACHABLE_REASON
    /** A card that expires today never counts: its plain fallback must still be reached in this run. */
    fun noFillStreak(streak:Int,outcome:String,daysLeft:Long)=when{
        outcome=="AD_NO_FILL"->if(daysLeft>0)streak+1 else streak
        outcome in setOf("CLAIMED_AD","CLAIMED_PLAIN","ALREADY","AD_FAILED")->0
        else->streak
    }
    fun pauseForNoFill(streak:Int)=streak>=NO_FILL_PAUSE
    /**
     * Review R2 (persistent pending): a card whose LAST recorded step today is AD_DISPATCHED had its reward ad sent and no
     * outcome written after it (process death, cancellation, or a stuck ad that ended the run). Its result is unknown, so
     * no later run, retry or restart today sends that card's ad again; the record is kept as it is (never cleared here).
     * [items] are today's (key, state) records in write order.
     */
    fun unresolvedAdDispatch(items:List<Pair<String,String>>):Set<String> {
        val last=linkedMapOf<String,String>()
        for((k,s) in items)last[k]=s
        return last.filterValues{it=="AD_DISPATCHED"}.keys
    }
    /** Review R3 (I6): press controls that appear more than once on the sheet; any of them names no press at all. */
    fun ambiguousControls(counts:Map<String,Int>)=counts.filterValues{it>1}.keys.sorted()
    /** Review R3 (S1): cards whose identity key is shown twice on one page are never targeted (which one a tap opens is unknown). */
    fun ambiguousKeys(keys:List<String>)=keys.groupingBy{it}.eachCount().filterValues{it>1}.keys
    /**
     * Review R3 (I4): a claim is recorded only from the card's OWN sheet: its status reads 報酬受け取り済み AND its name and
     * 受取期限 are this card's. A claimed status with another name or deadline (or none) is no receipt of this claim.
     */
    fun ownedReceipt(status:String?,name:String?,period:String?,title:String,deadline:LocalDate)=
        status!=null&&claimed(status)&&name?.trim()==title&&period?.let{detailDeadline(it)}==deadline
    private val receiptDay=Regex("^受取日[：:](\\d{4})/(\\d{1,2})/(\\d{1,2})$")
    // 12/04 review: [n] drops the space before the time, so 「参加日時：2026/12/2 00:28」 became …/12/200:28 and the day read
    // as 20 — every sheet of a card joined on day 1–9 failed the 参加日時 check. Codex same-version review: a lookahead on the
    // squeezed text still read 「2026/12/20 3:20」 as day 2, and (round 2) 「2026/12/23:20」 as day 23. The day is now read with the
    // space kept and the whole label must be the date, optionally followed by a space and an h:mm / hh:mm time (round 3: no
    // trailing text). Anything else (a date run straight into its time, extra digits, other characters) is unreadable rather
    // than guessed, so the sheet never proves the card.
    private val joinedDay=Regex("^参加日(時)?\\s?[：:]\\s?(\\d{4})/(\\d{1,2})/(\\d{1,2})(?:\\s\\d{1,2}:\\d{2})?$")
    private fun spaced(s:String)=s.map{c->if(c in '０'..'９')'0'+(c-'０') else if(c=='　')' ' else c}.joinToString("").trim().replace(Regex("\\s+")," ")
    private fun day(m:MatchResult?,first:Int)=m?.let{runCatching{LocalDate.of(it.groupValues[first].toInt(),it.groupValues[first+1].toInt(),it.groupValues[first+2].toInt())}.getOrNull()}
    fun receiptDate(label:String)=day(receiptDay.matchEntire(n(label)),1)
    /** 「参加日：2026/11/18」 on a list card, 「参加日時：2026/11/18 07:31」 on its sheet. */
    fun joinedDate(label:String)=day(joinedDay.matchEntire(spaced(label)),2)
    /** Every 参加日時 label on the sheet, read; null when there is none or any one of them is unreadable (round 3). */
    private fun sheetJoinedAll(labels:List<String>):Set<LocalDate>? {
        val raw=labels.filter{n(it).startsWith("参加日時")}
        val read=raw.map{joinedDate(it)}
        return if(raw.isEmpty()||read.any{it==null})null else read.filterNotNull().toSet()
    }
    /**
     * H14 R4f (12/02 05:59 sheet, 19 times that night): right after the claim ANA replaces 「受取期限：…」 with 「受取日：2026/12/2」,
     * so [ownedReceipt] never matched and every real claim was written down as not confirmed. The claim's own sheet is
     * recognised instead by: 報酬受け取り済み, this card's name, a 受取日 of today and no other, and the sheet's 参加日時 being
     * this card's 参加日 (and no other).
     */
    fun ownedReceiptAfterClaim(status:String?,name:String?,labels:List<String>,title:String,cardJoined:String,today:LocalDate):Boolean {
        if(status==null||!claimed(status)||name?.trim()!=title)return false
        val receipts=labels.mapNotNull{receiptDate(it)}.toSet()
        val joined=joinedDate(cardJoined)?:return false
        val sheetJoined=sheetJoinedAll(labels)?:return false
        return receipts==setOf(today)&&sheetJoined==setOf(joined)
    }
    /**
     * 12/04 review: what [ownedReceiptAfterClaim] read when a claimed sheet was not this card's, as parsed facts only
     * (match flags, counts, lengths, ISO dates). No screen text and no task title is put in the log.
     */
    fun notOwnedFacts(name:String?,names:Int,labels:List<String>,title:String,cardJoined:String,today:LocalDate):String {
        val receipts=labels.mapNotNull{receiptDate(it)}.toSortedSet()
        val raw=labels.filter{n(it).startsWith("参加日時")}.map{joinedDate(it)}
        val sheetJoined=raw.filterNotNull().toSortedSet()
        val joined=joinedDate(cardJoined)
        return "nameMatch="+(name?.trim()==title)+" names="+names+" nameLen="+(name?.trim()?.length?:-1)+" titleLen="+title.length+
            " receipts="+receipts.joinToString(",")+" receiptToday="+(receipts==sortedSetOf(today))+
            " cardJoined="+(joined?.toString()?:"unread")+" sheetJoined="+sheetJoined.joinToString(",")+" sheetJoinedUnread="+raw.count{it==null}+
            " joinedMatch="+(joined!=null&&sheetJoinedAll(labels)==setOf(joined))
    }
    /**
     * Codex same-version review: the diagnostic's own reads (claimed status, facts) never escape. Returns the log line, or
     * null when the sheet is not claimed or the status cannot be read; facts that cannot be read become facts_unreadable.
     */
    fun notOwnedLine(claimed:()->Boolean,facts:()->String):String? =
        if(runCatching(claimed).getOrDefault(false))"claimed_status_not_owned_by_card recorded=false "+runCatching(facts).getOrElse{"facts_unreadable="+it.javaClass.simpleName}
        else null
    /** H14 R4f: the choice sheet slides up from below; until it settles its controls report bounds below the screen (y 2615 of 1650). */
    fun onScreen(l:Int,t:Int,r:Int,b:Int,w:Int,h:Int)=r>l&&b>t&&l>=0&&t>=0&&r<=w&&b<=h
    const val OFFSCREEN="ad_option_offscreen"
    /** Nothing open is left behind: no MAX dialog, safety check, daily viewing in flight, unresolved travel ad or ad on screen. */
    fun mayRun(maxBoost:Boolean,safety:Boolean,openDaily:Boolean,openTravel:Boolean,adOnScreen:Boolean)=
        !maxBoost&&!safety&&!openDaily&&!openTravel&&!adOnScreen
}

/** 11/24: a login offer that appears after STARTUP gave up blocks the travel scan; it is handled once, then the scan reruns. */
object LateLoginPolicy {
    private val reasons=listOf("startup_popup_blocks_category_navigation","category_popup_blocks_navigation")
    fun retry(detail:String,loginState:String?,openDaily:Boolean,challengesOnly:Boolean)=
        !challengesOnly&&!openDaily&&(loginState==null||loginState=="NOT_PRESENT")&&reasons.any{detail.contains(it)}
}

object RewardClaimStore {
    private fun sp(c:Context)=c.getSharedPreferences("ana_reward_claim_v1",Context.MODE_PRIVATE)
    @Synchronized fun read(c:Context,date:String=TokyoDate.of()):JSONObject?=sp(c).getString(date,null)?.let{JSONObject(it)}
    @Synchronized fun update(c:Context,date:String,change:(JSONObject)->Unit):JSONObject{
        val row=read(c,date)?:JSONObject().put("date",date).put("items",JSONArray())
        change(row);row.put("updatedAt",System.currentTimeMillis())
        val items=row.optJSONArray("items")?:JSONArray()
        if(items.length()>400){val keep=JSONArray();for(i in items.length()-400 until items.length())keep.put(items.get(i));row.put("items",keep)}
        check(sp(c).edit().putString(date,row.toString()).commit()){"reward_state_write_failed"}
        return row
    }
    fun item(c:Context,date:String,key:String,state:String,points:Int?=null,reason:String=""){
        update(c,date){row->
            row.getJSONArray("items").put(JSONObject().put("key",key).put("state",state).put("at",System.currentTimeMillis())
                .put("points",points?:JSONObject.NULL).put("reason",reason))
            if(state=="CLAIMED_AD")row.put("claimedAd",row.optInt("claimedAd")+1)
            if(state=="CLAIMED_PLAIN")row.put("claimedPlain",row.optInt("claimedPlain")+1)
            if(state in setOf("CLAIMED_AD","CLAIMED_PLAIN"))row.put("points",row.optInt("points")+(points?:0))
        }
        Logger.i("REWARD","date=$date state=$state points=$points key=${key.take(120)} $reason")
    }
    fun claimed(row:JSONObject?)=(row?.optInt("claimedAd")?:0)+(row?.optInt("claimedPlain")?:0)
    /** Finished for today only when the last pass with this very range found nothing left in it. */
    fun done(c:Context,date:String,range:RewardRange)=read(c,date)?.let{it.optString("state")=="DONE"&&it.optString("range")==range.name}==true
    fun label(c:Context,date:String,s:AppSettings):String {
        if(!s.rewardEnabled)return "未开启"
        val row=read(c,date);val range=RewardRange.of(s.rewardRange)
        val n=claimed(row)
        return range.label+" · "+when{done(c,date,range)->"已领 $n 条";n>0->"已领 $n 条";row?.optString("state")=="PARTIAL"->"未领完";else->"待领取"}
    }
}

private data class RewardCard(val key:String,val title:String,val deadline:LocalDate,val tapX:Int,val tapY:Int,val joined:String="")

/**
 * Claims finished challenges' rewards, ad option first, one card at a time. ANA's own sheet is the only receipt:
 * a reward can be received once, so a card still offering 報酬を受け取る after a failed ad is safe to try again.
 * Never throws (except cancellation), never blocks the day: what is left stays for the next run.
 */
class RewardClaimTask(private val svc:AutoAccessibilityService) {
    private val ui=Ui(svc)
    private val pkg="us.ana_pocket.ANAPocket"
    private val close=AdUiClose(svc)
    private var canNavigate:()->Boolean={true}
    internal suspend fun withDailyCopyFence(run:String,date:String,range:RewardRange,clear:()->Boolean):RoutineStepResult{
        canNavigate=clear
        return try{
            if(!canNavigate())DailyNativePosition.heldStep()
            else this.run(run,date,range).let{if(canNavigate())it else DailyNativePosition.heldStep()}
        }finally{canNavigate={true}}
    }
    private fun nodes()=if(ui.currentPackage()==pkg)ui.foregroundNodes().filter{it.isVisibleToUser} else emptyList()
    private fun labels()=nodes().map{ui.label(it)}.filter{it.isNotBlank()}
    private fun byId(id:String)=nodes().firstOrNull{it.isEnabled&&it.viewIdResourceName=="$pkg:id/$id"}
    private fun text(id:String)=byId(id)?.let{ui.label(it)}
    private fun count(id:String)=nodes().count{it.isEnabled&&it.viewIdResourceName=="$pkg:id/$id"}
    private fun stopped(date:String)=AutoAccessibilityService.stopRequested||!AutoAccessibilityService.isConnected()||TokyoDate.of()!=date
    private suspend fun tapNode(n:AccessibilityNodeInfo):Boolean {
        val r=Rect();n.getBoundsInScreen(r)
        if(r.isEmpty||!canNavigate())return false
        return ui.tapObserved(r.centerX(),r.centerY()){
            canNavigate()&&FocusedOwnedWindow.window(svc,pkg)==n.windowId&&n.refresh()&&n.isVisibleToUser&&n.isEnabled&&
                Rect().also{n.getBoundsInScreen(it)}==r
        }.completed==true
    }
    /**
     * H14 R4f (12/02 03:19-06:46): the reward sheets slide up from below the screen; 0.4 s after they appeared the ad option
     * was still at y 2615-2711 on a 1650 px screen and the tap went nowhere (then counted as "no fill"). The control is
     * taken only once it lies fully on the screen at the same place on two reads in a row (up to 4 s).
     */
    private suspend fun settled(id:String,date:String):AccessibilityNodeInfo?{
        val(w,h)=ui.screenSize();var last:Rect?=null
        val until=SystemClock.elapsedRealtime()+4000L
        while(SystemClock.elapsedRealtime()<until&&!stopped(date)){
            ui.refreshCache()
            val n=byId(id)?:return null
            val r=Rect().also{n.getBoundsInScreen(it)}
            if(RewardClaimPolicy.onScreen(r.left,r.top,r.right,r.bottom,w,h)&&r==last)return n
            last=r;delay(300)
        }
        return null
    }
    private suspend fun waitFor(ms:Long,date:String,ok:()->Boolean):Boolean{
        val until=SystemClock.elapsedRealtime()+ms
        while(SystemClock.elapsedRealtime()<until&&!stopped(date)){ui.refreshCache();if(ok())return true;delay(400)}
        ui.refreshCache();return ok()
    }
    private fun evidence(run:String,tag:String){runCatching{Evidence.write(svc,"reward_"+run+"_"+tag+"_"+System.currentTimeMillis()+".txt","JST="+TokyoDate.time()+"\n"+ui.dump())}}

    suspend fun run(run:String,date:String,range:RewardRange):RoutineStepResult {
        val today=LocalDate.parse(date)
        RewardClaimStore.update(svc,date){it.put("range",range.name).put("state","RUNNING").put("runId",run)}
        val before=RewardClaimStore.claimed(RewardClaimStore.read(svc,date))
        // failed: given up this run; handled: claimed or found claimed, kept out even if the list is slow to refresh.
        val failed=mutableSetOf<String>();val handled=mutableSetOf<String>();val adAttempts=mutableMapOf<String,Int>()
        // Review R2: cards whose earlier ad dispatch has no recorded outcome stay out of this run (read once, persisted rows).
        // A ledger that cannot be read stops the step before any tap (nothing is cleared, nothing is claimed).
        val unresolved=try{RewardClaimStore.read(svc,date)?.optJSONArray("items")?.let{a->RewardClaimPolicy.unresolvedAdDispatch(
            (0 until a.length()).map{a.getJSONObject(it).let{o->o.optString("key") to o.optString("state")}})}.orEmpty()}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){Logger.w("REWARD","run=$run reward_ledger_unreadable "+e.javaClass.simpleName);null}
            ?:run{runCatching{RewardClaimStore.update(svc,date){it.put("state","PARTIAL").put("detail","reward_ledger_unreadable")}}
                return RoutineStepResult("PARTIALLY_COMPLETED",range.label+"：报酬记录读取失败，本次未领取")}
        if(unresolved.isNotEmpty()){failed.addAll(unresolved);Logger.i("REWARD","run=$run prior_ad_dispatch_unresolved cards=${unresolved.size} held=true")}
        var outcome="PARTIAL";var reason="";var noFill=0
        val ambiguous=mutableSetOf<String>()
        try{
            val until=SystemClock.elapsedRealtime()+BUDGET_MS
            var claims=0
            while(true){
                if(!canNavigate()){reason=DailyNativePosition.COPY_HOLD;break}
                if(stopped(date)){reason="stopped";break}
                if(SystemClock.elapsedRealtime()>until){reason="time_budget";break}
                if(claims>=MAX_CLAIMS){reason="claim_cap";break}
                if(!AccountSafety.authorize(svc,"reward_claim")){reason="account_safety";break}
                // 11/28 02:50: right after an ANA restart the list was not reached; one settled second pass first.
                var reached=openUnclaimedList(date)
                if(!reached&&!stopped(date)){Logger.i("REWARD","run=$run list_unreachable second_pass");delay(4000);reached=openUnclaimedList(date)}
                if(!reached){reason=RewardClaimPolicy.LIST_UNREACHABLE_REASON;evidence(run,"list_unreachable");break}
                val target=findTarget(date,today,range,failed+handled,ambiguous)
                if(target==null){outcome="DONE";break}
                RunForegroundService.start(svc,"领取报酬 · "+target.title.take(20))
                val r=claim(run,date,today,target,adAttempts.getOrDefault(target.key,0))
                noFill=RewardClaimPolicy.noFillStreak(noFill,r,RewardClaimPolicy.daysLeft(target.deadline,today))
                when(r){
                    "CLAIMED_AD","CLAIMED_PLAIN","ALREADY"->{claims++;handled.add(target.key)}
                    "AD_FAILED","AD_NO_FILL"->{adAttempts[target.key]=adAttempts.getOrDefault(target.key,0)+1
                        if(adAttempts.getValue(target.key)>=RewardClaimPolicy.MAX_AD_ATTEMPTS&&RewardClaimPolicy.daysLeft(target.deadline,today)>0)failed.add(target.key)
                        if(RewardClaimPolicy.pauseForNoFill(noFill)){reason=RewardClaimPolicy.NO_FILL_REASON;Logger.i("REWARD","run=$run no_fill_pause streak=$noFill");break}}
                    // H14 R4f: a sheet that never settled on the screen; nothing was sent. Tried again like a failed ad, never "no fill".
                    RewardClaimPolicy.OFFSCREEN->{adAttempts[target.key]=adAttempts.getOrDefault(target.key,0)+1
                        if(adAttempts.getValue(target.key)>=RewardClaimPolicy.MAX_AD_ATTEMPTS)failed.add(target.key)}
                    "AD_STUCK"->{reason="ad_stuck";break}
                    // ANA was restarted over the stuck ad: this card waits for a later run, the others go on.
                    "AD_STUCK_RESTARTED"->{failed.add(target.key);RewardClaimStore.item(svc,date,target.key,"FAILED",reason="ad_stuck_restarted")}
                    "SHEET_STUCK"->{reason="choice_sheet_stuck";break}
                    "restart_startup_blocked"->{failed.add(target.key);reason="restart_startup_blocked";break}
                    else->{failed.add(target.key);RewardClaimStore.item(svc,date,target.key,"FAILED",reason=r)}
                }
            }
        }catch(e:kotlinx.coroutines.CancellationException){
            runCatching{RewardClaimStore.update(svc,date){it.put("state","PARTIAL").put("detail","cancelled")}};throw e
        }catch(e:Exception){
            reason="error:"+(e.message?:e.javaClass.simpleName).take(100);evidence(run,"error")
        }
        if(failed.isNotEmpty()&&outcome=="DONE"){outcome="PARTIAL";reason="failed_cards="+failed.size+if(unresolved.isNotEmpty())";held_unresolved_ad_dispatch="+unresolved.size else ""}
        // Review R3: cards skipped as ambiguous are not "nothing left": the day is not recorded DONE.
        if(ambiguous.isNotEmpty()&&outcome=="DONE"){outcome="PARTIAL";reason="ambiguous_cards="+ambiguous.size}
        else if(ambiguous.isNotEmpty())reason+=";ambiguous_cards="+ambiguous.size
        val row=RewardClaimStore.update(svc,date){it.put("state",outcome).put("detail",reason)}
        val now=RewardClaimStore.claimed(row)-before
        Logger.i("REWARD","run=$run range=$range outcome=$outcome claimedThisRun=$now total=${RewardClaimStore.claimed(row)} reason=$reason")
        runCatching{leaveToList(date)}
        val text=range.label+"：本次领取 $now 条，今日共 "+RewardClaimStore.claimed(row)+" 条（看广告 "+row.optInt("claimedAd")+"）"
        return if(outcome=="DONE")RoutineStepResult("DONE",text)
            else RoutineStepResult("PARTIALLY_COMPLETED",text+"；未领完："+TaskFailureText.short(reason))
    }

    /** Back to the list, closing a sheet or dialog that is still up. Never touches an ad. */
    private suspend fun leaveToList(date:String){
        if(!canNavigate())return
        repeat(3){
            if(!canNavigate())return
            ui.refreshCache()
            byId("close_button")?.let{tapNode(it);delay(1200);return@repeat}
            // 11/24 16:36: Back did not shut the 「受け取りたい報酬を選んでください」 sheet; its header × (id close) does.
            val ids=nodes().mapNotNull{it.viewIdResourceName?.takeIf{v->v.startsWith("$pkg:id/")}?.substringAfterLast('/')}.toSet()
            if(RewardClaimPolicy.closableChoiceSheet(ui.currentPackage(),labels(),ids,AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))){
                byId("close")?.let{tapNode(it);delay(1200);return@repeat}
            }
            if(ui.currentPackage()==pkg&&!close.isRecoverableSurface()&&RewardClaimPolicy.choiceSheet(labels())){if(!canNavigate())return;ui.back();delay(1200);return@repeat}
            if(byId("button_receive")!=null||byId("text_attended")!=null){byId("close")?.let{tapNode(it);delay(1200)}}
        }
    }

    private fun bottomTab(label:String)=nodes().lastOrNull{n->val r=Rect();n.getBoundsInScreen(r);ui.label(n).trim()==label&&r.top>ui.screenSize().second*.8}
    private fun topLabel(label:String,maxTop:Int)=nodes().firstOrNull{n->val r=Rect();n.getBoundsInScreen(r);ui.label(n).trim()==label&&r.top<maxTop}
    private fun onChallengeList()=labels().let{l->l.contains("参加可能")&&l.contains("参加中")&&l.contains("履歴")}
    private fun unclaimedChip()=nodes().firstOrNull{ui.label(it).trim()=="報酬未受取"}
    private fun list()=nodes().firstOrNull{it.viewIdResourceName=="$pkg:id/list"}

    /** ためる → チャレンジ → 参加中 → 報酬未受取, each step checked on the fresh tree. */
    private suspend fun openUnclaimedList(date:String):Boolean {
        repeat(4){attempt->
            if(!canNavigate())return false
            if(stopped(date)){Logger.i("REWARD","list_open attempt=$attempt stopped stopReq=${AutoAccessibilityService.stopRequested} connected=${AutoAccessibilityService.isConnected()}");return false}
            if(attempt>0)Logger.i("REWARD","list_open attempt=$attempt pkg=${ui.currentPackage()} onList=${onChallengeList()} chip=${unclaimedChip()!=null} list=${list()!=null}")
            ui.refreshCache()
            if(ui.currentPackage()!=pkg){if(!canNavigate())return false;ui.launchApp(pkg);waitFor(8000,date){ui.currentPackage()==pkg};delay(1500);ui.refreshCache()}
            if(!canNavigate())return false
            // A sheet or dialog left from an earlier card.
            if(byId("close_button")!=null||byId("button_receive")!=null||byId("text_attended")!=null||RewardClaimPolicy.choiceSheet(labels())){
                leaveToList(date);ui.refreshCache()
            }
            if(!onChallengeList()){
                bottomTab("ためる")?.let{tapNode(it);waitFor(4000,date){topLabel("チャレンジ",320)!=null}}
                topLabel("チャレンジ",320)?.let{tapNode(it);waitFor(4000,date){onChallengeList()}}
            }
            if(!onChallengeList()){if(attempt>=1&&canNavigate())ui.back();delay(1500);return@repeat}
            if(!canNavigate())return false
            nodes().firstOrNull{ui.label(it).trim()=="参加中"}?.let{tapNode(it)}
            // 11/25 01:53 and 02:02: back on 参加中 after the last cards failed, the list was still scrolled down and the
            // 報酬未受取 chip above the first card was out of view, so every attempt ended unclaimed_list_unreachable.
            if(!waitFor(2500,date){unclaimedChip()!=null})revealChip(date)
            if(!waitFor(4000,date){unclaimedChip()!=null}){delay(800);return@repeat}
            unclaimedChip()?.let{tapNode(it)};delay(1500)
            if(waitFor(5000,date){listVerified()}){scrollTop(date);return true}
        }
        return false
    }
    /** The 報酬未受取 filter: every card on it asks to receive by a date, or ANA shows no card at all. */
    private fun listVerified():Boolean {
        if(list()==null||unclaimedChip()==null)return false
        val statuses=nodes().filter{it.viewIdResourceName=="$pkg:id/text_status"}.map{ui.label(it)}
        return statuses.isEmpty()&&nodes().none{it.viewIdResourceName=="$pkg:id/text_name"}||
            statuses.isNotEmpty()&&statuses.all{it.contains("まで報酬を受け取りましょう")}
    }
    /** Scrolls the 参加中 list back to its top, then drags it down once in case the chip row only follows a touch scroll. */
    private suspend fun revealChip(date:String){
        scrollTop(date);ui.refreshCache()
        if(unclaimedChip()!=null||stopped(date))return
        val l=list()?:return;val r=Rect();l.getBoundsInScreen(r)
        if(r.height()>300)ui.swipe(r.centerX(),r.top+120,r.centerX(),r.bottom-80,450)
        delay(900);ui.refreshCache()
    }
    private suspend fun scrollTop(date:String){
        repeat(80){if(stopped(date))return;val l=list()?:return;if(!l.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))return;delay(150);ui.refreshCache()}
    }

    private fun cards(today:LocalDate):List<RewardCard> {
        val l=list()?:return emptyList();val lr=Rect();l.getBoundsInScreen(lr)
        // ANA's floating notice banner (30,1328-690,1424 on 11/23) sits over the list's lower edge and is clickable.
        val covers=nodes().filter{it.viewIdResourceName?.substringAfterLast('/') in setOf("banner","banner_ad_layout")}.map{val r=Rect();it.getBoundsInScreen(r);r}
        return nodes().filter{it.viewIdResourceName=="$pkg:id/text_name"}.mapNotNull{name->
            val card=generateSequence(name){it.parent}.drop(1).take(4).firstOrNull{it.isClickable}?:return@mapNotNull null
            val f=descendants(card)
            val status=f.firstOrNull{it.viewIdResourceName=="$pkg:id/text_status"}?.let{ui.label(it)}?:return@mapNotNull null
            val joined=f.firstOrNull{it.viewIdResourceName=="$pkg:id/text_period"}?.let{ui.label(it)}.orEmpty()
            val deadline=RewardClaimPolicy.cardDeadline(status,today)?:return@mapNotNull null
            val r=Rect();name.getBoundsInScreen(r)
            if(r.top<lr.top||r.bottom>lr.bottom||r.width()<=0||covers.any{it.contains(r.centerX(),r.centerY())})return@mapNotNull null
            val title=ui.label(name).trim()
            RewardCard(title+"|"+joined+"|"+deadline,title,deadline,r.centerX(),r.centerY(),joined)
        }
    }
    private fun descendants(root:AccessibilityNodeInfo):List<AccessibilityNodeInfo>{
        val out=mutableListOf<AccessibilityNodeInfo>();val q=ArrayDeque(listOf(root to 0))
        while(q.isNotEmpty()&&out.size<80){val(n,d)=q.removeFirst();out.add(n);if(d<5)for(i in 0 until n.childCount)n.getChild(i)?.let{q.add(it to d+1)}}
        return out
    }
    private fun signature()=nodes().filter{it.viewIdResourceName=="$pkg:id/text_name"}.joinToString("|"){val r=Rect();it.getBoundsInScreen(r);ui.label(it)+"@"+r.top}

    private suspend fun findTarget(date:String,today:LocalDate,range:RewardRange,failed:Set<String>,ambiguous:MutableSet<String>):RewardCard? {
        var same=0;var previous=""
        repeat(150){
            if(stopped(date))return null
            ui.refreshCache()
            val visible=cards(today)
            val dup=RewardClaimPolicy.ambiguousKeys(visible.map{it.key})
            if(dup.isNotEmpty()&&ambiguous.addAll(dup))Logger.i("REWARD","ambiguous_card_identity cards=${dup.size} skipped=true")
            visible.firstOrNull{RewardClaimPolicy.inRange(it.deadline,today,range)&&it.key !in failed&&it.key !in dup}?.let{return it}
            if(visible.isNotEmpty()&&visible.all{RewardClaimPolicy.beyond(it.deadline,today,range)})return null
            val sig=signature();same=if(sig==previous)same+1 else 0;previous=sig
            if(same>=3)return null
            val l=list()?:return null
            if(!l.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)){
                val(w,h)=ui.screenSize();ui.swipe(w/2,(h*.75).toInt(),w/2,(h*.4).toInt(),400)
            }
            delay(600)
        }
        return null
    }

    /** One card: CLAIMED_AD, CLAIMED_PLAIN, ALREADY, AD_FAILED, AD_STUCK or a failure reason. */
    private suspend fun claim(run:String,date:String,today:LocalDate,card:RewardCard,adAttempts:Int):String {
        ui.tap(card.tapX,card.tapY)
        if(!waitFor(8000,date){byId("button_receive")!=null||text("text_status")?.let{RewardClaimPolicy.claimed(it)}==true})return "detail_not_opened"
        delay(500);ui.refreshCache()
        val deadline=text("text_period")?.let{RewardClaimPolicy.detailDeadline(it)}
        if(text("text_name")?.trim()!=card.title||deadline!=card.deadline){evidence(run,"identity");leaveToList(date);return "detail_identity_mismatch"}
        if(text("text_status")?.let{RewardClaimPolicy.claimed(it)}==true){RewardClaimStore.item(svc,date,card.key,"ALREADY");leaveToList(date);return "ALREADY"}
        val receive=byId("button_receive")?:return "receive_button_missing"
        // Review R3 (I6): one 報酬を受け取る, one ad option, one plain option, or no press at all (closed with the header ×).
        if(RewardClaimPolicy.ambiguousControls(mapOf("button_receive" to count("button_receive"))).isNotEmpty()){
            evidence(run,"receive_ambiguous");leaveToList(date);return "receive_button_ambiguous"}
        if(!RewardClaimPolicy.receiveButton(ui.label(receive))){leaveToList(date);return "receive_button_changed"}
        val receiveNow=settled("button_receive",date)?:run{
            Logger.i("REWARD","run=$run receive_offscreen title=${card.title}");evidence(run,"receive_offscreen");leaveToList(date);return RewardClaimPolicy.OFFSCREEN}
        tapNode(receiveNow)
        if(!waitFor(6000,date){byId("button_reward_ad")!=null||byId("button_reward")!=null}){evidence(run,"no_choice");leaveToList(date);return "choice_not_shown"}
        delay(400);ui.refreshCache()
        if(RewardClaimPolicy.ambiguousControls(mapOf("button_reward_ad" to count("button_reward_ad"),"button_reward" to count("button_reward"))).isNotEmpty()){
            evidence(run,"choice_ambiguous");leaveToList(date);return "reward_choice_ambiguous"}
        val adButton=byId("button_reward_ad");val plain=byId("button_reward")
        val adPoints=byId("button_reward_ad_point_text")?.let{RewardClaimPolicy.points(ui.label(it))}
        val plainPoints=byId("button_reward_point_text")?.let{RewardClaimPolicy.points(ui.label(it))}
        val daysLeft=RewardClaimPolicy.daysLeft(card.deadline,today)
        val takePlain=RewardClaimPolicy.plainFallback(adButton!=null,adAttempts,daysLeft)
        if(adButton==null||takePlain){
            if(plain==null||!takePlain){
                // No ad offered for a card that does not expire today: leave it for a later run.
                leaveToList(date);return "ad_option_missing"
            }
            val plainNow=settled("button_reward",date)?:run{
                Logger.i("REWARD","run=$run plain_option_offscreen title=${card.title}");evidence(run,"plain_offscreen");leaveToList(date);return RewardClaimPolicy.OFFSCREEN}
            tapNode(plainNow)
            val ok=afterReward(date,card)
            if(ok){RewardClaimStore.item(svc,date,card.key,"CLAIMED_PLAIN",plainPoints,"ad_unavailable_expires_today")}
            leaveToList(date);return if(ok)"CLAIMED_PLAIN" else "plain_not_confirmed"
        }
        if(!AccountSafety.authorize(svc,"reward_claim_ad")){leaveToList(date);return "account_safety"}
        // H14 R4f: nothing is recorded or tapped until the option has settled on the screen.
        val adNow=settled("button_reward_ad",date)?:run{
            val r=Rect().also{adButton.getBoundsInScreen(it)}
            Logger.i("REWARD","run=$run ad_option_offscreen bounds=$r title=${card.title}");evidence(run,"ad_offscreen");leaveToList(date);return RewardClaimPolicy.OFFSCREEN}
        RewardClaimStore.item(svc,date,card.key,"AD_DISPATCHED",adPoints)
        // H14 R4d (evidence only, same single tap): 830 "ad not started" sheets had no record of whether the tap left the
        // phone at all. The gesture result and the button state at that moment are written down.
        val adRect=Rect().also{adNow.getBoundsInScreen(it)}
        val adSent=tapNode(adNow)
        Logger.i("REWARD","run=$run ad_option_tap sent=$adSent enabled=${adNow.isEnabled} clickable=${adNow.isClickable} bounds=$adRect")
        val watched=watchAd(run,date)
        if(watched=="STUCK"){
            evidence(run,"ad_stuck");FaultStore.capture(svc,run,"reward","ad_timeout_300s")
            if(stopped(date)||!StalledAdRestart.restartForRewardStuck(svc,date,run,card.key))return "AD_STUCK"
            val gate=StartupFlow(svc).prepare(run+"_reward_stuck_restart",launch=false,allowLoginSubmission=restartAllowsLogin(date))
            Logger.i("REWARD","run=$run after_stuck_restart startup ok="+gate.ok+" "+gate.reason)
            return if(gate.ok)"AD_STUCK_RESTARTED" else "restart_startup_blocked"
        }
        // 11/24 14:58: 「動画を見て 500pt」 was tapped, no ad came up in 20 s and the choice sheet stayed (user: restart ANA).
        if(watched=="NOT_STARTED"&&RewardClaimPolicy.choiceSheet(labels())){
            RewardClaimStore.item(svc,date,card.key,"AD_NOT_CONFIRMED",adPoints,watched)
            // Same handling as before; only the name tells the run loop that no ad came (no fill), for its pause.
            return restartAna(run,date,card,"ad_not_started").let{if(it=="AD_FAILED")"AD_NO_FILL" else it}
        }
        val ok=afterReward(date,card)
        if(ok){RewardClaimStore.item(svc,date,card.key,"CLAIMED_AD",adPoints);leaveToList(date);return "CLAIMED_AD"}
        RewardClaimStore.item(svc,date,card.key,"AD_NOT_CONFIRMED",adPoints,watched);evidence(run,"ad_not_confirmed")
        // The ad closed and no receipt came, ANA still on the choice sheet (user: restart ANA).
        ui.refreshCache()
        if(ui.currentPackage()==pkg&&!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)&&RewardClaimPolicy.choiceSheet(labels()))
            return restartAna(run,date,card,"sheet_after_ad")
        leaveToList(date)
        return "AD_FAILED"
    }

    /** Same rule as the gate before the daily ads: no new login submission while a daily viewing awaits review.
     *  A login still awaiting review (its task already restarted) is never pressed again from here either. */
    private fun restartAllowsLogin(date:String)=OfficialAdStore.attempts(svc,date).none{!it.terminal||it.state==AdState.UNCONFIRMED}&&
        !TravelSelection.hasUnresolvedAd(svc,date)&&!RewardClaimPolicy.loginOpen(LoginBonusStore.read(svc,date)?.optString("state"))

    /** ANA restarted from Recents, then its startup popups handled; the card is tried again later in this run. */
    private suspend fun restartAna(run:String,date:String,card:RewardCard,why:String):String {
        // A stop or a new day ends the step the old way: close what is up, the loop then breaks with "stopped".
        if(stopped(date)){leaveToList(date);return "AD_FAILED"}
        evidence(run,"sheet_"+why)
        if(StalledAdRestart.restartForRewardSheet(svc,date,run,card.key,why)){
            val gate=StartupFlow(svc).prepare(run+"_reward_restart",launch=false,allowLoginSubmission=restartAllowsLogin(date))
            Logger.i("REWARD","run=$run after_restart startup ok="+gate.ok+" "+gate.reason)
            return if(gate.ok)"AD_FAILED" else "restart_startup_blocked"
        }
        // No restart left for this card or today: its own header × as a fallback.
        leaveToList(date);ui.refreshCache()
        return if(RewardClaimPolicy.choiceSheet(labels()))"SHEET_STUCK" else "AD_FAILED"
    }

    /** The OK on 「報酬を受け取りました」, then the sheet's own 「報酬受け取り済み」. */
    /** Review R3 (I4): the claimed status counts only on this card's own sheet (same name and 受取期限). */
    private fun ownedReceipt(card:RewardCard)=RewardClaimPolicy.ownedReceipt(text("text_status"),text("text_name"),text("text_period"),card.title,card.deadline)
    private fun ownedAfterClaim(date:String,card:RewardCard)=RewardClaimPolicy.ownedReceiptAfterClaim(
        text("text_status"),text("text_name"),labels(),card.title,card.joined,LocalDate.parse(date))
            .also{if(it)Logger.i("REWARD","receipt_by_claim_date title=${card.title} joined=${card.joined}")}
    private suspend fun afterReward(date:String,card:RewardCard):Boolean {
        val until=SystemClock.elapsedRealtime()+15_000L
        while(SystemClock.elapsedRealtime()<until&&!stopped(date)){
            ui.refreshCache()
            if(ownedReceipt(card)||ownedAfterClaim(date,card))return true
            val ok=if(RewardClaimPolicy.receiptDialog(labels()))byId("close_button") else null
            if(ok!=null){tapNode(ok);delay(1200)} else delay(600)
        }
        ui.refreshCache()
        if(ownedReceipt(card)||ownedAfterClaim(date,card))return true
        // 12/04 review: ~30 cards joined 12/1–12/3 ended here though the sheet showed this card, 受取日 today and its 参加日時.
        // Log which check failed, as parsed facts only (no screen text). Diagnostic only: any failure here is swallowed and
        // the result stays "not owned", exactly as before — the reads and the log call are all inside runCatching.
        runCatching{
            RewardClaimPolicy.notOwnedLine({text("text_status")?.let{RewardClaimPolicy.claimed(it)}==true},
                {RewardClaimPolicy.notOwnedFacts(text("text_name"),count("text_name"),labels(),card.title,card.joined,LocalDate.parse(date))})
                ?.let{Logger.i("REWARD",it)}
        }
        return false
    }

    /** The rewarded ad, closed only by the shared close recognizer. "RETURNED", "NOT_STARTED" or "STUCK". */
    private suspend fun watchAd(run:String,date:String):String {
        close.beginFlow()
        try{
            val start=SystemClock.elapsedRealtime();var left=false;var lastClose=0L
            while(SystemClock.elapsedRealtime()-start<300_000L){
                if(stopped(date))return "STOPPED"
                close.restoreAdAfterStore();ui.refreshCache()
                val inAd=ui.currentPackage()!=pkg||close.isRecoverableSurface()
                if(inAd)left=true
                if(!inAd){
                    val l=labels()
                    if(RewardClaimPolicy.receiptDialog(l)||text("text_status")?.let{RewardClaimPolicy.claimed(it)}==true)return "RETURNED"
                    if(AdSignals.error(l)){byId("close_button")?.let{tapNode(it)}?:ui.back();delay(1000);return "AD_ERROR"}
                    // The ad never opened, or ANA returned without its receipt.
                    if(!left&&SystemClock.elapsedRealtime()-start>20_000L)return "NOT_STARTED"
                    if(left&&SystemClock.elapsedRealtime()-start>8_000L&&(RewardClaimPolicy.choiceSheet(l)||byId("button_receive")!=null))return "RETURNED_WITHOUT_RECEIPT"
                    delay(1000);continue
                }
                val all=ui.foregroundNodes().filter{it.isVisibleToUser}.map{ui.label(it)}
                if(MedalVideoPolicy.rewardPending(all)){delay(1500);continue}
                if(SystemClock.elapsedRealtime()-lastClose<2000L){delay(800);continue}
                var x=close.identifyClose(allowOwnedWarningPlayback={left&&!stopped(date)})
                if(x==null&&close.revealIfNeeded())x=close.identifyClose(allowOwnedWarningPlayback={left&&!stopped(date)})
                if(x!=null){
                    if(close.dispatchCommonMBridgeClose(x){left&&!stopped(date)}!=MBridgePlaybackPolicy.CommonClose.NOT_THIS_TYPE){
                        lastClose=SystemClock.elapsedRealtime();delay(2000);continue
                    }
                    val r=close.controlBounds(x)
                    Logger.i("REWARD","run=$run close bounds=$r")
                    if(close.observedTapOnly&&r!=null&&r.width()>0&&r.height()>0)ui.tap(r.centerX(),r.centerY()) else ui.click(x)
                    lastClose=SystemClock.elapsedRealtime();delay(2000)
                }else delay(1200)
            }
            return if(ui.currentPackage()!=pkg||close.isRecoverableSurface())"STUCK" else "RETURNED"
        }finally{close.releaseVisualCache()}
    }

    companion object{
        const val BUDGET_MS=120*60_000L
        const val MAX_CLAIMS=400
    }
}
