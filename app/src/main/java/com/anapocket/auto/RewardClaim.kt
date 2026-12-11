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
     * A provisional write-ahead or entered dispatch remains pending through a generic outcome or a restart.
     * Only a proven unentered current edge or an exact native same-card claim can end this hold.
     * [items] are today's (key, state) records in write order.
     */
    const val AD_UNKNOWN_HOLD="reward_ad_dispatched_outcome_unverified"
    const val PLAIN_UNKNOWN_HOLD="reward_plain_dispatched_outcome_unverified"
    const val RETAINED_NATIVE="reward_native_original_still_unverified"
    internal fun retainScene(reason:String)=reason in setOf(AD_UNKNOWN_HOLD,PLAIN_UNKNOWN_HOLD,RETAINED_NATIVE,
        DailyNativePosition.COPY_HOLD,"AD_INPUT_UNCERTAIN","AD_INPUT_NOT_SENT","receive_input_unverified",
        "reward_choice_original_unverified","choice_not_shown","ad_stuck","choice_sheet_stuck")
    internal fun waiting(r:RoutineStepResult)=retainScene(r.blockedReason)||retainScene(r.detail)
    internal fun waiting(r:RoutineOutcome)=r.steps.values.any{waiting(it)}
    internal fun heldStep()=RoutineStepResult("BLOCKED",RETAINED_NATIVE,false,RETAINED_NATIVE)
    internal fun heldOutcome()=RoutineOutcome("BLOCKED",RETAINED_NATIVE,mapOf("REWARDS" to heldStep()))
    internal fun possiblyCurrentRewardAcknowledgement(labels:Map<String,List<String>>):Boolean =
        labels["title_text_view"]?.any{it=="報酬を受け取りました"}==true||
            labels["close_button_ok"]?.any{it=="OK"}==true&&!labels["image_close"].isNullOrEmpty()
    internal fun acknowledgementBlocksGeneric(trustedNative:Boolean,staleSdk:Boolean,labels:Map<String,List<String>>):Boolean=
        trustedNative&&possiblyCurrentRewardAcknowledgement(labels)||staleSdk&&(knownRewardAck(labels)||
            labels["title_text_view"]==listOf("報酬を受け取りました")&&labels["image_close"]?.size==1&&labels["content"]?.size==1)
    internal fun knownRewardAck(labels:Map<String,List<String>>):Boolean=
        labels["title_text_view"]==listOf("報酬を受け取りました")&&labels["close_button"]?.size==1&&
            labels["close_button_ok"]==listOf("OK")&&labels["image_close"]?.size==1
    internal fun nativeEvidence(labels:Map<String,List<String>>):Boolean {
        fun has(id:String)=!labels[id].isNullOrEmpty()
        val choice=labels["title"]?.any{choiceSheet(listOf(it))}==true&&has("design_bottom_sheet")&&has("headerLayout")
        val ack=possiblyCurrentRewardAcknowledgement(labels)
        return choice||ack
    }
    internal fun retainsNativeScene(sourceDay:String,currentDay:String,sameFocusedHost:Boolean,labels:Map<String,List<String>>,
        originalPending:()->Boolean):Boolean=
        sourceDay==currentDay&&sameFocusedHost&&nativeEvidence(labels)&&originalPending()
    /** A current native choice/acknowledgement plus actual pending fact, never a global veto from historical rows alone. */
    internal fun nativeRetained(svc:AutoAccessibilityService,date:String):Boolean {
        val window=FocusedOwnedWindow.window(svc,StartupPolicy.ANA)?:return false
        val activity=AutoAccessibilityService.foregroundActivity
        val sdk=AdSdkWindows.contains(activity)
        val native=MaxBoostDialogPolicy.nativeHost(activity)&&!sdk
        if(!native&&!sdk)return false
        val ui=Ui(svc);ui.refreshCache()
        val generation=DetailEvents.generation()
        val nodes=if(sdk){
            // The previous provider stamp can briefly survive a genuine focused ANA acknowledgement.
            // Read only these real native ids in the current root; this can deny fallback, never authorize own ACK.
            val root=svc.rootInActiveWindow?.takeIf{it.windowId==window}?:return false
            fun byNativeId(id:String)=runCatching{root.findAccessibilityNodeInfosByViewId(StartupPolicy.ANA+":id/"+id)}
                .getOrNull().orEmpty()
            val title=byNativeId("title_text_view")
            if(title.none{it.isVisibleToUser&&it.windowId==window&&ui.label(it)=="報酬を受け取りました"})return false
            title+listOf("close_button","close_button_ok","image_close","content").flatMap(::byNativeId)
        }else ui.foregroundNodes()
        val current=nodes.filter{it.windowId==window&&it.isVisibleToUser&&it.packageName?.toString()==StartupPolicy.ANA}
        val labels=current.filter{it.viewIdResourceName?.startsWith(StartupPolicy.ANA+":id/")==true}
            .groupBy({it.viewIdResourceName.orEmpty().substringAfterLast('/')},{ui.label(it)})
        val stable=FocusedOwnedWindow.window(svc,StartupPolicy.ANA)==window&&AutoAccessibilityService.foregroundActivity==activity&&
            DetailEvents.generation()==generation
        val now=TokyoDate.of()
        // This negative classification cannot turn a stale provider stamp into permission to click.
        if(stable&&date==now&&acknowledgementBlocksGeneric(native,sdk,labels))return true
        if(!native)return false
        return retainsNativeScene(date,now,stable,labels){
            runCatching{RewardClaimStore.scenePending(svc,LocalDate.parse(date)).isNotEmpty()||
                RewardClaimStore.read(svc,date)?.optString("detail")?.let(::retainScene)==true}.getOrDefault(true)
        }
    }
    fun unresolvedAdDispatch(items:List<Pair<String,String>>,sealed:Set<String> = emptySet()):Set<String> {
        val pending=sealed.toMutableSet()
        for((key,state) in items)when(state){
            "AD_DISPATCHED","PLAIN_DISPATCHED"->pending.add(key)
            "AD_INPUT_NOT_SENT","PLAIN_INPUT_NOT_SENT","CLAIMED_AD","CLAIMED_PLAIN","ALREADY"->pending.remove(key)
        }
        return pending
    }
    /** Review R3 (I6): press controls that appear more than once on the sheet; any of them names no press at all. */
    fun ambiguousControls(counts:Map<String,Int>)=counts.filterValues{it>1}.keys.sorted()
    /** Alias-expanded collisions: two entries which could be the same participation are never targeted. */
    fun ambiguousKeys(keys:List<String>)=keys.indices.filter{a->keys.indices.any{b->a!=b&&mayBeSameCard(keys[a],keys[b])}}
        .map{keys[it]}.toSet()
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
    private val joinedDay=Regex("^参加日(時)?\\s?[：:]\\s?(\\d{4})/(\\d{1,2})/(\\d{1,2})(?:\\s(\\d{1,2})[：:](\\d{2}))?$")
    private fun spaced(s:String)=s.map{c->if(c in '０'..'９')'0'+(c-'０') else if(c=='　')' ' else c}.joinToString("").trim().replace(Regex("\\s+")," ")
    private fun day(m:MatchResult?,first:Int)=m?.let{runCatching{LocalDate.of(it.groupValues[first].toInt(),it.groupValues[first+1].toInt(),it.groupValues[first+2].toInt())}.getOrNull()}
    fun receiptDate(label:String)=day(receiptDay.matchEntire(n(label)),1)
    /** 「参加日：2026/11/18」 on a list card, 「参加日時：2026/11/18 07:31」 on its sheet. */
    data class Participation(val day:LocalDate,val time:java.time.LocalTime?)
    fun participation(label:String):Participation? {
        val m=joinedDay.matchEntire(spaced(label))?:return null
        val date=day(m,2)?:return null
        val hour=m.groupValues[5]
        val time=if(hour.isEmpty())null else
            runCatching{java.time.LocalTime.of(hour.toInt(),m.groupValues[6].toInt())}.getOrNull()?:return null
        return Participation(date,time)
    }
    fun joinedDate(label:String)=participation(label)?.day
    private fun keyTitle(title:String)=Dist.normalize(title).trim()
    private data class Key(val title:String,val participation:Participation?,val due:LocalDate)
    private fun rewardKey(raw:String):Key?{
        val end=raw.lastIndexOf('|')
        if(end<0)return null
        val left=raw.substring(0,end)
        val split=left.lastIndexOf('|')
        if(split<0)return null
        val due=runCatching{LocalDate.parse(raw.substring(end+1))}.getOrNull()?:return null
        val p=left.substring(split+1)
        val native=participation(p)
        val iso=runCatching{
            val d=LocalDate.parse(p.substringBefore('T'))
            Participation(d,if('T' in p)java.time.LocalTime.parse(p.substringAfter('T'))else null)
        }.getOrNull()
        return Key(keyTitle(left.substring(0,split)),native?:iso,due)
    }
    /** Campaign receipt holds last for the actual eligible card, not just the day an ad was started. */
    internal fun possibleSceneOrigins(rows:Iterable<Pair<LocalDate,Set<String>>>,today:LocalDate):Set<String> =
        rows.asSequence().filter{(day,_)->!day.isAfter(today)}.flatMap{it.second.asSequence()}.toSet()
    internal fun pendingAcrossDays(rows:Iterable<Pair<LocalDate,Set<String>>>,today:LocalDate,range:RewardRange):Set<String> =
        possibleSceneOrigins(rows,today).filter{key->
            rewardKey(key)?.due?.let{inRange(it,today,range)}==true
        }.toSet()
    fun cardKey(title:String,joined:Participation,due:LocalDate)=keyTitle(title)+"|"+joined.day+
        (joined.time?.let{"T"+it}.orEmpty())+"|"+due
    fun mayBeSameCard(a:String,b:String):Boolean {
        if(a==b)return true
        val x=rewardKey(a)?:return false
        val y=rewardKey(b)?:return false
        if(x.title!=y.title||x.due!=y.due)return false
        val p=x.participation?:return true
        val q=y.participation?:return true
        return p.day==q.day&&(p.time==null||q.time==null||p.time==q.time)
    }
    internal fun choiceFollowsOwnedOpen(previousSequence:Long,edge:Long,shown:ForegroundActivityEvent?,focusedWindow:Int,now:Long):Boolean=
        NativeOverlayTransition.followsOwnedOpen(previousSequence,edge,shown,focusedWindow,now,6_500L)
    internal fun sdkFollowsClaim(origin:ForegroundActivityEvent,edge:Long,sdk:ForegroundActivityEvent?)=
        edge>=0L&&sdk!=null&&sdk.pkg==origin.pkg&&sdk.pkg==StartupPolicy.ANA&&sdk.window!=origin.window&&
            sdk.sequence>origin.sequence&&sdk.atUptime>edge&&AdSdkWindows.contains(sdk.component)
    /** A popup's copy is not attribution. Only the actual recent transition of the current unobstructed operation may close it. */
    internal class AckEdge(val origin:ForegroundActivityEvent,val enteredAt:Long,val isAd:Boolean) {
        private val edge=AdDispatchProtocol.SemanticEdge()
        fun allows(sdk:ForegroundActivityEvent?,ack:ForegroundActivityEvent?,window:Int,now:Long,
            accepted:Boolean,live:Boolean,competingPending:Boolean):Boolean {
            if(edge.entered||!accepted||!live||competingPending)return false
            if(isAd){
                if(!sdkFollowsClaim(origin,enteredAt,sdk)||sdk==null||sdk.window==window)return false
                return NativeOverlayTransition.followsOwnedOpen(sdk.sequence,sdk.atUptime,ack,window,now,325_000L)
            }
            return sdk==null&&NativeOverlayTransition.followsOwnedOpen(origin.sequence,enteredAt,ack,window,now,15_000L)
        }
        fun enter(current:Boolean)=edge.enter(current)
    }
    fun sameParticipation(admitted:Participation,shown:Participation)=admitted.day==shown.day&&
        (admitted.time==null||admitted.time==shown.time)
    fun nativeParticipation(labels:List<String>):Participation? {
        val raw=labels.filter{spaced(it).startsWith("参加日")}
        val seen=raw.map{participation(it)?:return null}.distinct()
        val full=seen.filter{it.time!=null}.singleOrNull()?:return null
        return full.takeIf{seen.all{s->sameParticipation(s,full)}}
    }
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
    internal fun candidate(detail:String,challengesOnly:Boolean)=!challengesOnly&&reasons.any{detail.contains(it)}
    fun retry(detail:String,loginState:String?,openDaily:Boolean,challengesOnly:Boolean)=
        candidate(detail,challengesOnly)&&!openDaily&&(loginState==null||loginState=="NOT_PRESENT")
}

