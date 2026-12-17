package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test

/** 12/03 live いきなりスロット screens on this phone (720x1650): work/h14-device-20261108/steak-slot-20261203/. */
class R4hSteakSlotTest {
    private fun l(t:String,x:Int,y:Int,w:Int=80,h:Int=36)=CheckinLine(t,x-w/2,y-h/2,x+w/2,y+h/2)
    private val H=1650

    @Test fun defaultGameIsAutoAndBothGamesStaySelectable(){
        assertEquals(SteakGame.AUTO,SteakGame.of(null))
        assertEquals(SteakGame.AUTO,SteakGame.of("bogus"))
        assertEquals(SteakGame.DARTS,SteakGame.of("DARTS"))
        assertEquals(SteakGame.SLOT,SteakGame.of("SLOT"))
    }
    @Test fun autoPicksTheSlotBannerOnTheSlotHome(){
        val lines=listOf(l("2026スクラッチ祭り！",400,425,420),l("いきなりスロット",410,610,500),l("1日1回 毎日チャレンジ!",360,705,500),l("1日1回 楽しめる",110,1085,140))
        assertEquals(SteakGame.SLOT,SteakSlotPolicy.autoEntry(lines,H)!!.game)
        // Logo unread: the challenge strip alone, with no darts banner, is still the slot.
        assertEquals(SteakGame.SLOT,SteakSlotPolicy.autoEntry(listOf(l("毎日チャレンジ!",440,705,300)),H)!!.game)
        assertNull(SteakSlotPolicy.autoEntry(listOf(l("2026スクラッチ祭り！",400,425,420),l("1日1回 楽しめる",110,1085,140)),H))
    }
    @Test fun autoPicksTheDartsBannerOnTheOldDartsHome(){
        // Real 11/28 OCR of the fixed darts banner (HomeDartsBannerTest).
        val lines=listOf(CheckinLine("IKJNARI DARTs",67,384,184,398),CheckinLine("いきなりダーッで当たる肉マークーポン",163,413,630,443),
            CheckinLine("P肉マイレーシランキング",27,479,685,563),CheckinLine("ホーム",37,1523,104,1542))
        val e=SteakSlotPolicy.autoEntry(lines,H)!!
        assertEquals(SteakGame.DARTS,e.game);assertEquals("いきなりダーッで当たる肉マークーポン",e.line.text)
        // Both games named on one screen: nothing is chosen yet.
        assertNull(SteakSlotPolicy.autoEntry(lines+l("いきなりスロット",410,900,500),H))
    }
    @Test fun theOpenedPageProvesTheGame(){
        assertEquals(SteakGame.SLOT,SteakSlotPolicy.gameOfPage("スロットの絵柄をそろえて 肉マネーをGETしよう！ START"))
        assertEquals(SteakGame.DARTS,SteakSlotPolicy.gameOfPage("ダーツの矢を引くと的に飛んでいくよ 的にあてて肉マネーをGETしよう スタート"))
        assertNull(SteakSlotPolicy.gameOfPage("ホーム お知らせ"))
    }
    @Test fun fixedHomeBannerIsTheEntry(){
        val lines=listOf(l("店頭と同じ価格で注文可能！",230,152,330),l("2026スクラッチ祭り！",400,425,420),
            l("いきなりスロット",410,610,500),l("1日1回 毎日チャレンジ!",360,705,500),l("肉マネークーポンがいつもの2倍",300,757,480),
            l("金色のナイフ＆フォーク",400,895,360),l("1日1回 楽しめる",110,1085,140),l("ホーム",72,1532))
        val e=SteakSlotPolicy.homeEntry(lines,H)!!
        assertTrue(e.y in 600..760)
    }
    @Test fun logoMissingStillFindsChallengeStrip(){
        val lines=listOf(l("2026スクラッチ祭り！",400,425,420),l("毎日チャレンジ!",440,705,300),l("1日1回 楽しめる",110,1085,140))
        assertEquals(705,SteakSlotPolicy.homeEntry(lines,H)!!.y)
    }
    @Test fun misreadBannerOfDec17IsStillFound(){
        assertNotNull(SteakSlotPolicy.homeEntry(listOf(l("日チャレンジ!!",320,780,450)),H))
        assertNotNull(SteakSlotPolicy.homeEntry(listOf(l("肉マネークーボンがつもの2倍向",300,850,450)),H))
        assertNull("the 9/19/29 slide is another offer",SteakSlotPolicy.homeEntry(listOf(l("肉マネークーポン 2回分進呈",300,850,450)),H))
    }
    @Test fun scratchCouponAndBottomCardAreNotEntries(){
        assertNull(SteakSlotPolicy.homeEntry(listOf(l("2026スクラッチ祭り！",400,425,420),l("1日1回 楽しめる",110,1085,140)),H))
        // Header and the fixed mileage card / nav are outside the tappable band.
        assertNull(SteakSlotPolicy.homeEntry(listOf(l("SLOT",360,90),l("いきなりスロット",360,1300)),H))
    }
    @Test fun twoSlotBannersTakeTheLowerFixedOne(){
        val e=SteakSlotPolicy.homeEntry(listOf(l("いきなりスロット",360,230,400),l("いきなりスロット",410,610,500)),H)!!
        assertEquals(610,e.y)
    }
    @Test fun startPageStartAndStops(){
        val start="スロットの絵柄をそろえて\n肉マネーをGETしよう！\nSLOT\nSTART"
        assertTrue(SteakSlotPolicy.startPage(start))
        assertFalse(SteakSlotPolicy.startPage(start+"\n有料"))
        assertFalse(SteakSlotPolicy.startPage("いきなりスロット 1日1回 毎日チャレンジ!"))
        assertEquals(1055,SteakSlotPolicy.startButton(listOf(l("SLOT",360,320),l("START",360,1055)))!!.y)
        val stops=SteakSlotPolicy.stopButtons(listOf(l("STOP",553,1055),l("STOP",165,1055),l("STOP",360,1055),l("SLOT",360,320)))
        assertEquals(listOf(165,360,553),stops.map{it.x})
        assertNull(SteakSlotPolicy.startButton(stops))
    }
    @Test fun alreadyUsedDialog(){
        assertTrue(SteakSlotPolicy.alreadyUsed("エラー\n本日は既に利用されています。\n閉じる"))
        assertTrue(SteakSlotPolicy.alreadyUsed("本日は すでに 利用されています"))
        assertFalse(SteakSlotPolicy.alreadyUsed("スロットの絵柄をそろえて"))
    }
    @Test fun resultWinLoseAndUnknown(){
        assertEquals(SteakSlotOutcome.WIN,SteakSlotPolicy.result("当たり\nおめでとうございます\n2円分の肉マネーを獲得しました！\n会員証へ\nアプリトップに戻る"))
        assertEquals(SteakSlotOutcome.LOSE,SteakSlotPolicy.result("はずれ\n残念！また明日チャレンジしてね\nアプリトップに戻る"))
        assertNull(SteakSlotPolicy.result("スロットの絵柄をそろえて\nSTOP STOP STOP"))
        assertNull(SteakSlotPolicy.result("アプリトップに戻る"))
        assertEquals("2",CheckinReceiptPolicy.rewardAmount(listOf(l("当たり",360,420),l("おめでとうございます",360,520,300),l("2円分の肉マネーを獲得しました！",360,600,500)),"円"))
    }
    @Test fun onlyTheRedStopIsActive(){
        val red=0xFFF56B6B.toInt();val grey=0xFFCCCCCC.toInt();val white=0xFFFFFFFF.toInt()
        assertTrue(SteakSlotPolicy.red(red));assertFalse(SteakSlotPolicy.red(grey));assertFalse(SteakSlotPolicy.red(white))
        assertEquals(0,SteakSlotPolicy.activeStop(listOf(listOf(red,red),listOf(grey,grey),listOf(grey,grey))))
        assertEquals(2,SteakSlotPolicy.activeStop(listOf(listOf(grey,grey),listOf(grey,grey),listOf(red,red))))
        assertNull(SteakSlotPolicy.activeStop(listOf(listOf(grey),listOf(grey),listOf(grey))))
        assertNull(SteakSlotPolicy.activeStop(listOf(listOf(red),listOf(red),listOf(grey))))
        assertNull(SteakSlotPolicy.activeStop(listOf(listOf(red,grey),listOf(grey),listOf(grey))))
    }
    @Test fun fallbackStopColumnsMatchObservedButtons(){
        assertEquals(listOf(165,360,553),SteakSlotPolicy.STOP_X.map{Math.round(720*it).toInt()})
    }
}
