package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test
import java.util.zip.GZIPInputStream

class TikTokCheckinPolicyTest {
    private fun l(t:String,left:Int,top:Int,right:Int,bottom:Int)=CheckinLine(t,left,top,right,bottom)
    // Positions from the real 720x1650 gift page on 2026-11-10.
    private val title=l("14日間連続チェックインで",60,585,550,625)
    private val checkin=l("チェックイン",270,980,450,1020)
    private val claimTitle=l("今日の報酬を受け取る",60,1160,465,1205)
    private val reward=l("報酬 608",150,1255,325,1295)
    private val claim=l("獲得する",300,1360,420,1400)

    /** 11/13 07:31 feed popup OCR: the ✕ was not found and the ギフト tab stayed covered. */
    private val nov13Popup=listOf(l("4日間チェックインしました",255,256,623,289),l("14日連続でチェックインし",139,489,582,525),
        l("て獲得しよう",252,535,465,571),l("P 40,320",224,605,500,662),l("今日",163,858,194,875),
        l("チェックイン",272,1134,420,1160),l("TikTok Japan",39,1321,239,1356),l("ギフト",188,1518,244,1540),l("首貢",53,1521,91,1541))
    @Test fun feedStreakPopupMayBeDismissedWithBackButNotTheGiftPage(){
        assertTrue(TikTokCheckinPolicy.popup(nov13Popup))
        assertTrue(TikTokCheckinPolicy.backDismissible(nov13Popup))
        assertFalse(TikTokCheckinPolicy.backDismissible(nov13Popup+l("獲得ポイント",40,200,300,240)+l("ギフトをもらおう",40,300,300,340)))
        assertFalse(TikTokCheckinPolicy.backDismissible(listOf(l("おめでとう",200,400,500,440),l("OK",300,900,420,940))))
    }
    /** 12/23 10:01 last OCR: the year-end wording kept the ギフト tab covered for 90 s and blocked all four tasks. */
    @Test fun yearEndStreakPopupIsClosedButTheGiftPageCardIsNot(){
        val p=listOf(l("続チェックインでボポイント",139,512,577,548),l("年末年始特別企画! 14日連",138,466,585,502),l("6日間チェックインしました",303,236,626,264),
            l("を受け取ろう",253,558,465,594),l("@44,800",218,626,500,685),l("チェックイン",273,1161,448,1188),l("ギフ",188,1521,224,1540),l("首貢",53,1521,91,1541))
        assertTrue(TikTokCheckinPolicy.popup(p))
        assertTrue(TikTokCheckinPolicy.backDismissible(p))
        assertNull(TikTokCheckinPolicy.checkinButton(p))
        val card=listOf(l("14日間連続チェックインで獲",60,454,560,488),l("得",60,493,95,525),l("報酬を受け取ろう",60,1483,300,1515),l("受け取る",540,1494,640,1524))
        assertFalse(TikTokCheckinPolicy.popup(card))
    }
    /** 12/23 10:25 real screens: the receipt popup a few seconds later, and the ふたり駅伝 cover over the gift page. */
    @Test fun receiptPopupStaysAPopupAfterItsTitleChanges(){
        val later=listOf(l("7日間チェックインしました",311,235,610,265),l("明日チェックインしてを獲",60,490,590,525),l("得しよう",280,535,440,570),
            l("1,600",220,600,400,660),l("60ポイントを獲得 AD",210,1040,510,1075))
        assertTrue(TikTokCheckinPolicy.popup(later))
        val cover=listOf(l("あなたのポイント",67,480,242,505),l("1,696円分",68,520,300,565),l("換金",548,537,600,563),l("友達と楽しくふたり駅伝で遊",75,1095,647,1140),l("今すぐ遊ぶ",285,1450,436,1482))
        assertFalse(TikTokCheckinPolicy.giftPage(cover))
        assertTrue(TikTokCheckinPolicy.loaded(cover))
        assertNull(TikTokCheckinPolicy.giftTab(cover,1650))
    }
    /** 12/22 10:02 collect page (log text) and the 12/23 10:42 expired notice over the reserve page. */
    @Test fun collectPageAndExpiredNoticeDec23(){
        val page=listOf(l("食堂にゃん享",151,151,570,215),l("P911",340,896,450,930),l("ポイントを取得",489,1085,628,1110),l("ポイントを予約",91,1089,230,1112),l("今すぐ受け取る",200,1294,520,1340))
        assertEquals("今すぐ受け取る",TikTokCheckinPolicy.collectButton(page)?.text)
        assertTrue(TikTokCheckinPolicy.reservePage(page));assertFalse(TikTokCheckinPolicy.collected(page));assertFalse("bonus counter",TikTokCheckinPolicy.collected(listOf(l("0/10回 受け取り済み",100,900,400,930))));assertFalse(TikTokCheckinPolicy.popup(page))
        assertTrue(TikTokCheckinPolicy.collected(page.dropLast(1)+l("911ポイントを獲得しました",150,800,560,840)))
        val expired=listOf(l("911ポイントの期限が切れ",141,550,580,588),l("ました",305,596,415,632),l("12月22日に報酬を受け取らなかったた",135,663,585,690),l("OK",338,853,382,880),l("今すぐ予約",240,1290,480,1345))
        assertTrue(TikTokCheckinPolicy.expiredNotice(expired));assertTrue(TikTokCheckinPolicy.popup(expired))
        assertEquals("OK",TikTokCheckinPolicy.okButton(expired)?.text);assertFalse(TikTokCheckinPolicy.collected(expired))
        assertFalse(TikTokCheckinPolicy.popup(listOf(l("明日ログインするとを受け取れます",60,1154,500,1200),l("受け取り期限まで10:15:17",60,1328,400,1360))))
    }
    /** 12/24: the claim card opens a page; 10:03 the page showed 今すぐ予約, 17:20 the right 今すぐ受け取る. */
    @Test fun claimPageDec24(){
        val card=listOf(l("14日間連続チェックインで獲",66,484,460,512),l("今日の報酬を受け取る:",66,942,382,972),l("受け取る",522,952,626,980),l("P 227",66,986,157,1014),
            l("報酬を受け取ろう",66,1233,304,1262),l("受け取る",522,1243,626,1271),l("P 2,100",66,1278,180,1306),l("1/10回 受け取り済み",66,1334,266,1358))
        assertTrue(TikTokCheckinPolicy.claimOpensPage(card));assertEquals(952,TikTokCheckinPolicy.claimButton(card)?.top)
        assertFalse(TikTokCheckinPolicy.claimOpensPage(card.filter{it.top !in 940..990}))
        val wrong=listOf(l("食堂にゃん亭",151,151,570,215),l("報酬:",300,293,380,325),l("P 227",300,333,420,370),l("ポイントを取得",489,1086,628,1110),l("ポイントを予約",91,1089,230,1112),l("待つ",340,1090,380,1112),l("今すぐ予約",240,1294,480,1340))
        val right=wrong.dropLast(1)+l("今すぐ受け取る",194,1294,526,1340)
        assertTrue(TikTokCheckinPolicy.claimPageNotReady(wrong));assertNull(TikTokCheckinPolicy.collectButton(wrong));assertFalse(TikTokCheckinPolicy.popup(wrong))
        assertFalse(TikTokCheckinPolicy.claimPageNotReady(right));assertNotNull(TikTokCheckinPolicy.collectButton(right));assertFalse(TikTokCheckinPolicy.popup(right))
        assertFalse("the card itself is no such page",TikTokCheckinPolicy.claimPageNotReady(card))
    }
    /** 12/23 10:46 last OCR: the page was resumed scrolled down to the reserved card and the bonus card. */
    @Test fun resumedScrolledGiftPageDec23(){
        val f=listOf(l("O177,609 >",505,81,660,115),l("TikTokute",290,82,440,118),l("14日間連続チェックインで獲",60,324,560,358),l("得",60,363,95,395),
            l("明日ログインするとを受け取",60,1025,500,1058),l("Go",560,1039,600,1070),l("報酬を受け取ろう",60,1354,300,1386),l("受け取る",540,1363,640,1393),l("1,900",100,1398,170,1425),l("0/10回愛け取り済み",60,1456,300,1482))
        assertTrue(TikTokCheckinPolicy.loaded(f));assertFalse(TikTokCheckinPolicy.popup(f))
        assertEquals(177609L,TikTokCheckinPolicy.balance(f))
        assertEquals(0,TikTokCheckinPolicy.bonusCount(f));assertEquals("受け取る",TikTokCheckinPolicy.bonusButton(f,720)?.text)
        assertTrue(TikTokCheckinPolicy.unlockDone(f))
    }
    /** 11/13 20:49 manual run: same popup, OCR put a 、 inside the sentence. */
    @Test fun streakPopupWithCommaIsStillThePopup(){
        val comma=nov13Popup.map{if(it.text=="14日連続でチェックインし")l("14日連続でチェックインし、",124,488,582,525) else it}
        assertTrue(TikTokCheckinPolicy.popup(comma))
        assertTrue(TikTokCheckinPolicy.backDismissible(comma))
    }
    /** 21:42 manual run: no popup capture at all; OCR had handed the two halves back in block order. */
    @Test fun streakPopupIsReadInReadingOrder(){
        val shuffled=nov13Popup.reversed()
        assertTrue(TikTokCheckinPolicy.popup(shuffled))
        assertTrue(TikTokCheckinPolicy.backDismissible(shuffled))
    }
    /** 11/15 07:32 last OCR: the claim title was covered by 「300ポイントを獲得 AD」; amount read as 「報酬D607×」. */
    private val nov15=listOf(l("明日チェックインしてを獲",127,502,600,540),l("300ポイントを獲得 AD",205,1072,520,1110),
        l("報酬D607×",153,1241,330,1280),l("獲得する",284,1351,436,1390))
    @Test fun claimCardIsFoundByItsRewardLineWhenTheTitleIsCovered(){
        assertEquals("獲得する",TikTokCheckinPolicy.claimButton(nov15)?.text)
        assertTrue(TikTokCheckinPolicy.claimPresent(nov15))
        assertEquals("607",TikTokCheckinPolicy.claimAmount(nov15))
        // The ad offer is never the anchor, and a lone 獲得する far from any 報酬 line is not the claim button.
        assertNull(TikTokCheckinPolicy.claimButton(listOf(l("300ポイントを獲得 AD",205,1072,520,1110),l("獲得する",284,1180,436,1220))))
        assertNull(TikTokCheckinPolicy.claimButton(listOf(l("報酬 607",153,600,330,640),l("獲得する",284,1351,436,1390))))
        assertFalse(TikTokCheckinPolicy.claimPresent(listOf(l("明日チェックインしてを獲",127,502,600,540))))
    }
    /** 11/20 12:31 and 13:12 (page reopened), 720x1650: the claimed card stays; no アンロック card anywhere. */
    private val nov20=listOf(l("今すぐ広告を見てポイントを",160,210,550,245),l("GET 90",160,250,290,285),
        l("今日の報酬を受け取る",60,425,465,475),l("報酬 830",155,520,325,560),l("獲得しました",270,630,450,670),
        l("ボーナス報酬を",60,810,345,855),l("受け取る",500,830,620,875))
    @Test fun nov20ClaimedButtonIsTheOfficialClaimedState(){
        assertTrue(TikTokCheckinPolicy.claimClaimed(nov20))
        assertNull(TikTokCheckinPolicy.claimButton(nov20))
        assertFalse("the card is not a popup",TikTokCheckinPolicy.popup(nov20))
        assertTrue(TikTokCheckinPolicy.unlockNotOffered(nov20))
        // Before the tap: 獲得する, not claimed. A lone 獲得しました with no card is not proof either.
        assertFalse(TikTokCheckinPolicy.claimClaimed(listOf(claimTitle,reward,claim)))
        assertFalse(TikTokCheckinPolicy.claimClaimed(listOf(l("獲得しました",270,630,450,670))))
        // The real receipt popup is still a popup.
        assertTrue(TikTokCheckinPolicy.popup(nov20+l("おめでとう",250,300,470,340)))
    }
    @Test fun nov20UnlockStillPreferredWhenItsCardIsThere(){
        val unlock=listOf(l("翌日報酬が受け取れます",60,1000,470,1040),l("アンロック",280,1300,440,1340))
        assertFalse(TikTokCheckinPolicy.unlockNotOffered(nov20+unlock))
        assertFalse(TikTokCheckinPolicy.unlockNotOffered(nov20+l("明日受け取りに来てください",60,1000,560,1040)))
        assertFalse("claim not yet made",TikTokCheckinPolicy.unlockNotOffered(listOf(claimTitle,reward,claim)))
    }
    @Test fun claimWithTitleStillWorks(){
        assertEquals(claim,TikTokCheckinPolicy.claimButton(listOf(title,checkin,claimTitle,reward,claim)))
        assertEquals("608",TikTokCheckinPolicy.claimAmount(listOf(claimTitle,reward,claim)))
    }
    /** 11/15 14:56 gift page, 720x1650. */
    private val bonus0=listOf(l("ボーナス報酬を",60,420,345,465),l("GET！最大2,500",60,470,420,515),l("受け取る",500,440,620,485),
        l("ボーナス報酬があり、1日最大10回まで受け取れます。",60,540,650,605),l("0/10回 受け取り済み",60,635,305,665))
    @Test fun bonusRewardIsPressedOnlyWhileTodaysCountIsZero(){
        assertEquals(0,TikTokCheckinPolicy.bonusCount(bonus0))
        assertEquals("受け取る",TikTokCheckinPolicy.bonusButton(bonus0,720)?.text)
        val after=bonus0.map{if(it.text.startsWith("0/10"))l("1/10回 受け取り済み",60,635,305,665) else if(it.text=="受け取る")l("00:00",515,440,605,485) else it}
        assertEquals(1,TikTokCheckinPolicy.bonusCount(after))
        assertNull(TikTokCheckinPolicy.bonusButton(after,720))
    }
    @Test fun bonusButtonIsNeverAnotherCardsReceive(){
        // A 受け取る on the left half, or far below the bonus title, belongs to something else.
        assertNull(TikTokCheckinPolicy.bonusButton(listOf(l("ボーナス報酬を",60,420,345,465),l("受け取る",60,440,200,485)),720))
        assertNull(TikTokCheckinPolicy.bonusButton(listOf(l("ボーナス報酬を",60,420,345,465),l("受け取る",500,900,620,945)),720))
        assertNull(TikTokCheckinPolicy.bonusButton(listOf(l("受け取る",500,440,620,485)),720))
        assertEquals(listOf("checkin","claim","unlock","bonus_reward"),TikTokCheckinPolicy.TASKS)
    }
    @Test fun checkinButtonIsTheExactButtonUnderTheStreakCard(){
        assertEquals(checkin,TikTokCheckinPolicy.checkinButton(listOf(title,checkin,claimTitle,claim)))
        assertFalse(TikTokCheckinPolicy.checkinDone(listOf(title,checkin)))
        assertNull(TikTokCheckinPolicy.checkinButton(listOf(checkin)))
    }
    @Test fun checkinDoneForGreyButtonAndForTheOptionalAdOffer(){
        assertTrue(TikTokCheckinPolicy.checkinDone(listOf(title,l("明日チェックインしてP2,880を獲得",100,975,620,1015))))
        val ad=l("300ポイントを獲得 AD",200,980,520,1020)
        assertTrue(TikTokCheckinPolicy.checkinDone(listOf(title,ad)))
        assertFalse(TikTokCheckinPolicy.safeTarget(ad))
    }
    @Test fun claimNeedsItsOwnCardAndReadsTheAmount(){
        val lines=listOf(title,claimTitle,reward,claim)
        assertEquals(claim,TikTokCheckinPolicy.claimButton(lines))
        assertEquals("608",TikTokCheckinPolicy.claimAmount(lines))
        assertNull(TikTokCheckinPolicy.claimButton(listOf(claim)))
    }
    @Test fun unlockTapsTheButtonNotTheYellowTag(){
        val t=l("翌日報酬が受け取れます",60,840,505,885)
        val tag=l("アンロック",105,935,220,975)
        val button=l("アンロック",285,1200,435,1245)
        assertEquals(button,TikTokCheckinPolicy.unlockButton(listOf(t,tag,button)))
        assertNull(TikTokCheckinPolicy.unlockButton(listOf(t,tag)))
        assertTrue(TikTokCheckinPolicy.unlockDone(listOf(l("明日受け取りに来てください",160,820,550,860))))
        assertFalse(TikTokCheckinPolicy.unlockDone(listOf(l("報酬が明日再度受け取りに来てください!",90,415,630,500))))
        assertTrue(TikTokCheckinPolicy.unlockPopup(listOf(l("リマインドする",255,940,465,985))))
    }
    @Test fun receiptAndBalanceAmounts(){
        val r=listOf(l("おめでとうございます!獲",140,500,585,545),l("得しました:",250,545,450,590),l("P 1,440",235,610,485,675),l("1日目",155,730,205,755),l("1,440",160,815,205,835))
        assertTrue(TikTokCheckinPolicy.checkinReceipt(r))
        assertEquals("1440",TikTokCheckinPolicy.receiptAmount(r))
        val head=listOf(l("獲得ポイント",55,488,225,520),l("1,304円分=",60,540,345,600),l("P130,478",55,605,240,645),l("交換",530,550,600,585))
        assertEquals(130478L,TikTokCheckinPolicy.balance(head))
        assertTrue(TikTokCheckinPolicy.giftPage(head+l("クーポンと交換",55,700,255,730)))
    }
    /** 11/25 12:38 OCR of the 感謝祭 layout (the gift page was loaded but read as not loaded for 90 s). */
    @Test fun thanksgivingLayoutIsTheGiftPage(){
        val f=listOf(l("12:38",36,18,100,37),l("あなたのポイント1",68,480,273,503),l("1,337円分",72,517,295,567),l("=133,723",73,586,256,617),
            l("換金可能",67,689,154,711),l("感謝祭限定!お見逃しなく!",67,815,436,844),l("貯金箱を割ると最大",67,853,336,882),l("換金",530,537,600,570),l("プレイ",540,821,620,850),l("回す",560,1244,620,1270))
        assertTrue(TikTokCheckinPolicy.giftPage(f))
        assertTrue(TikTokCheckinPolicy.loaded(f))
        assertEquals(133723L,TikTokCheckinPolicy.balance(f))
        assertFalse(TikTokCheckinPolicy.popup(f))
        assertFalse(TikTokCheckinPolicy.giftPage(listOf(l("あなたのポイント",68,480,273,503))))   // header alone is not enough
    }
    /** 11/25 15:48 感謝祭 layout, 720x1650 (manual screenshots): each daily card's 受け取る sits right of its title. */
    private val nov25Cards=listOf(l("本日のおすすめ",32,632,295,672),
        l("14日間連続チェックインで獲",66,745,460,780),l("得",66,785,100,815),l("受け取る",522,752,625,790),l("40,320",100,825,206,860),
        l("11月23日~12月6日:日数の連続記録が途切れると、1日目",66,882,640,910),l("今日",245,978,280,998),l("2,880",236,1065,288,1085),
        l("今日の報酬を受け取ろう",66,1203,395,1238),l("984",100,1245,160,1280),l("受け取る",522,1210,625,1248),
        l("報酬を受け取ろう",66,1390,305,1425),l("2,400",100,1432,188,1468),l("受け取る",522,1398,625,1435),l("0/10回 受け取り済み",66,1490,270,1518))
    @Test fun thanksgivingDailyCardsUseTheirOwnReceiveButton(){
        val f=nov25Cards
        assertEquals(752,TikTokCheckinPolicy.checkinButton(f)?.top)
        assertFalse(TikTokCheckinPolicy.checkinDone(f))
        assertEquals(1210,TikTokCheckinPolicy.claimButton(f)?.top)
        assertTrue(TikTokCheckinPolicy.claimPresent(f))
        assertFalse(TikTokCheckinPolicy.claimClaimed(f))
        assertEquals("984",TikTokCheckinPolicy.claimAmount(f))
        assertEquals("報酬を受け取ろう",TikTokCheckinPolicy.bonusTitle(f)?.text)
        assertEquals(0,TikTokCheckinPolicy.bonusCount(f))
        assertEquals(1398,TikTokCheckinPolicy.bonusButton(f,720)?.top)
        assertFalse("the cards are not a popup",TikTokCheckinPolicy.popup(f))
        // A card's 受け取る is the only receive these finders hand out; the general rule still refuses a lone 受け取る.
        assertTrue(TikTokCheckinPolicy.cardReceive(TikTokCheckinPolicy.checkinButton(f)!!))
        assertFalse(TikTokCheckinPolicy.safeTarget(l("受け取る",522,752,625,790)))
        assertNull(TikTokCheckinPolicy.checkinButton(listOf(l("14日間連続チェックインで獲",66,745,460,780),l("受け取る",522,1210,625,1248))))
        assertNull(TikTokCheckinPolicy.claimButton(listOf(l("今日の報酬を受け取ろう",66,1203,395,1238),l("受け取る",60,1210,200,1248))))
    }
    @Test fun thanksgivingCardsDoneStates(){
        val checked=nov25Cards.map{if(it.text=="受け取る"&&it.top==752)l("受け取り済み",500,752,650,790) else it}
        assertTrue(TikTokCheckinPolicy.checkinDone(checked))
        assertNull(TikTokCheckinPolicy.checkinButton(checked))
        val claimed=nov25Cards.map{if(it.text=="受け取る"&&it.top==1210)l("受け取り済み",500,1210,650,1248) else it}
        assertTrue(TikTokCheckinPolicy.claimClaimed(claimed))
        assertNull(TikTokCheckinPolicy.claimButton(claimed))
        assertTrue(TikTokCheckinPolicy.unlockNotOffered(claimed))
        val bonus1=nov25Cards.map{if(it.text.startsWith("0/10"))l("1/10回 受け取り済み",66,1490,270,1518) else it}
        assertEquals(1,TikTokCheckinPolicy.bonusCount(bonus1))
    }
    /** 11/25 16:20 the same cards after the check-in and the claim (manual screenshot). */
    private val nov25After=listOf(l("本日のおすすめ",32,605,295,645),
        l("14日間連続チェックインで獲",66,718,460,752),l("得",66,757,100,787),l("40,320",100,798,206,832),
        l("11月23日~12月6日:日数の連続記録が途切れると、1日目",66,855,640,885),l("16日目",102,952,156,970),l("1,440",106,1038,153,1058),
        l("17日目",235,952,288,970),l("2,880",236,1038,288,1058),l("明日",375,952,408,970),l("1,440",369,1038,415,1058),l("28日目",562,953,620,972),
        l("報酬をアンロックして、明日",66,1175,450,1210),l("受け取ろう",66,1213,215,1245),l("988",100,1258,160,1290),l("アンロック",515,1185,632,1218),
        l("報酬を受け取ろう",66,1400,305,1435),l("2,400",100,1445,188,1478),l("11:03",565,1412,618,1440),l("1/10回 受け取り済み",66,1500,270,1530))
    @Test fun thanksgivingCheckinDoneIsTheTomorrowCellWithNoReceive(){
        assertTrue(TikTokCheckinPolicy.checkinDone(nov25After))
        assertNull(TikTokCheckinPolicy.checkinButton(nov25After))
        assertFalse("before: 今日 cell and 受け取る",TikTokCheckinPolicy.checkinDone(nov25Cards))
        // 明日 in the strip while 受け取る is still beside the title is not done.
        assertFalse(TikTokCheckinPolicy.checkinDone(nov25After+l("受け取る",522,725,625,760)))
        assertFalse(TikTokCheckinPolicy.checkinDone(nov25After+l("今日",245,952,280,970)))
        assertFalse(TikTokCheckinPolicy.popup(nov25After))
    }
    @Test fun onlyThePaleButtonGreyIsDarkenedForReading(){
        assertTrue(CheckinOcr.paleGrey(0xFFF8F8F8.toInt()))
        for(c in listOf(0xFFFFFFFF,0xFFFDFDFD,0xFFFEEDA0,0xFFFFF1E0,0xFFE8E8E8,0xFFEC1B4B))assertFalse(CheckinOcr.paleGrey(c.toInt()))
    }
    @Test fun thanksgivingUnlockCardIsTappedBesideItsTitle(){
        assertEquals(1185,TikTokCheckinPolicy.unlockButton(nov25After)?.top)
        assertFalse(TikTokCheckinPolicy.unlockDone(nov25After))
        assertNull("the claim card is gone",TikTokCheckinPolicy.claimButton(nov25After))
        assertFalse(TikTokCheckinPolicy.claimPresent(nov25After))
        val unlocked=nov25After.filter{it.text!="アンロック"}
        assertFalse("12/12-12/17: the white-on-grey アンロック was not read, nothing had been unlocked",TikTokCheckinPolicy.unlockDone(unlocked))
        assertTrue(TikTokCheckinPolicy.unlockDone(listOf(l("明日ログインすると獲得",66,1275,397,1312),l("988",100,1320,160,1352),l("見る",548,1285,600,1320))))
        assertNull(TikTokCheckinPolicy.unlockButton(unlocked))
        // Title cut off with no amount in view is not proof.
        assertFalse(TikTokCheckinPolicy.unlockDone(listOf(l("報酬をアンロックして、明日",66,1175,450,1210))))
        assertEquals(1,TikTokCheckinPolicy.bonusCount(nov25After))
        assertNull(TikTokCheckinPolicy.bonusButton(nov25After,720))
    }
    @Test fun neverTargetsCampaignReminderInviteOrExchange(){
        for(t in listOf("リマインドする","参加する","始める","招待する","交換","換金","今すぐ回す","300ポイントを獲得 AD","スタート","受け取る"))
            assertFalse(t,TikTokCheckinPolicy.safeTarget(l(t,0,0,10,10)))
        for(t in listOf("チェックイン","獲得する","アンロック","OK","ギフト"))assertTrue(t,TikTokCheckinPolicy.safeTarget(l(t,0,0,10,10)))
    }
    @Test fun giftTabOnlyInBottomNavigation(){
        assertNotNull(TikTokCheckinPolicy.giftTab(listOf(l("ギフト",185,1515,245,1540)),1650))
        assertNull(TikTokCheckinPolicy.giftTab(listOf(l("ギフト",185,600,245,640)),1650))
        // Real OCR of the dimmed feed under the campaign popup, 2026-11-10 08:32.
        val dim=listOf(l("首頁",40,1515,100,1540),l("参加する",290,900,430,940),l("ギラト",185,1515,245,1540),l("攻件箱",470,1515,540,1540))
        assertTrue(TikTokCheckinPolicy.loaded(dim))
        assertNotNull(TikTokCheckinPolicy.giftTab(dim,1650))
        assertFalse(TikTokCheckinPolicy.loaded(listOf(l("参加する",290,900,430,940))))
    }