object RewardClaimStore {
    private fun sp(c:Context)=c.getSharedPreferences("ana_reward_claim_v1",Context.MODE_PRIVATE)
    @Synchronized fun read(c:Context,date:String=TokyoDate.of()):JSONObject?=sp(c).getString(date,null)?.let{JSONObject(it)}
    private fun heldIn(row:JSONObject):Set<String>{
        val accumulated=row.optJSONArray("sealedAdCards")?.let{a->(0 until a.length()).map{a.getString(it)}.toSet()}.orEmpty()
        val log=row.optJSONArray("items")?:JSONArray()
        return RewardClaimPolicy.unresolvedAdDispatch((0 until log.length()).map{
            log.getJSONObject(it).let{o->o.getString("key") to o.getString("state")}
        },accumulated)
    }
    private fun datedPending(c:Context,today:LocalDate):List<Pair<LocalDate,Set<String>>> = sp(c).all.mapNotNull{(k,value)->
        val day=runCatching{LocalDate.parse(k)}.getOrNull()?:return@mapNotNull null
        if(day.isAfter(today))return@mapNotNull null
        check(value is String){"reward_daily_row_unreadable"}
        day to heldIn(JSONObject(value))
    }
    @Synchronized internal fun unresolved(c:Context,today:LocalDate,range:RewardRange):Set<String> =
        RewardClaimPolicy.pendingAcrossDays(datedPending(c,today),today,range)
    /** Deadline gates a new claim, not whether an old opaque result can still appear. */
    @Synchronized internal fun scenePending(c:Context,today:LocalDate):Set<String> =
        RewardClaimPolicy.possibleSceneOrigins(datedPending(c,today),today)
    @Synchronized fun update(c:Context,date:String,change:(JSONObject)->Unit):JSONObject{
        val row=read(c,date)?:JSONObject().put("date",date).put("items",JSONArray())
        change(row);row.put("updatedAt",System.currentTimeMillis())
        val items=row.optJSONArray("items")?:JSONArray()
        row.put("sealedAdCards",JSONArray(heldIn(row).sorted()))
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

/** Only generic list/return navigation uses this fence. The causally owned original claim has its own arbiter. */
internal class RewardGenericNavigation(private val clear:()->Boolean) {
    private var active=false
    fun atInput()=!active||clear()
    suspend fun <T> navigate(refused:T,work:suspend ()->T):T {
        if(!clear())return refused
        val previous=active
        active=true
        return try{work()}finally{active=previous}
    }
}
private data class RewardCard(val key:String,val title:String,val deadline:LocalDate,val tapX:Int,val tapY:Int,val joined:String,
    val participation:RewardClaimPolicy.Participation)

/**
 * Claims finished challenges' rewards, ad option first, one card at a time. ANA's own sheet is the only receipt:
 * an accepted ad remains sealed until exact native receipt evidence, even if the same offer reappears.
 * Never throws (except cancellation), never blocks the day: what is left stays for the next run.
 */
class RewardClaimTask(private val svc:AutoAccessibilityService) {
    private val ui=Ui(svc)
    private val pkg="us.ana_pocket.ANAPocket"
    private val close=AdUiClose(svc)
    private var canNavigate:()->Boolean={true}
    private var sourceDay:String?=null
    private val generic=RewardGenericNavigation{canNavigate()&&!RewardClaimPolicy.nativeRetained(svc,sourceDay?:TokyoDate.of())}
    private var ownedRewardStall:StalledAdRestart.RewardStall?=null
    init{ui.existingInputFence={canNavigate()&&generic.atInput()};close.existingInputFence{canNavigate()&&generic.atInput()}}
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
    private suspend fun tapNode(n:AccessibilityNodeInfo,allowed:()->Boolean={true}):Boolean {
        val r=Rect();n.getBoundsInScreen(r)
        if(r.isEmpty||!canNavigate())return false
        return ui.tapObserved(r.centerX(),r.centerY()){
            canNavigate()&&allowed()&&FocusedOwnedWindow.window(svc,pkg)==n.windowId&&n.refresh()&&n.isVisibleToUser&&n.isEnabled&&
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
        sourceDay=date
        RewardClaimStore.update(svc,date){it.put("range",range.name).put("state","RUNNING").put("runId",run)}
        val before=RewardClaimStore.claimed(RewardClaimStore.read(svc,date))
        // failed: given up this run; handled: claimed or found claimed, kept out even if the list is slow to refresh.
        val failed=mutableSetOf<String>();val handled=mutableSetOf<String>();val adAttempts=mutableMapOf<String,Int>()
        // Review R2: cards whose earlier ad dispatch has no recorded outcome stay out of this run (read once, persisted rows).
        // A ledger that cannot be read stops the step before any tap (nothing is cleared, nothing is claimed).
        val unresolved=try{RewardClaimStore.unresolved(svc,today,range)}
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
                if(unresolved.isNotEmpty()&&FocusedOwnedWindow.window(svc,pkg)!=null&&RewardClaimPolicy.choiceSheet(labels())){
                    reason=RewardClaimPolicy.AD_UNKNOWN_HOLD;break // never clear an opaque choice over an unresolved original
                }
                if(stopped(date)){reason="stopped";break}
                if(SystemClock.elapsedRealtime()>until){reason="time_budget";break}
                if(claims>=MAX_CLAIMS){reason="claim_cap";break}
                if(!AccountSafety.authorize(svc,"reward_claim")){reason="account_safety";break}
                // 11/28 02:50: right after an ANA restart the list was not reached; one settled second pass first.
                var reached=openUnclaimedList(date)
                if(!reached&&!stopped(date)&&!RewardClaimPolicy.nativeRetained(svc,date)){
                    Logger.i("REWARD","run=$run list_unreachable second_pass");delay(4000);reached=openUnclaimedList(date)
                }
                if(RewardClaimPolicy.nativeRetained(svc,date)){reason=RewardClaimPolicy.RETAINED_NATIVE;break}
                if(!reached){reason=RewardClaimPolicy.LIST_UNREACHABLE_REASON;evidence(run,"list_unreachable");break}
                val target=findTarget(date,today,range,failed+handled,ambiguous)
                if(RewardClaimPolicy.nativeRetained(svc,date)){reason=RewardClaimPolicy.RETAINED_NATIVE;break}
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
                    DailyNativePosition.COPY_HOLD,RewardClaimPolicy.RETAINED_NATIVE,"AD_INPUT_UNCERTAIN","AD_INPUT_NOT_SENT","reward_choice_original_unverified",
                    "receive_input_unverified","choice_not_shown"->{reason=r;break}
                    "AD_STUCK"->{reason="ad_stuck";break}
                    // Leaving or restoring an ad is not a receipt and does not unseal the original card.
                    RewardClaimPolicy.AD_UNKNOWN_HOLD,RewardClaimPolicy.PLAIN_UNKNOWN_HOLD->{failed.add(target.key);reason=r;break}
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
        val retained=RewardClaimPolicy.retainScene(reason)||RewardClaimPolicy.nativeRetained(svc,date)
        if(!retained)runCatching{leaveToList(date)}
        val text=range.label+"：本次领取 $now 条，今日共 "+RewardClaimStore.claimed(row)+" 条（看广告 "+row.optInt("claimedAd")+"）"
        return if(retained)RoutineStepResult("BLOCKED",text+"；原领取仍待证，现场已保留",false,RewardClaimPolicy.RETAINED_NATIVE)
            else if(outcome=="DONE")RoutineStepResult("DONE",text)
            else RoutineStepResult("PARTIALLY_COMPLETED",text+"；未领完："+TaskFailureText.short(reason))
    }

    /** Back to the list, closing a sheet or dialog that is still up. Never touches an ad. */
    private suspend fun leaveToList(date:String)=generic.navigate(Unit){leaveObservedList(date)}
    private suspend fun leaveObservedList(date:String){
        fun clear()=canNavigate()&&!stopped(date)&&!RewardClaimPolicy.nativeRetained(svc,date)
        fun nativeClose():AccessibilityNodeInfo?{
            if(!clear()||FocusedOwnedWindow.window(svc,pkg)==null||
                !MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity))return null
            val ns=nodes()
            val ids=ns.mapNotNull{it.viewIdResourceName?.takeIf{v->v.startsWith("$pkg:id/")}?.substringAfterLast('/')}.toSet()
            val texts=ns.map{ui.label(it)}
            if(!RewardClaimPolicy.closableChoiceSheet(pkg,texts,ids,false)&&!RewardClaimPolicy.closableDetailSheet(pkg,texts,ids,false))return null
            return ns.singleOrNull{it.isEnabled&&it.isClickable&&it.viewIdResourceName=="$pkg:id/close"&&
                it.parent?.viewIdResourceName=="$pkg:id/headerLayout"}
        }
        repeat(3){
            if(!clear())return
            ui.refreshCache()
            val target=nativeClose()?:return
            val owner=CheckinRuntime.ownership.owner()?.takeIf{it.app=="ANA"&&it.run==AutoAccessibilityService.currentRunId}?:return
            if(!ui.clickExactSemanticOwned(target,owner){clear()&&nativeClose()==target})return
            delay(1200)
        }
    }

    private fun bottomTab(label:String)=nodes().lastOrNull{n->val r=Rect();n.getBoundsInScreen(r);ui.label(n).trim()==label&&r.top>ui.screenSize().second*.8}
    private fun topLabel(label:String,maxTop:Int)=nodes().firstOrNull{n->val r=Rect();n.getBoundsInScreen(r);ui.label(n).trim()==label&&r.top<maxTop}
    private fun onChallengeList()=labels().let{l->l.contains("参加可能")&&l.contains("参加中")&&l.contains("履歴")}
    private fun unclaimedChip()=nodes().firstOrNull{ui.label(it).trim()=="報酬未受取"}
    private fun list()=nodes().firstOrNull{it.viewIdResourceName=="$pkg:id/list"}

    /** ためる → チャレンジ → 参加中 → 報酬未受取, each step checked on the fresh tree. */
    private suspend fun openUnclaimedList(date:String):Boolean=generic.navigate(false){openObservedUnclaimedList(date)}
    private suspend fun openObservedUnclaimedList(date:String):Boolean {
        repeat(4){attempt->
            if(!canNavigate()||RewardClaimPolicy.nativeRetained(svc,date))return false
            if(stopped(date)){Logger.i("REWARD","list_open attempt=$attempt stopped stopReq=${AutoAccessibilityService.stopRequested} connected=${AutoAccessibilityService.isConnected()}");return false}
            if(attempt>0)Logger.i("REWARD","list_open attempt=$attempt pkg=${ui.currentPackage()} onList=${onChallengeList()} chip=${unclaimedChip()!=null} list=${list()!=null}")
            ui.refreshCache()
            if(ui.currentPackage()!=pkg){if(!canNavigate())return false;ui.launchApp(pkg);waitFor(8000,date){ui.currentPackage()==pkg};delay(1500);ui.refreshCache()}
            if(!canNavigate())return false
            // A sheet or dialog left from an earlier card.
            if(byId("close_button")!=null||byId("button_receive")!=null||byId("text_attended")!=null||RewardClaimPolicy.choiceSheet(labels())){
                leaveToList(date);ui.refreshCache()
                if(RewardClaimPolicy.nativeRetained(svc,date)||RewardClaimPolicy.choiceSheet(labels())||rewardReceiptClose()!=null)return false
            }
            if(!onChallengeList()){
                bottomTab("ためる")?.let{tapNode(it);waitFor(4000,date){topLabel("チャレンジ",320)!=null}}
                topLabel("チャレンジ",320)?.let{tapNode(it);waitFor(4000,date){onChallengeList()}}
            }
            if(!onChallengeList()){if(attempt>=1&&canNavigate()&&!RewardClaimPolicy.nativeRetained(svc,date))ui.back();delay(1500);return@repeat}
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
        repeat(80){if(stopped(date)||!canNavigate())return;val l=list()?:return
            if(!ui.scopedScroll(l,AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))return
            delay(150);ui.refreshCache()}
    }

    private fun cards(today:LocalDate):List<RewardCard> {
        val l=list()?:return emptyList();val lr=Rect();l.getBoundsInScreen(lr)
        // ANA's floating notice banner (30,1328-690,1424 on 11/23) sits over the list's lower edge and is clickable.
        val covers=nodes().filter{it.viewIdResourceName?.substringAfterLast('/') in setOf("banner","banner_ad_layout")}.map{val r=Rect();it.getBoundsInScreen(r);r}
        return nodes().filter{it.viewIdResourceName=="$pkg:id/text_name"}.mapNotNull{name->
            val card=generateSequence(name){it.parent}.drop(1).take(4).firstOrNull{it.isClickable}?:return@mapNotNull null
            val f=descendants(card)
            val status=f.singleOrNull{it.viewIdResourceName=="$pkg:id/text_status"}?.let{ui.label(it)}?:return@mapNotNull null
            val joined=f.singleOrNull{it.viewIdResourceName=="$pkg:id/text_period"}?.let{ui.label(it)}?:return@mapNotNull null
            val participation=RewardClaimPolicy.participation(joined)?:return@mapNotNull null
            val deadline=RewardClaimPolicy.cardDeadline(status,today)?:return@mapNotNull null
            val r=Rect();name.getBoundsInScreen(r)
            if(r.top<lr.top||r.bottom>lr.bottom||r.width()<=0||covers.any{it.contains(r.centerX(),r.centerY())})return@mapNotNull null
            val title=ui.label(name).trim()
            RewardCard(RewardClaimPolicy.cardKey(title,participation,deadline),title,deadline,r.centerX(),r.centerY(),joined,participation)
        }
    }
    private fun descendants(root:AccessibilityNodeInfo):List<AccessibilityNodeInfo>{
        val out=mutableListOf<AccessibilityNodeInfo>();val q=ArrayDeque(listOf(root to 0))
        while(q.isNotEmpty()&&out.size<80){val(n,d)=q.removeFirst();out.add(n);if(d<5)for(i in 0 until n.childCount)n.getChild(i)?.let{q.add(it to d+1)}}
        return out
    }
    private fun signature()=nodes().filter{it.viewIdResourceName=="$pkg:id/text_name"}.joinToString("|"){val r=Rect();it.getBoundsInScreen(r);ui.label(it)+"@"+r.top}

    private suspend fun findTarget(date:String,today:LocalDate,range:RewardRange,failed:Set<String>,ambiguous:MutableSet<String>):RewardCard?=
        generic.navigate<RewardCard?>(null){findObservedTarget(date,today,range,failed,ambiguous)}
    private suspend fun findObservedTarget(date:String,today:LocalDate,range:RewardRange,failed:Set<String>,ambiguous:MutableSet<String>):RewardCard? {
        var same=0;var previous=""
        repeat(150){
            if(stopped(date))return null
            ui.refreshCache()
            val visible=cards(today)
            val dup=RewardClaimPolicy.ambiguousKeys(visible.map{it.key})
            if(dup.isNotEmpty()&&ambiguous.addAll(dup))Logger.i("REWARD","ambiguous_card_identity cards=${dup.size} skipped=true")
            visible.firstOrNull{card->RewardClaimPolicy.inRange(card.deadline,today,range)&&card.key !in dup&&
                failed.none{RewardClaimPolicy.mayBeSameCard(it,card.key)}}?.let{return it}
            if(visible.isNotEmpty()&&visible.all{RewardClaimPolicy.beyond(it.deadline,today,range)})return null
            val sig=signature();same=if(sig==previous)same+1 else 0;previous=sig
            if(same>=3)return null
            val l=list()?:return null
            if(!canNavigate())return null
            if(!ui.scopedScroll(l,AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)){
                val(w,h)=ui.screenSize();ui.swipe(w/2,(h*.75).toInt(),w/2,(h*.4).toInt(),400)
            }
            delay(600)
        }
        return null
    }

    /** Read the original native detail, never a loose status/participation label from the entire window. */
    private fun exactRewardDetail(card:RewardCard,requireDue:Boolean):RewardClaimPolicy.Participation?{
        val w=FocusedOwnedWindow.window(svc,pkg)?:return null
        if(!MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity)||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))
            return null
        val ns=nodes().filter{it.windowId==w&&it.packageName?.toString()==pkg}
        val anchors=ns.filter{it.viewIdResourceName=="$pkg:id/text_name"&&ui.label(it).trim()==card.title}
        val anchor=anchors.singleOrNull()?:return null
        val sheet=generateSequence(anchor.parent){it.parent}.take(12)
            .firstOrNull{it.windowId==w&&it.viewIdResourceName=="$pkg:id/design_bottom_sheet"}?:return null
        fun within(n:AccessibilityNodeInfo)=generateSequence(n.parent){it.parent}.take(12)
            .takeWhile{it.windowId==w&&it.packageName?.toString()==pkg&&it.className?.toString()?.contains("WebView")!=true}
            .any{it==sheet}
        val own=ns.filter(::within)
        if(own.count{it.viewIdResourceName=="$pkg:id/text_name"}!=1)return null
        if(requireDue&&own.filter{it.viewIdResourceName=="$pkg:id/text_period"}.mapNotNull{
                RewardClaimPolicy.detailDeadline(ui.label(it))
            }.singleOrNull()!=card.deadline)return null
        val p=RewardClaimPolicy.nativeParticipation(own.filter{it.viewIdResourceName=="$pkg:id/text_attended"}.map{ui.label(it)})?:return null
        return p.takeIf{RewardClaimPolicy.sameParticipation(card.participation,it)&&FocusedOwnedWindow.window(svc,pkg)==w}
    }

    private data class RewardChoicePanel(val event:ForegroundActivityEvent,val sheet:AccessibilityNodeInfo,
        val ad:AccessibilityNodeInfo?,val plain:AccessibilityNodeInfo?)
    private fun rewardChoicePanel():RewardChoicePanel? {
        ui.refreshCache()
        val w=FocusedOwnedWindow.window(svc,pkg)?:return null
        val event=svc.activityEvent?:return null
        if(event.pkg!=pkg||event.window!=w||!MaxBoostDialogPolicy.nativeHost(event.component)||
            AdSdkWindows.contains(event.component)||AutoAccessibilityService.foregroundActivity!=event.component)return null
        val ns=nodes().filter{it.windowId==w&&it.packageName?.toString()==pkg}
        val sheet=ns.singleOrNull{it.viewIdResourceName=="$pkg:id/design_bottom_sheet"}?:return null
        fun inside(n:AccessibilityNodeInfo)=generateSequence(n.parent){it.parent}.take(12)
            .takeWhile{it.windowId==w&&it.packageName?.toString()==pkg&&it.className?.toString()?.contains("WebView")!=true}
            .any{it==sheet}
        val own=ns.filter(::inside)
        val header=own.singleOrNull{it.viewIdResourceName=="$pkg:id/headerLayout"}?:return null
        val title=own.singleOrNull{it.viewIdResourceName=="$pkg:id/title"&&RewardClaimPolicy.choiceSheet(listOf(ui.label(it)))}?:return null
        if(title.parent!=header||own.none{it.viewIdResourceName=="$pkg:id/close"&&it.parent==header})return null
        fun controls(id:String)=own.filter{it.viewIdResourceName=="$pkg:id/$id"}
        val ad=controls("button_reward_ad");val plain=controls("button_reward")
        if(ad.size>1||plain.size>1||ad.isEmpty()&&plain.isEmpty())return null
        fun valid(n:AccessibilityNodeInfo)=n.isEnabled&&n.isClickable&&n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK}
        return RewardChoicePanel(event,sheet,ad.singleOrNull()?.takeIf(::valid),plain.singleOrNull()?.takeIf(::valid))
            .takeIf{svc.activityEvent==event&&FocusedOwnedWindow.window(svc,pkg)==w}
    }

