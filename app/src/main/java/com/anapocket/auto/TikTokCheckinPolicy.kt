package com.anapocket.auto

/**
 * TikTok Lite gift page (Lynx-rendered: no accessibility text, so everything is read from screenshots).
 * Only the four daily controls are ever tapped: the 14-day チェックイン, the 翌日報酬 獲得する claim, アンロック and the bonus 受け取る
 * (since the 11/25 感謝祭 layout the first two read 受け取る too, always taken beside their own card title).
 * Invite, campaign, ad, reminder and exchange controls are never targets.
 */
object TikTokCheckinPolicy {
    val TASKS=listOf("checkin","claim","unlock","bonus_reward")
    /**
     * Frames read per pass while scrolling down the gift page. 11/16-11/17 the 14日連続 card came into reach after ~8 swipes;
     * 11/18 a 「新規ユーザーを招待して 2,800円分」 card above it pushed it past 10 and all four tasks read not found.
     * The step stays the same (shorter than a card), so only the reach grows; scanning still stops at the first match.
     */
    const val SEEK_SWIPES=18
    private fun n(t:String)=t.replace(Regex("\\s"),"")
    /** Words that must never be inside the box of anything Tuffy taps on this app. */
    private val forbidden=Regex("AD|広告|リマインド|参加|始める|開始|招待|交換|換金|シェア|スタート|回す|受け取る$")
    fun safeTarget(line:CheckinLine)=!forbidden.containsMatchIn(n(line.text))
    /** A 受け取る that one of the daily cards' own button finders returned (never any other 受け取る on the page). */
    fun cardReceive(line:CheckinLine)=n(line.text)=="受け取る"
    /**
     * 11/25 感謝祭 layout: the daily cards (「14日間連続チェックインで獲得」, 「今日の報酬を受け取ろう」) carry a red 受け取る on the
     * title's own row, right of it, where the old ones had チェックイン / 獲得する under the title.
     */
    private fun receiveBeside(lines:List<CheckinLine>,a:CheckinLine)=receivesBeside(lines,a).firstOrNull()
    private fun receivesBeside(lines:List<CheckinLine>,a:CheckinLine)=lines.filter{n(it.text)=="受け取る"&&it.left>=a.right-20&&it.top>=a.top-60&&it.top<=a.bottom+80}
    /**
     * Review R2 (ambiguous targets): a press target is handed out only when exactly one card title and exactly one
     * control of that card are on screen. Two titles, or two candidate controls for one card, name no target at all.
     * Reading (done / claimed / counter) keeps its own finders; only what may be pressed is narrowed here.
     */
    private fun <T> only(c:List<T>)=c.singleOrNull()
    private fun doneBeside(lines:List<CheckinLine>,a:CheckinLine)=lines.firstOrNull{it!==a&&it.left>=a.right-20&&it.top>=a.top-60&&it.top<=a.bottom+80&&
        Regex("済み|獲得しました|明日").containsMatchIn(n(it.text))}
    /**
     * Header of the red points card. 11/25 12:38 (感謝祭 layout) it read 「あなたのポイント」 · 「1,337円分 =133,723」 ·
     * 「換金可能」 instead of 「獲得ポイント」 · 「クーポンと交換」, so the loaded page was never recognised and all four
     * tasks timed out at 90 s.
     */
    private val pointsHeader=Regex("獲得ポイント|あなたのポイント")
    fun giftPage(lines:List<CheckinLine>):Boolean {val t=lines.joinToString(""){n(it.text)}
        return pointsHeader.containsMatchIn(t)&&(t.contains("ギフトをもらおう")||t.contains("クーポンと交換")||t.contains("換金可能"))}
    /** The bottom navigation entry of the feed. */
    // Under a dimming popup OCR reads ギフト as ギラト and 首页 as 首頁, so the middle glyph is free.
    private val giftLabel=Regex("^ギ.ト$")
    fun giftTab(lines:List<CheckinLine>,height:Int)=only(lines.filter{giftLabel.matches(n(it.text))&&it.top>height*.86})
    /** Feed or gift page is on screen (possibly under a popup). */
    // 11/29 14:00: a gift page resumed scrolled down shows only the compact 「P142,031 >」 balance at the top.
    fun loaded(lines:List<CheckinLine>)=lines.any{val t=n(it.text);giftLabel.matches(t)||pointsHeader.containsMatchIn(t)||Regex("^首[页頁]$").matches(t)||
        it.top<250&&compactBalance.matches(t)}||reservePage(lines)
    // 12/23 10:46: the coin was read as 「O177,609 >」, so a scrolled gift page counted as not loaded.
    private val compactBalance=Regex("^[PO][0-9]{1,3}(?:,[0-9]{3})+>?$")
    /** OCR returns lines in block order, not reading order; a sentence split over two lines is only whole when sorted. */
    private fun reading(lines:List<CheckinLine>)=lines.sortedWith(compareBy({it.top},{it.left})).joinToString(""){n(it.text)}
    fun popup(lines:List<CheckinLine>):Boolean {val kept=claimedButton(lines);val t=reading(if(kept==null)lines else lines-kept)
        // 11/11 07:30: on launch the feed showed 「14日連続でチェックインして獲得しよう」 over the ギフト tab; it is closed with
        // its round ✕ and the check-in is then done on the gift page like any other day.
        // 12/23 10:25: a few seconds after the receipt its title turned into 「明日チェックインしてを獲得しよう」 and hid the page for
        // the other three tasks; the 「7日間チェックインしました」 bubble is on every streak popup and never on the page itself.
        return Regex("期限が切れ|[0-9]日間チェックインしました|参加する|始める|リマインドする|おめでとう|獲得しました|受け取りに来て|チャンス|連続チェックインに失敗|$STREAK_INVITE").containsMatchIn(t)}
    // 11/13 20:49 OCR split the invitation as 「14日連続でチェックインし、」+「て獲得しよう」.
    // 12/23 10:00 year-end wording: 「年末年始特別企画！14日連続チェックインでポイントを受け取ろう」 (gift page card: 14日間連続…で獲得).
    private const val STREAK_INVITE="連続でチェックインし[、,，]?て|日連続チェックインで.{0,8}を受け取ろう"
    /** Feed only (never the gift page, whose card has the same words): the 14日連続 invitation may be dismissed with system Back. */
    fun backDismissible(lines:List<CheckinLine>):Boolean {val t=reading(lines)
        return Regex(STREAK_INVITE).containsMatchIn(t)&&!giftPage(lines)}
    fun okButton(lines:List<CheckinLine>)=only(lines.filter{n(it.text).equals("OK",true)})
    /** Card anchors. */
    // 11/29 12:37: the title over the day strip read only 「14日間連チェ」 (rest of the line cut by OCR), so the done card
    // (明日チェックインして… under it) was never recognised and a check-in that had been credited stayed unconfirmed.
    // Review I6/S5: that cut title is only good for READING the done state. A press still needs the full 連続チェックイン title.
    fun checkinTitle(lines:List<CheckinLine>)=strictCheckinTitle(lines)?:lines.firstOrNull{val t=n(it.text)
        Regex("^[0-9]+日間連").containsMatchIn(t)&&!t.contains("失敗")}
    private fun strictCheckinTitles(lines:List<CheckinLine>)=lines.filter{n(it.text).contains("連続チェックイン")&&!n(it.text).contains("失敗")}
    private fun strictCheckinTitle(lines:List<CheckinLine>)=strictCheckinTitles(lines).firstOrNull()
    private fun below(lines:List<CheckinLine>,anchor:CheckinLine,max:Int)=lines.filter{it.top>anchor.bottom&&it.top-anchor.bottom<max}
    /** Review G1: the texts of a page where a card was not found, in reading order, redacted, long digit runs masked. */
    fun missDigest(lines:List<CheckinLine>)=DiagnosticPrivacy.redact(lines.sortedWith(compareBy({it.top},{it.left}))
        .joinToString(" | "){it.top.toString()+":"+it.text.replace(Regex("[0-9]{6,}"),"#")}).replace("\n"," ").take(900)
    // ---- 12/23: what to look for when the known card is not there ----
    private val checkinWord=Regex("チェックイン|ログインボーナス|連続ログイン")
    private val notCheckin=Regex("失敗|明日|友達|招待|AD|広告|動画|しない|しました|済|ルーレット|カムバック")
    private val pressWord=Regex("^(今すぐ|今日の?)?(チェックイン|受け取る|受取|獲得する|もらう|GET)(する)?$")
    /** Any card about checking in, whatever its title, with exactly one press word beside or under it on the whole page. */
    fun looseCheckinButton(lines:List<CheckinLine>):CheckinLine?{
        val press=lines.filter{pressWord.matches(n(it.text))}
        val named=press.filter{checkinWord.containsMatchIn(n(it.text))}
        if(named.isNotEmpty())return only(named)
        val cards=lines.filter{checkinWord.containsMatchIn(n(it.text))&&!notCheckin.containsMatchIn(n(it.text))}
        return only(press.filter{b->cards.any{a->b.left>=a.right-20&&b.top>=a.top-60&&b.top<=a.bottom+80}})
    }
    fun looseCheckinDone(lines:List<CheckinLine>)=lines.any{Regex("明日チェックイン|チェックイン(済|完了)|本日.{0,6}チェックイン.{0,4}(済|完了|しました)").containsMatchIn(n(it.text))}
    /**
     * The streak popup's own チェックイン is the daily check-in too. Used only when that popup cannot be closed.
     * It shows today's cell; the popup after the check-in (明日チェックインして…) has no such button.
     */
    fun popupCheckinButton(lines:List<CheckinLine>):CheckinLine?{
        if(giftPage(lines)||streakDays(lines)==null&&!Regex(STREAK_INVITE).containsMatchIn(reading(lines)))return null
        if(lines.none{n(it.text)=="今日"})return null
        return only(lines.filter{n(it.text)=="チェックイン"})
    }
    /** 「7日間チェックインしました」 on a streak popup. */
    fun streakDays(lines:List<CheckinLine>)=lines.firstNotNullOfOrNull{Regex("([0-9]{1,3})日間チェックインしました").find(n(it.text))?.groupValues?.get(1)?.toInt()}
    fun streakAdvanced(before:List<CheckinLine>,after:List<CheckinLine>):Boolean{val a=streakDays(before)?:return false;val b=streakDays(after)?:return false;return b==a+1}
    /** The points page by its content when its header words have changed: at least three independent signs. */
    fun giftLike(lines:List<CheckinLine>):Boolean{val t=lines.map{n(it.text)}
        return listOf(Regex("[0-9]円分"),Regex("^(換金|交換|換金する|交換する)$|換金可能"),Regex("^=?[PO]?[0-9]{1,3}(,[0-9]{3})+>?$"),Regex("日間?連続チェックイン"),Regex("報酬を|の報酬"),
            Regex("友達|招待"),Regex("おすすめ"),Regex("^(プレイ|回す|受け取る|参加する)$"),Regex("ポイント")).count{r->t.any{r.containsMatchIn(it)}}>=3&&
            t.none{giftLabel.matches(it)}}
    fun checkinButton(lines:List<CheckinLine>):CheckinLine?{val a=only(strictCheckinTitles(lines))?:return null
        return only(below(lines,a,650).filter{n(it.text)=="チェックイン"}+receivesBeside(lines,a))}
    /** After today's check-in the button turns grey (明日チェックインして…) or becomes an optional ad offer. */
    fun checkinDone(lines:List<CheckinLine>):Boolean{val a=checkinTitle(lines)?:return false
        if(receiveBeside(lines,a)==null&&doneBeside(lines,a)!=null)return true
        // 11/25 16:20 感謝祭 layout after the check-in: the 受け取る became a grey ✓ with no text, and the day strip under the
        // title read 16日目 ✓ · 17日目 ✓ · 明日 where it had read 16日目 ✓ · 今日 before.
        val strip=below(lines,a,650).map{n(it.text)}
        if(receiveBeside(lines,a)==null&&strip.none{it=="チェックイン"}&&strip.contains("明日")&&!strip.contains("今日"))return true
        return below(lines,a,650).any{val t=n(it.text);t.startsWith("明日チェックインして")||Regex("^[0-9,]+ポイントを獲得").containsMatchIn(t)}}
    // 12/23: the last form covers the same card under a slightly different sentence (報酬/ポイント, 受け取/獲得/もらう).
    private fun claimTitles(lines:List<CheckinLine>)=lines.filter{val t=n(it.text);t.contains("今日の報酬を受け取る")||t.contains("今日の報酬を受け取ろう")||
        Regex("^(今日|本日|昨日)の?(予約)?(報酬|ポイント|特典)[をが](受け取|獲得し|もら)").containsMatchIn(t)&&!Regex("AD|広告|動画|友達").containsMatchIn(t)}
    fun claimTitle(lines:List<CheckinLine>)=claimTitles(lines).firstOrNull()
    /**
     * 「報酬 607」 inside the claim card. 11/15 07:32 a floating 「300ポイントを獲得 AD」 offer covered the card title and OCR
     * read the amount as 「報酬D607×」; this line still anchors the card. Ad offers never match.
     */
    private fun claimRewardText(t:String)=Regex("^報酬\\D{0,3}[0-9][0-9,]*\\D{0,2}$").matches(t)&&!Regex("AD|広告|ボーナス").containsMatchIn(t)
    fun claimReward(lines:List<CheckinLine>)=lines.firstOrNull{claimRewardText(n(it.text))}
    /** The claim card is on screen: its title, or its 報酬 line when the title is covered. */
    fun claimPresent(lines:List<CheckinLine>)=claimTitle(lines)!=null||claimReward(lines)!=null
    fun claimButton(lines:List<CheckinLine>):CheckinLine?{
        val titles=claimTitles(lines)
        if(titles.size>1)return null
        titles.singleOrNull()?.let{a->return only(below(lines,a,360).filter{n(it.text)=="獲得する"}+receivesBeside(lines,a))}
        val r=only(lines.filter{claimRewardText(n(it.text))})?:return null
        return only(below(lines,r,200).filter{n(it.text)=="獲得する"})
    }
    /**
     * 11/20 12:31: after 獲得する the claim card stayed and its button read 「獲得しました」; 20 s later Tuffy still called it
     * unconfirmed. The page reopened at 13:12 showed the same card (報酬 830 · 獲得しました). That button is the official
     * claimed state. It sits inside the card, so it is not a popup and is never tapped.
     */
    fun claimedButton(lines:List<CheckinLine>):CheckinLine?{
        claimTitle(lines)?.let{a->return below(lines,a,360).firstOrNull{n(it.text)=="獲得しました"}?:if(receiveBeside(lines,a)==null)doneBeside(lines,a) else null}
        val r=claimReward(lines)?:return null
        return below(lines,r,200).firstOrNull{n(it.text)=="獲得しました"}
    }
    /**
     * Review R3 (I4/I6): the claimed state is read only on a page with ONE claim card (one title, or with the title covered
     * one 報酬 line). Two cards make it unknown, so neither ALREADY_DONE nor a receipt is taken from that page.
     */
    fun claimClaimed(lines:List<CheckinLine>):Boolean{
        val titles=claimTitles(lines)
        if(titles.size>1||titles.isEmpty()&&lines.count{claimRewardText(n(it.text))}!=1)return false
        return claimedButton(lines)!=null&&claimButton(lines)==null
    }
    /**
     * Until 11/19 the claimed card turned into 翌日報酬が受け取れます / アンロック at once. On 11/20 the claimed card stayed
     * in that place, also after the page was reopened, and no アンロック card appeared anywhere: nothing to unlock today.
     */
    // Review R3: an inference from an absent card, recorded UNCONFIRMED (no longer ALREADY_DONE, no longer called official).
    const val UNLOCK_NOT_OFFERED="unlock_card_not_seen_claimed_card_kept"
    fun unlockNotOffered(lines:List<CheckinLine>)=claimClaimed(lines)&&unlockTitle(lines)==null&&!unlockDone(lines)
    /** 「報酬 608」 between the claim title and its button. */
    fun claimAmount(lines:List<CheckinLine>):String?{val b=claimButton(lines)?:return null
        val a=claimTitle(lines);val r=claimReward(lines)
        val rows=if(a!=null&&b.top<a.bottom)lines.filter{it.top>a.bottom&&it.top-a.bottom<120}.sortedBy{it.top}.take(1)
            else if(a!=null)lines.filter{it.top>a.bottom&&it.bottom<=b.top} else listOfNotNull(r)
        return rows.mapNotNull{Regex("([0-9][0-9,]*)\\D{0,2}$").find(n(it.text))?.groupValues?.get(1)?.replace(",","")}.singleOrNull()}
    /**
     * 「ボーナス報酬をGET！最大2,500」 card (seen 11/15): its 受け取る credits at once, shows 「N/10回 受け取り済み」 and turns into a
     * cooldown timer. The user asked for one press a day (11/15); 受け取る is allowed on this card only.
     */
    // 11/25 感謝祭 layout: the same card reads 「報酬を受け取ろう 2,400 · 0/10回 受け取り済み」. 「今日の報酬を受け取ろう」 is the claim card.
    private fun bonusTitleText(t:String)=t.contains("ボーナス報酬を")||t.startsWith("報酬を受け取ろう")
    private fun counter(lines:List<CheckinLine>,a:CheckinLine)=
        // 11/29 12:37 OCR read the counter as 「0/1o回受け取り済み」, 12/23 as 「0/10回愛け取り済み」.
        below(lines,a,330).firstNotNullOfOrNull{Regex("([0-9]+)/1[0oOＯ]回.け取り済み").find(n(it.text))?.groupValues?.get(1)?.toInt()}
    // Review R2: two bonus cards that both show a counter name no card, so neither their count nor their button is used.
    fun bonusTitle(lines:List<CheckinLine>):CheckinLine?{val all=lines.filter{bonusTitleText(n(it.text))}
        val counted=all.filter{counter(lines,it)!=null}
        return if(counted.isNotEmpty())only(counted) else only(all)}
    fun bonusCount(lines:List<CheckinLine>):Int?{val a=bonusTitle(lines)?:return null;return counter(lines,a)}
    fun bonusButton(lines:List<CheckinLine>,width:Int):CheckinLine?{val a=bonusTitle(lines)?:return null
        return only(lines.filter{n(it.text)=="受け取る"&&it.left>width*.5&&it.top>=a.top-60&&it.top<=a.bottom+80})}
    /** 11/25 16:08 感謝祭 layout: after the claim, 「報酬をアンロックして、明日 / 受け取ろう ・988」 with アンロック right of the title. */
    // 12/20 layout: 「翌日に報酬が受け取れる 911」 with 予約 right of the title; 予約 opens the 食堂にゃん亭 page (今すぐ予約).
    private fun unlockTitleText(t:String)=t.contains("翌日報酬が受け取れます")||t.contains("報酬をアンロックして")||t.contains("翌日に報酬が受け取れる")||
        Regex("^(翌日|明日)(に|の)?(報酬|ポイント|特典)[をが](受け取れ|もらえ|予約|アンロック)").containsMatchIn(t)&&!Regex("AD|広告|動画|友達|チェックイン").containsMatchIn(t)
    fun unlockTitle(lines:List<CheckinLine>)=lines.firstOrNull{unlockTitleText(n(it.text))}
    private fun unlockTitles(lines:List<CheckinLine>)=lines.filter{unlockTitleText(n(it.text))}
    private fun unlockBesides(lines:List<CheckinLine>,a:CheckinLine)=
        lines.filter{val t=n(it.text);(t=="アンロック"||t=="予約"||t=="予約する"||t=="アンロックする")&&it.left>=a.right-20&&it.top>=a.top-60&&it.top<=a.bottom+80}
    /** 12/21: the page 予約 opens. Its yellow 今すぐ予約 is the reservation itself; after it the button reads 予約済み. */
    fun reservePageButton(lines:List<CheckinLine>)=only(lines.filter{n(it.text)=="今すぐ予約"})
    fun reservePage(lines:List<CheckinLine>)=lines.any{val t=n(it.text);t=="今すぐ予約"||t=="予約済み"||t.contains("ポイントを予約")}
    /** 12/22: 受け取る on the claim card opens the same page; its 今すぐ受け取る is the claim itself (never pressed, 911 points expired). */
    fun collectButton(lines:List<CheckinLine>)=only(lines.filter{n(it.text)=="今すぐ受け取る"})
    /**
     * 12/22 layout: 受け取る beside 「今日の報酬を受け取る」 only opens the 食堂にゃん亭 page; the claim itself is that page's
     * 今すぐ受け取る. Such a card may be opened again as long as that second button was never pressed.
     */
    fun claimOpensPage(lines:List<CheckinLine>):Boolean{val a=only(claimTitles(lines))?:return false;return only(receivesBeside(lines,a))!=null}
    /** 12/24 10:03: opened from the claim card, the page offered 今すぐ予約 and no 今すぐ受け取る; opened again it was right. */
    fun claimPageNotReady(lines:List<CheckinLine>)=reservePage(lines)&&lines.none{n(it.text)=="今すぐ受け取る"}&&!collected(lines)
    const val COLLECT_NOT_PRESSED="collect_page_opened_not_pressed"
    const val COLLECT_NOT_SEEN="collect_page_result_not_seen"
    const val CLAIM_PAGE_OPENS=8
    /** Official words after that press. The button merely gone is no receipt. */
    fun collected(lines:List<CheckinLine>)=Regex("獲得しました|受け取りました|(?<!回)受け取り済み").containsMatchIn(reading(lines))
    /** 12/23: 「911ポイントの期限が切れました」 lies over the page and hides 今すぐ予約. */
    fun expiredNotice(lines:List<CheckinLine>)=reading(lines).contains("期限が切れ")
    fun reserveDone(lines:List<CheckinLine>)=lines.any{val t=n(it.text);t.contains("予約されました")||t=="予約済み"}
    /** The yellow アンロック tag sits under the title (within 200 px); the button is the one further down in the card. */
    fun unlockButton(lines:List<CheckinLine>):CheckinLine?{val a=only(unlockTitles(lines))?:return null
        return only(below(lines,a,560).filter{n(it.text)=="アンロック"&&it.top-a.bottom>200}+unlockBesides(lines,a))}
    /**
     * Old card: 「明日受け取りに来てください」. Seen 12/17: the unlocked card reads 「明日ログインすると獲得 988」. A button that was
     * merely not read is no proof: it called 12/12-12/17 done while nothing had been unlocked.
     */
    // 12/21 reserved card: 「明日ログインするとを受け取れます 911 · 受け取り期限まで…」 with a Go button (never tapped).
    fun unlockDone(lines:List<CheckinLine>)=lines.any{val t=n(it.text);t.contains("明日受け取りに来てください")||t.contains("明日ログインすると")}
    fun unlockPopup(lines:List<CheckinLine>)=lines.any{val t=n(it.text);t.contains("明日再度受け取りに来て")||t=="リマインドする"}
    /** What a frame after the reserved tap may record. Null: keep waiting. */
    data class AfterTap(val confirmed:Boolean,val reason:String)
    /**
     * Review R2 (attribution): only an official text of the same card counts as the receipt of the tap. A card that is
     * gone, or a button that is merely absent, has no owner (scrolled away, covered, re-laid out) and stays UNCONFIRMED.
     */
    // Review R3: [before] is the frame the reserved tap was decided on. A state that was already there is not this tap's receipt.
    fun claimAfterTap(before:List<CheckinLine>,lines:List<CheckinLine>):AfterTap?=when{
        claimClaimed(lines)&&!claimClaimed(before)->AfterTap(true,"official_claim_button_claimed_after_tap")
        !claimPresent(lines)&&(giftPage(lines)||unlockTitle(lines)!=null||checkinTitle(lines)!=null)->AfterTap(false,"claim_card_gone_no_official_receipt")
        else->null
    }
    private fun has(lines:List<CheckinLine>,text:String)=lines.any{n(it.text).contains(text)}
    /** Review R3: only the unlock's own words, new since [before]. A bare リマインドする (any reminder popup) is not enough. */
    fun unlockAfterTap(before:List<CheckinLine>,lines:List<CheckinLine>):AfterTap?=when{
        // 12/17 popup: 「特典をアンロックしました / 明日ログインして得られる最大報酬」.
        has(lines,"アンロックしました")&&!has(before,"アンロックしました")->AfterTap(true,"official_unlock_confirmed_reward_tomorrow")
        reserveDone(lines)&&!reserveDone(before)->AfterTap(true,"official_unlock_reserved_reward_tomorrow")
        has(lines,"明日ログインすると獲得")&&!has(before,"明日ログインすると獲得")->AfterTap(true,"official_unlock_card_done_after_tap")
        has(lines,"明日再度受け取りに来て")&&!has(before,"明日再度受け取りに来て")->AfterTap(true,"official_unlock_confirmed_reward_tomorrow")
        has(lines,"明日受け取りに来てください")&&!has(before,"明日受け取りに来てください")->AfterTap(true,"official_unlock_card_done_after_tap")
        unlockDone(lines)->AfterTap(false,"unlock_button_gone_no_official_receipt")
        else->null
    }
    const val CHECKIN_RECEIPT="official_checkin_receipt"
    const val CHECKIN_CARD_DONE="official_checkin_card_done_after_tap"
    /** Review R3: a page with no claim card is recorded open (UNCONFIRMED), never as done. */
    const val CLAIM_ABSENT="claim_card_not_seen_no_official_state"
    /** Every line that may be the 14-day card's title (full, or OCR-cut 「14日間連…」). */
    private fun checkinTitles(lines:List<CheckinLine>)=lines.filter{val t=n(it.text)
        (t.contains("連続チェックイン")||Regex("^[0-9]+日間連").containsMatchIn(t))&&!t.contains("失敗")}
    /**
     * Review R3 (I4): what a frame after the reserved check-in tap may record. The receipt popup must be new since [before];
     * the card's own done state must be new and read on a page with exactly one 14-day card. Null: keep waiting.
     */
    fun checkinAfterTap(before:List<CheckinLine>,lines:List<CheckinLine>):AfterTap?=when{
        checkinReceipt(lines)&&!checkinReceipt(before)->AfterTap(true,CHECKIN_RECEIPT)
        checkinTitles(lines).size==1&&checkinDone(lines)&&!checkinDone(before)->AfterTap(true,CHECKIN_CARD_DONE)
        else->null
    }
    /**
     * The check-in receipt popup: 「おめでとう…獲得しました」 as ONE popup title (it wraps over two lines). Review R3: an
     * おめでとう somewhere and a card's own 獲得しました somewhere else (the claimed claim card) are not a receipt.
     */
    fun checkinReceipt(lines:List<CheckinLine>):Boolean=lines.any{h->n(h.text).contains("おめでとう")&&
        reading(lines.filter{it.top>=h.top-10&&it.top<=h.bottom+120}).contains("獲得しました")}
    /** The amount printed under 獲得しました in the receipt popup; anything ambiguous stays unknown. */
    fun receiptAmount(lines:List<CheckinLine>):String?{
        // The title wraps (「…獲」/「得しました:」), so anchor on the last title fragment.
        val head=lines.lastOrNull{Regex("しました|おめでとう").containsMatchIn(n(it.text))}?:return null
        return lines.filter{it.top>head.top&&it.top-head.bottom<220}.mapNotNull{Regex("^[^0-9]{0,2}([0-9]{1,2},?[0-9]{3})$").find(n(it.text))?.groupValues?.get(1)?.replace(",","")}.firstOrNull()
    }
    /** Points balance in the red header card. */
    fun balance(lines:List<CheckinLine>,height:Int=1650):Long?{
        // 11/29 12:37 the page header read only 「P142,030 >」 at the top right, without あなたのポイント.
        val head=lines.firstOrNull{pointsHeader.containsMatchIn(n(it.text))}?:return lines.filter{it.top<height*.12}
            .filter{compactBalance.matches(n(it.text))}.map{n(it.text).filter{c->c.isDigit()}.toLong()}.singleOrNull()
        return lines.filter{it.top>head.top&&it.top-head.bottom<260}.mapNotNull{Regex("([0-9]{1,3}(?:,[0-9]{3})+)$").find(n(it.text))?.groupValues?.get(1)}
            .map{it.replace(",","").toLong()}.maxOrNull()
    }
    /**
     * Popup close button: a light ✕ inside a dark round button under the popup.
     * Strokes cross at the centre, the axes and a ring around it are dark. Returns the lowest such button.
     */
    fun closeButton(lum:(Int,Int)->Int,width:Int,height:Int,fromY:Int,toY:Int,avoid:List<CheckinLine> = emptyList()):Pair<Int,Int>?{
        val ring=(0 until 16).map{a->Pair(Math.round(28*Math.cos(a*Math.PI/8)).toInt(),Math.round(28*Math.sin(a*Math.PI/8)).toInt())}
        fun bright(x:Int,y:Int)=(-3..3).any{i->(-3..3).any{j->lum(x+i,y+j)>150}}
        val hits=mutableListOf<Pair<Int,Int>>()
        val y0=maxOf(fromY,40);val y1=minOf(toY,height-40)
        for(cx in width/2-8..width/2+8 step 2)for(y in y0 until y1){
            if(lum(cx,y)<150)continue
            if(listOf(-12 to 0,12 to 0,0 to -12,0 to 12).all{(dx,dy)->lum(cx+dx,y+dy)<110}&&ring.all{(dx,dy)->lum(cx+dx,y+dy)<110}&&
                listOf(-9 to -9,9 to -9,-9 to 9,9 to 9).all{(dx,dy)->bright(cx+dx,y+dy)})hits.add(cx to y)
        }
        // Group by vertical position; a real button is one compact cluster.
        val clusters=mutableListOf<MutableList<Pair<Int,Int>>>()
        for(h in hits.sortedBy{it.second}){val c=clusters.lastOrNull();if(c!=null&&h.second-c.last().second<=6)c.add(h) else clusters.add(mutableListOf(h))}
        return clusters.filter{it.size>=8&&it.maxOf{p->p.second}-it.minOf{p->p.second}<=24}
            .map{c->c.sumOf{it.first}/c.size to c.sumOf{it.second}/c.size}
            .filter{(x,y)->avoid.none{it.left-6<=x&&x<=it.right+6&&it.top-6<=y&&y<=it.bottom+6}}
            .maxByOrNull{it.second}
    }
}