    private fun close(name:String,from:Int=300,avoid:List<CheckinLine> = emptyList()):Pair<Int,Int>?{
        // Luminance of columns 300..419 from the real 720x1650 screenshots (the detector only reads 321..399).
        val raw=GZIPInputStream(javaClass.classLoader!!.getResourceAsStream("tiktok/$name.lum.gz")).readBytes()
        val w=(raw[0].toInt() and 255 shl 8) or (raw[1].toInt() and 255);val h=(raw[2].toInt() and 255 shl 8) or (raw[3].toInt() and 255)
        val lum={x:Int,y:Int->if(x<300||x>=420||y<0||y>=h)0 else raw[4+y*120+(x-300)].toInt() and 255}
        return TikTokCheckinPolicy.closeButton(lum,w,h,from,h-120,avoid)
    }
    private fun near(p:Pair<Int,Int>?,x:Int,y:Int)=p!=null&&kotlin.math.abs(p.first-x)<=8&&kotlin.math.abs(p.second-y)<=10
    @Test fun closeButtonFoundUnderRealPopups(){
        assertTrue(close("d2f").toString(),near(close("d2f"),360,1269))   // check-in receipt with ad offer
        assertTrue(close("d2j").toString(),near(close("d2j"),360,1092))   // unlock reminder popup
        assertTrue(close("d3a").toString(),near(close("d3a"),360,1109))   // feed campaign popup
        assertTrue(close("tk24").toString(),near(close("tk24"),360,1309)) // day-1 receipt: lowest is the round close
    }
    @Test fun cardAfterTapProvesCheckinWhenReceiptWasMissed(){
        // Real 11/12 11:41 card after the 07:30 tap whose receipt popup was not recognised.
        val card=listOf(l("14日間連続チェックインで",60,840,560,890),l("P40,320を獲得",60,895,330,935),
            l("明日",380,1095,440,1125),l("1,440",370,1160,450,1190),l("明日チェックインしてP1,440を獲得",110,1270,610,1310))
        assertTrue(TikTokCheckinPolicy.checkinDone(card))
        assertNull(TikTokCheckinPolicy.checkinButton(card))
    }
    @Test fun feedCheckinPopupIsClosedNotTapped(){
        // Real OCR of the feed at the 11/11 07:30 run (gift page never loaded behind it).
        val lines=listOf(l("首頁",40,1515,100,1540),l("14日連続でチェックインし",120,480,600,530),l("て獲得しよう",200,540,520,590),
            l("今日",380,700,440,730),l("2,880",380,740,450,770),l("チェックイン",260,1125,460,1170),l("ギフト",185,1515,245,1540))
        assertTrue(TikTokCheckinPolicy.popup(lines))
        assertNull("feed popup is not the gift page check-in card",TikTokCheckinPolicy.checkinButton(lines))
        assertTrue(close("feedcheckin").toString(),near(close("feedcheckin"),360,1332))
    }
    @Test fun noCloseButtonOnPlainPagesOrVideo(){
        assertNull(close("d2e"));assertNull(close("d2b"))
    }
    @Test fun closeButtonInsideForbiddenTextIsRejected(){
        assertNull(close("d2j",1000,listOf(l("x",330,1060,390,1125))))
    }
    // 11/29 12:37, the exact last OCR of the gift page after a credited check-in (balance 134,830 -> 142,030).
    private val nov29=listOf(l("TikTokute",327,81,438,120),l("P142,030 >",507,85,660,120),l("本日のおすすめ",33,196,293,232),
        l("21日間チエックインしました",303,277,613,299),l("14日間連チェ",57,306,317,341),l("得",67,346,95,375),l("O40@",79,387,230,424),
        l("明日チェックインしてを獲",127,502,598,544),l("得しよう",287,550,428,586),l("P1,440",252,617,478,677),
        l("22日目",151,735,205,751),l("23日目",272,735,326,751),l("1,440",157,817,201,833),
        l("76ポイントを獲得",214,1071,470,1100),l("報酬を受け取ろう",56,1190,310,1226),l("受け取る",507,1201,632,1235),
        l("P2,400",68,1240,188,1271),l("0/1o回受け取り済み",67,1297,270,1319),
        l("動画を見ると獲得最大",67,1438,374,1467),l("動画を見る",515,1451,631,1480),l("P200",69,1481,157,1509))
    @Test fun nov29CutTitleStillReadsTheDoneCard(){
        assertEquals("14日間連チェ",TikTokCheckinPolicy.checkinTitle(nov29)?.text)
        assertTrue(TikTokCheckinPolicy.checkinDone(nov29))
        assertNull(TikTokCheckinPolicy.checkinButton(nov29))
    }
    @Test fun nov29BonusCounterWithOcrLetterO(){
        assertEquals(0,TikTokCheckinPolicy.bonusCount(nov29))
        assertEquals("受け取る",TikTokCheckinPolicy.bonusButton(nov29,720)?.text)
        // The video offer is never a bonus target.
        assertNotEquals("動画を見る",TikTokCheckinPolicy.bonusButton(nov29,720)?.text)
    }
    @Test fun nov29BalanceFromTheCompactHeader(){
        assertEquals(142030L,TikTokCheckinPolicy.balance(nov29,1650))
        assertNull(TikTokCheckinPolicy.balance(listOf(l("P142,030 >",507,900,660,930)),1650))
    }
    // 11/29 14:00: gift page resumed scrolled down; only the compact balance and campaign cards were in view.
    @Test fun scrolledGiftPageCountsAsLoaded(){
        val scrolled=listOf(l("TikTokute",283,85,438,120),l("P142,031 >",490,80,688,120),l("感謝祭に参加 ルーレットを回",66,565,465,600),l("回す",548,575,600,605))
        assertTrue(TikTokCheckinPolicy.loaded(scrolled))
        assertFalse(TikTokCheckinPolicy.loaded(listOf(l("P142,031 >",490,900,688,940))))
    }
    // Review I6/S5 (synthetic): a cut 「N日間連…」 title may read the done card but never names a button to press.
    @Test fun cutCheckinTitleNeverYieldsAPressTarget(){
        val cut=listOf(l("14日間連チェ",57,306,317,341),l("受け取る",522,300,625,340),l("チェックイン",270,700,450,740))
        assertNull(TikTokCheckinPolicy.checkinButton(cut))
        assertFalse(TikTokCheckinPolicy.checkinDone(cut))
        val other=listOf(l("3日間連続で動画を見よう",57,306,400,341),l("受け取る",522,300,625,340))
        assertNull(TikTokCheckinPolicy.checkinButton(other))
        // The full title still finds its own button as before.
        val full=listOf(l("14日間連続チェックインで獲",66,745,460,780),l("受け取る",522,752,625,790))
        assertEquals("受け取る",TikTokCheckinPolicy.checkinButton(full)?.text)
    }
    // Review G1 (synthetic): the miss digest masks long digit runs and stays one bounded line.
    @Test fun missDigestIsMaskedAndBounded(){
        val d=TikTokCheckinPolicy.missDigest(listOf(l("ID 12345678",10,300,200,330),l("P142,030 >",500,80,660,120))+
            (1..200).map{l("カード$it",10,400+it,200,420+it)})
        assertFalse(d.contains("12345678"));assertTrue(d.contains("#"));assertTrue(d.length<=900);assertFalse(d.contains("\n"))
        assertTrue(d.startsWith("80:P142,030 >"))
    }
    @Test fun streakPopupIsNotACheckinTitle(){
        assertNull(TikTokCheckinPolicy.checkinTitle(listOf(l("14日連続でチェックインして獲得しよう",60,600,660,640))))
    }
    // 12/21 real screens: 「翌日に報酬が受け取れる」 card with 予約, the 食堂にゃん亭 page, and the reserved card.
    @Test fun reserveLayoutDec21(){
        val title=l("翌日に報酬が受け取れる",66,1228,395,1262);val yoyaku=l("予約",548,1235,600,1270)
        val card=listOf(title,l("911",100,1275,150,1305),yoyaku,l("今すぐ予約して明日受け取る",148,1360,430,1392))
        assertEquals(yoyaku,TikTokCheckinPolicy.unlockButton(card))
        assertFalse(TikTokCheckinPolicy.unlockDone(card))
        val page=listOf(l("食堂にゃん亭",150,150,570,215),l("ポイントを予約",90,1085,230,1110),l("待つ",340,1085,380,1110),l("今すぐ予約",240,1290,480,1345))
        assertTrue(TikTokCheckinPolicy.reservePage(page))
        assertEquals(240,TikTokCheckinPolicy.reservePageButton(page)?.left)
        assertNull(TikTokCheckinPolicy.unlockAfterTap(card,page))
        val after=listOf(l("ポイントが予約されました。明",165,795,555,825),l("日戻ってきて受け取ろう!",195,830,515,860),l("予約済み",265,1290,455,1345))
        assertEquals(true,TikTokCheckinPolicy.unlockAfterTap(page,after)?.confirmed)
        assertNull(TikTokCheckinPolicy.reservePageButton(after))
        val reserved=listOf(l("明日ログインするとを受け取れ",66,1228,455,1262),l("ます",66,1268,120,1300),l("911",100,1310,150,1340),l("Go",555,1235,590,1270),l("受け取り期限まで10:43:29",148,1398,415,1430))
        assertTrue(TikTokCheckinPolicy.unlockDone(reserved))
        assertNull(TikTokCheckinPolicy.unlockButton(reserved))
        assertFalse(TikTokCheckinPolicy.popup(after))
    }
}