    /** One card: CLAIMED_AD, CLAIMED_PLAIN, ALREADY, AD_FAILED, AD_STUCK or a failure reason. */
    private suspend fun claim(run:String,date:String,today:LocalDate,card:RewardCard,adAttempts:Int):String {
        val initial=ui.root()?.windowId?:return "detail_not_opened"
        val opened=generic.navigate<Ui.ObservedTapResult?>(null){
            ui.tapObserved(card.tapX,card.tapY){canNavigate()&&generic.atInput()&&!stopped(date)&&
                FocusedOwnedWindow.window(svc,pkg)==initial&&cards(today).singleOrNull{it.key==card.key}==card}
        }
        if(!canNavigate())return DailyNativePosition.COPY_HOLD
        if(RewardClaimPolicy.nativeRetained(svc,date))return RewardClaimPolicy.RETAINED_NATIVE
        if(opened==null)return "detail_not_opened"
        if(opened.completed!=true)return "detail_not_opened"
        if(!waitFor(8000,date){byId("button_receive")!=null||text("text_status")?.let{RewardClaimPolicy.claimed(it)}==true})return "detail_not_opened"
        delay(500);ui.refreshCache()
        val exactParticipation=exactRewardDetail(card,requireDue=true)?:run{
            evidence(run,"identity");return "detail_identity_mismatch"
        }
        val detailOwner=CheckinRuntime.ownership.owner()?.takeIf{it.app=="ANA"&&it.run==run}?:return "detail_identity_mismatch"
        val sealedKey=RewardClaimPolicy.cardKey(card.title,exactParticipation,card.deadline)
        fun liveOriginal()=canNavigate()&&!stopped(date)&&AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==run&&
            CheckinRuntime.ownership.valid(detailOwner,SystemClock.elapsedRealtime())&&AccountSafetyStore.pending(svc)==null
        fun offerStillOriginal()=liveOriginal()&&exactRewardDetail(card,true)==exactParticipation&&liveOriginal()
        if(text("text_status")?.let{RewardClaimPolicy.claimed(it)}==true&&offerStillOriginal()){
            RewardClaimStore.item(svc,date,sealedKey,"ALREADY");leaveToList(date);return "ALREADY"
        }
        val receive=byId("button_receive")?:return "receive_button_missing"
        // Review R3 (I6): one 報酬を受け取る, one ad option, one plain option, or no press at all (closed with the header ×).
        if(RewardClaimPolicy.ambiguousControls(mapOf("button_receive" to count("button_receive"))).isNotEmpty()){
            evidence(run,"receive_ambiguous");leaveToList(date);return "receive_button_ambiguous"}
        if(!RewardClaimPolicy.receiveButton(ui.label(receive))){leaveToList(date);return "receive_button_changed"}
        val receiveNow=settled("button_receive",date)?:run{
            Logger.i("REWARD","run=$run receive_offscreen title=${card.title}");evidence(run,"receive_offscreen");leaveToList(date);return RewardClaimPolicy.OFFSCREEN}
        var preChoiceSequence=0L;var openedChoiceAt=0L
        if(!ui.clickExactSemanticOwned(receiveNow,detailOwner){
                if(!offerStillOriginal()||RewardClaimPolicy.choiceSheet(labels())||count("button_receive")!=1||byId("button_receive")!=receiveNow||
                    !RewardClaimPolicy.receiveButton(ui.label(receiveNow)))false
                else{
                    preChoiceSequence=svc.activityEvent?.sequence?:0L
                    openedChoiceAt=SystemClock.uptimeMillis()
                    true
                }
            })return "receive_input_unverified"
        var bound:RewardChoicePanel?=null
        if(!waitFor(6000,date){
                rewardChoicePanel()?.takeIf{p->liveOriginal()&&RewardClaimPolicy.choiceFollowsOwnedOpen(
                    preChoiceSequence,openedChoiceAt,p.event,p.sheet.windowId,SystemClock.uptimeMillis())}?.let{bound=it}
                bound!=null
            }){evidence(run,"no_choice");return "reward_choice_original_unverified"}
        val choice=bound?:return "reward_choice_original_unverified"
        fun choiceStillOriginal()=liveOriginal()&&rewardChoicePanel()==choice&&liveOriginal()
        fun competing()=runCatching{RewardClaimStore.scenePending(svc,today).any{it!=sealedKey}}.getOrDefault(true)
        delay(400);if(!choiceStillOriginal())return "reward_choice_original_unverified"
        if(RewardClaimPolicy.ambiguousControls(mapOf("button_reward_ad" to count("button_reward_ad"),"button_reward" to count("button_reward"))).isNotEmpty()){
            evidence(run,"choice_ambiguous");leaveToList(date);return "reward_choice_ambiguous"}
        val adButton=choice.ad;val plain=choice.plain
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
            if(!choiceStillOriginal()||choice.plain!=plainNow)return "reward_choice_original_unverified"
            RewardClaimStore.item(svc,date,sealedKey,"PLAIN_DISPATCHED",plainPoints)
            val edge=AdDispatchProtocol.SemanticEdge()
            var sentAt=-1L
            val plainSent=ui.clickExactSemanticOwned(plainNow,detailOwner){
                val entered=edge.enter(choiceStillOriginal()&&choice.plain==plainNow&&count("button_reward")==1&&byId("button_reward")==plainNow)
                if(entered)sentAt=SystemClock.uptimeMillis()
                entered
            }
            if(!edge.entered){
                RewardClaimStore.item(svc,date,sealedKey,"PLAIN_INPUT_NOT_SENT",plainPoints,"guard_refused_before_action")
                return if(canNavigate())"reward_choice_original_unverified" else DailyNativePosition.COPY_HOLD
            }
            if(!plainSent)return RewardClaimPolicy.PLAIN_UNKNOWN_HOLD
            val ok=afterReward(date,card,exactParticipation,RewardClaimPolicy.AckEdge(choice.event,sentAt,false),
                competing=::competing,live=::liveOriginal)
            if(!ok||!liveOriginal())return RewardClaimPolicy.PLAIN_UNKNOWN_HOLD
            RewardClaimStore.item(svc,date,sealedKey,"CLAIMED_PLAIN",plainPoints,"ad_unavailable_expires_today")
            leaveToList(date);return "CLAIMED_PLAIN"
        }
        if(!AccountSafety.authorize(svc,"reward_claim_ad")){leaveToList(date);return "account_safety"}
        // H14 R4f: nothing is recorded or tapped until the option has settled on the screen.
        val adNow=settled("button_reward_ad",date)?:run{
            val r=Rect().also{adButton.getBoundsInScreen(it)}
            Logger.i("REWARD","run=$run ad_option_offscreen bounds=$r title=${card.title}");evidence(run,"ad_offscreen");leaveToList(date);return RewardClaimPolicy.OFFSCREEN}
        if(!choiceStillOriginal()||choice.ad!=adNow)return "reward_choice_original_unverified"
        RewardClaimStore.item(svc,date,sealedKey,"AD_DISPATCHED",adPoints)
        // H14 R4d (evidence only, same single tap): 830 "ad not started" sheets had no record of whether the tap left the
        // phone at all. The gesture result and the button state at that moment are written down.
        val adRect=Rect().also{adNow.getBoundsInScreen(it)}
        val owner=detailOwner
        val expectedWindow=adNow.windowId
        val edge=AdDispatchProtocol.SemanticEdge()
        var sentAt=-1L
        val sent=ui.clickExactSemanticOwned(adNow,owner){
            ui.refreshCache()
            val same=choiceStillOriginal()&&choice.ad==adNow&&MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity)&&
                FocusedOwnedWindow.window(svc,pkg)==expectedWindow&&count("button_reward_ad")==1&&
                byId("button_reward_ad")==adNow&&adNow.refresh()&&adNow.isVisibleToUser&&adNow.isEnabled&&
                Rect().also{adNow.getBoundsInScreen(it)}==adRect&&RewardClaimPolicy.choiceSheet(labels())
            val entered=edge.enter(same)
            if(entered)sentAt=SystemClock.uptimeMillis()
            entered
        }
        Logger.i("REWARD","run=$run ad_option_semantic entered=${edge.entered} accepted=$sent")
        if(!edge.entered){
            RewardClaimStore.item(svc,date,sealedKey,"AD_INPUT_NOT_SENT",adPoints,"guard_refused_before_action")
            return if(canNavigate())"AD_INPUT_NOT_SENT" else DailyNativePosition.COPY_HOLD
        }
        if(!sent||!canNavigate())return if(canNavigate())"AD_INPUT_UNCERTAIN" else DailyNativePosition.COPY_HOLD
        var sdkProof:ForegroundActivityEvent?=null
        val watched=watchAd(run,date){stamp->
            svc.activityEvent?.takeIf{event->
                event.window==stamp.window&&event.component==stamp.activity&&stamp.current(svc)&&
                    RewardClaimPolicy.sdkFollowsClaim(choice.event,sentAt,event)
            }?.let{sdkProof=it}
        }
        if(!canNavigate())return DailyNativePosition.COPY_HOLD
        fun liveReceipt()=liveOriginal()
        val recovered=if(watched=="STUCK"){
            evidence(run,"ad_stuck");FaultStore.capture(svc,run,"reward","ad_timeout_300s")
            liveReceipt()&&StalledAdRestart.restartForRewardStuck(svc,date,run,sealedKey,ownedRewardStall){liveReceipt()}
        }else false
        if(!canNavigate())return DailyNativePosition.COPY_HOLD
        val ack=if(!recovered&&watched=="RETURNED")RewardClaimPolicy.AckEdge(choice.event,sentAt,true) else null
        val ok=liveReceipt()&&(watched=="RETURNED"||recovered)&&afterReward(date,card,exactParticipation,ack,
            sdkProof,::competing,::liveReceipt)
        if(ok&&liveReceipt()){
            RewardClaimStore.item(svc,date,sealedKey,"CLAIMED_AD",adPoints)
            leaveToList(date);return "CLAIMED_AD"
        }
        Logger.i("REWARD","run=$run dispatched_outcome_held watch=$watched restart_observed=$recovered")
        evidence(run,"ad_dispatched_result_unverified")
        return RewardClaimPolicy.AD_UNKNOWN_HOLD
    }

    /** The OK on 「報酬を受け取りました」, then the sheet's own 「報酬受け取り済み」. */
    /** Review R3 (I4): the claimed status counts only on this card's own sheet (same name and 受取期限). */
    private fun ownedReceipt(card:RewardCard)=RewardClaimPolicy.ownedReceipt(text("text_status"),text("text_name"),text("text_period"),card.title,card.deadline)
    private fun ownedAfterClaim(date:String,card:RewardCard)=RewardClaimPolicy.ownedReceiptAfterClaim(
        text("text_status"),text("text_name"),labels(),card.title,card.joined,LocalDate.parse(date))
            .also{if(it)Logger.i("REWARD","receipt_by_claim_date title=${card.title} joined=${card.joined}")}
    private suspend fun afterReward(date:String,card:RewardCard,participation:RewardClaimPolicy.Participation,
        currentAck:RewardClaimPolicy.AckEdge?,sdk:ForegroundActivityEvent?=null,competing:()->Boolean,live:()->Boolean):Boolean {
        fun native()=live()&&canNavigate()&&!stopped(date)&&MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity)&&
            FocusedOwnedWindow.window(svc,pkg)!=null&&!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)
        fun verified()=native()&&exactRewardDetail(card,false)==participation&&
            (ownedReceipt(card)||ownedAfterClaim(date,card))&&native()
        val until=SystemClock.elapsedRealtime()+15_000L
        while(SystemClock.elapsedRealtime()<until&&!stopped(date)&&live()&&canNavigate()){
            ui.refreshCache()
            if(verified())return true
            val owner=CheckinRuntime.ownership.owner()?.takeIf{it.app=="ANA"&&it.run==AutoAccessibilityService.currentRunId}
            val popup=if(currentAck!=null&&native()&&owner!=null)rewardReceiptClose() else null
            val presentation=svc.activityEvent
            fun ownsPopup()=popup!=null&&currentAck?.allows(sdk,presentation,popup.windowId,SystemClock.uptimeMillis(),
                accepted=true,live=native(),competingPending=competing())==true&&
                    svc.activityEvent==presentation&&rewardReceiptClose()==popup&&svc.activityEvent==presentation&&native()
            if(popup!=null&&owner!=null&&currentAck!=null&&ownsPopup()){
                ui.clickExactSemanticOwned(popup,owner){currentAck.enter(ownsPopup())}
                delay(1200)
            }else delay(600)
        }
        ui.refreshCache()
        if(verified())return true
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

    /** Real reward acknowledgement found in the reward archive; authorizes closing only, never the claim itself. */
    private fun rewardReceiptClose():AccessibilityNodeInfo?{
        val window=FocusedOwnedWindow.window(svc,pkg)?:return null
        val ns=nodes().filter{it.windowId==window&&it.packageName?.toString()==pkg}
        fun id(short:String)=ns.singleOrNull{it.viewIdResourceName=="$pkg:id/$short"}
        val title=id("title_text_view")?.takeIf{ui.label(it)=="報酬を受け取りました"}?:return null
        val button=id("close_button")?.takeIf{it.isEnabled&&it.isClickable}?:return null
        val label=id("close_button_ok")?.takeIf{it.parent==button&&ui.label(it)=="OK"}?:return null
        if(id("image_close")==null||label.windowId!=title.windowId||button.actionList.none{it.id==AccessibilityNodeInfo.ACTION_CLICK})
            return null
        return button.takeIf{FocusedOwnedWindow.window(svc,pkg)==window}
    }

    /** The rewarded ad, closed only by the shared close recognizer. "RETURNED", "NOT_STARTED" or "STUCK". */
    private suspend fun watchAd(run:String,date:String,rememberSdk:(StalledAdRestart.WatchSdk)->Unit):String {
        ownedRewardStall=null
        close.beginFlow()
        try{
            val start=SystemClock.elapsedRealtime();var left=false;var lastClose=0L
            while(SystemClock.elapsedRealtime()-start<300_000L){
                if(stopped(date)||!canNavigate())return "STOPPED"
                close.restoreAdAfterStore();ui.refreshCache()
                if(!canNavigate())return DailyNativePosition.COPY_HOLD
                val sdk=StalledAdRestart.watchSdk(svc)
                val inAd=ui.currentPackage()!=pkg||close.isRecoverableSurface()
                if(sdk!=null){left=true;rememberSdk(sdk)}
                if(!inAd){
                    val l=labels()
                    if(left&&(rewardReceiptClose()!=null||text("text_status")?.let{RewardClaimPolicy.claimed(it)}==true))return "RETURNED"
                    if(AdSignals.error(l))return "AD_ERROR" // error copy is not an exact original receipt or an input replay grant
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
                    val verdict=close.dispatchCommonMBridgeClose(x){left&&!stopped(date)&&canNavigate()}
                    if(verdict!=MBridgePlaybackPolicy.CommonClose.NOT_THIS_TYPE){
                        if(sdk?.current(svc)==true&&x.viewIdResourceName==MBridgePlaybackPolicy.WEB_CLOSE_ID&&
                            verdict in setOf(MBridgePlaybackPolicy.CommonClose.SENT,MBridgePlaybackPolicy.CommonClose.UNCERTAIN)){
                            val box=Rect().also{x.getBoundsInScreen(it)}
                            ownedRewardStall=StalledAdRestart.RewardStall(sdk,
                                AdCloseControl(sdk.window,box.left,box.top,box.right,box.bottom),SystemClock.elapsedRealtime())
                        }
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
