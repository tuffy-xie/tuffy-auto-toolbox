package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** Labels as seen on the phone, Nov 8 19:14–19:22. */
class MedalVideoPolicyTest {
    @Test fun readsTheHomeChipAndThePage(){
        assertEquals(13,MedalVideoPolicy.counter(listOf("ANA Pocket プラン","13/50","Pro")))
        assertEquals(14,MedalVideoPolicy.counter(listOf("１４ / ５０")))
        assertNull(MedalVideoPolicy.counter(listOf("50点貯めてバッジを獲得","11/15まで有効：7,166pt")))
        assertTrue(MedalVideoPolicy.badgePage(listOf("マンスリーバッジ","今月のバッジ")))
    }
    @Test fun readsTheChipWhenItsTextIsSplit(){
        assertEquals(15,MedalVideoPolicy.counter(listOf("ANA Pocket 抽選会","15","/50","ヘルスケア情報")))
        assertNull(MedalVideoPolicy.counter(listOf("/50","ヘルスケア情報")))
        assertNull(MedalVideoPolicy.counter(listOf("ANA Pocket","/50")))
        assertTrue(MedalVideoPolicy.chipLabel("/50"))
        assertTrue(MedalVideoPolicy.chipLabel("15/50"))
        assertFalse(MedalVideoPolicy.chipLabel("15"))
    }
    @Test fun findsTheButtonButNotTheSentenceAboveIt(){
        assertTrue(MedalVideoPolicy.offerButton("動画を見て 1点"))
        assertTrue(MedalVideoPolicy.offerButton("動画を見て１点"))
        assertFalse(MedalVideoPolicy.offerButton("動画を見て、昨日の1点を獲得しましょう。"))
        assertTrue(MedalVideoPolicy.claimed(listOf("動画視聴で、昨日の●1点を獲得しました！")))
        assertTrue(MedalVideoPolicy.claimed(listOf("直近の点数","動画視聴で、昨日の","1点を獲得しました！")))
        assertFalse(MedalVideoPolicy.claimed(listOf("動画を見て、昨日の1点を獲得しましょう。")))
    }
    @Test fun findsTheButtonWhenItsTextIsSplit(){
        assertTrue(MedalVideoPolicy.offerParts("動画を見て","1点"))
        assertTrue(MedalVideoPolicy.offerParts("動画を見て","１点"))
        assertFalse(MedalVideoPolicy.offerParts("動画を見て、昨日の1点を獲得しましょう。","動画を見て"))
        assertFalse(MedalVideoPolicy.offerParts("動画を見て","2点"))
    }
    @Test fun waitsOutTheRewardCountdownAndKeepsWatching(){
        assertTrue(MedalVideoPolicy.rewardPending(listOf("Ad 2 of 3 • Reward in 5")))
        assertFalse(MedalVideoPolicy.rewardPending(listOf("Ad 1 of 3","Pre-register")))
        assertTrue(MedalVideoPolicy.resumeLabel("Resume video"))
        assertFalse(MedalVideoPolicy.resumeLabel("Close video"))
    }
    @Test fun onceADayAndNeverReplayedAfterTheTap(){
        assertTrue(MedalVideoPolicy.mayStart(null))
        assertTrue(MedalVideoPolicy.mayStart("FAILED_BEFORE_TAP"))
        assertTrue(MedalVideoPolicy.mayStart("NOT_OFFERED"))
        for(s in listOf("DISPATCHED","UNCONFIRMED","CONFIRMED","ALREADY_CLAIMED","FAILED"))assertFalse(s,MedalVideoPolicy.mayStart(s))
    }
    /** #23: the evening pass looks once more only when no point was taken yet, once a day, never on a full badge. */
    @Test fun eveningPassLooksOnceMoreOnlyWhenNothingWasTaken(){
        assertTrue(MedalVideoPolicy.extraCheck("NOT_OFFERED",MedalVideoPolicy.NOT_OFFERED_TODAY,false))
        assertTrue(MedalVideoPolicy.extraCheck("FAILED_BEFORE_TAP","home_badge_chip_not_found",false))
        assertTrue(MedalVideoPolicy.extraCheck(null,"",false))
        assertTrue(MedalVideoPolicy.extraCheck("","",false))                                   // a row holding only the mark
        assertFalse(MedalVideoPolicy.extraCheck("NOT_OFFERED",MedalVideoPolicy.NOT_OFFERED_TODAY,true))  // already looked
        assertFalse(MedalVideoPolicy.extraCheck("NOT_OFFERED","badge_already_50",false))
        for(s in listOf("DISPATCHED","UNCONFIRMED","CONFIRMED","ALREADY_CLAIMED"))assertFalse(s,MedalVideoPolicy.extraCheck(s,"",false))
    }
    @Test fun rewardNeedsTheChipToMoveByOneOrTheClaimedText(){
        assertTrue(MedalVideoPolicy.confirmed(13,14,false))
        assertTrue(MedalVideoPolicy.confirmed(13,null,true))
        assertFalse(MedalVideoPolicy.confirmed(13,13,false))
        assertFalse(MedalVideoPolicy.confirmed(13,15,false))
        assertFalse(MedalVideoPolicy.confirmed(null,14,false))
    }
    @Test fun reportNamesTheMedal(){
        val a=DigestAna(true,24,24,true,"签到已领",0,"","已领取",officialLimit=true)
        assertEquals("✅ ANA：挑战 24/24 · 每日广告已完成 · 签到已领 · 奖章已领取",DigestPolicy.anaLine(a))
        assertEquals("未领取",MedalVideoPolicy.label("NOT_OFFERED","video_button_not_found"))
        assertEquals("本月已满",MedalVideoPolicy.label("NOT_OFFERED","badge_already_50"))
        assertNull(MedalVideoPolicy.label(null,""))
        assertEquals("今日无视频",MedalVideoPolicy.label("NOT_OFFERED",MedalVideoPolicy.NOT_OFFERED_TODAY))
    }
    /** 12/19 00:48 on the phone: the badge page fully drawn, 36/50, no 「動画を見て1点」 (counter +2 overnight). */
    @Test fun loadedPageWithoutButtonIsNotOffered(){
        val page=listOf("今月のバッジ","2026/12 マンスリーバッジ","50点貯めて\nバッジを獲得","36","/","50","直近の点数","水","木","16","17","配布終了のバッジ","2026/11\n限定")
        assertTrue(MedalVideoPolicy.offerAreaShown(page))
        // Still behind the spinner, or scrolled so that the area is cut off: not proven, so it stays a failure.
        assertFalse(MedalVideoPolicy.offerAreaShown(listOf("マンスリーバッジ","今月のバッジ")))
        assertFalse(MedalVideoPolicy.offerAreaShown(listOf("配布終了のバッジ","2026/11\n限定")))
    }
}
