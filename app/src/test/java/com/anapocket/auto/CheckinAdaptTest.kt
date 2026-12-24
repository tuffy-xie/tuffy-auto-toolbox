package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test
import java.util.zip.GZIPInputStream

class CheckinAdaptTest {
    private fun l(t:String,left:Int=100,top:Int=300,right:Int=left+200,bottom:Int=top+36)=CheckinLine(t,left,top,right,bottom)

    // ---- OCR repair ----
    @Test fun repairsWordsTheRecognizerReallyMisreadHere(){
        // All from this phone's own run records, 11/10-12/23.
        for((read,meant) in listOf("21日間チエックインしました" to "21日間チェックインしました","0/10回愛け取り済み" to "0/10回受け取り済み","今日のポーナスくじ" to "今日のボーナスくじ",
            "食堂にゃん享" to "食堂にゃん亭","首貢" to "首頁","いきなりダーッで当たる" to "いきなりダーツで当たる","ボイント獲得" to "ポイント獲得","12月22日に報謝を" to "12月22日に報酬を"))
            assertEquals(meant,CheckinAdapt.repair(read))
    }
    @Test fun repairChangesNothingElse(){
        for(t in listOf("報酬を受け取ろう","今日の報酬を受け取ろう","受け取り期限まで10:15:17","P142,030 >","明日チェックインしてを獲","6日目","","START","ANAカードマイルプラス","サービス利用規約"))
            assertEquals(t,CheckinAdapt.repair(t))
    }
    /** Every known card survives any mix of look-alike characters once repaired. */
    @Test fun knownCardsSurviveRandomLookalikes(){
        val swap=mapOf('ェ' to 'エ','ッ' to 'ツ','受' to '愛','ポ' to 'ボ','ボ' to 'ポ','ク' to 'グ','ン' to 'ソ','獲' to '穫','酬' to '謝','ー' to '一')
        val page=listOf(l("14日間連続チェックインで獲",66,745,460,780),l("受け取る",522,752,625,790),l("今日の報酬を受け取ろう",66,1203,395,1238),l("受け取る",522,1210,625,1248))
        val rnd=java.util.Random(1223)
        repeat(300){
            val seen=page.map{x->x.copy(text=x.text.map{c->if(rnd.nextInt(3)==0)swap[c]?:c else c}.joinToString(""))}.map{it.copy(text=CheckinAdapt.repair(it.text))}
            assertEquals(seen.toString(),752,TikTokCheckinPolicy.checkinButton(seen)?.top)
            assertEquals(seen.toString(),1210,TikTokCheckinPolicy.claimButton(seen)?.top)
        }
    }

    // ---- close crosses, real 120x120 cuts ----
    private fun find(name:String,lines:List<CheckinLine> = emptyList()):List<CheckinLine>{
        val raw=GZIPInputStream(javaClass.classLoader!!.getResourceAsStream("crosses/$name.lum.gz")).readBytes()
        val w=400;val h=400;val a=IntArray(w*h){raw[0].toInt() and 255}
        for(y in 0 until 120)for(x in 0 until 120)a[(y+140)*w+x+140]=raw[y*120+x].toInt() and 255
        return CheckinAdapt.crosses(a,w,h,lines)
    }
    @Test fun findsRealCloseCrossesOfEveryStyle(){
        for(n in listOf("sheet_grey","round_dark","card_corner","round_white")){val c=find(n)
            assertEquals(n+c,1,c.size);assertTrue(n+c,kotlin.math.abs(c[0].x-200)<=4&&kotlin.math.abs(c[0].y-200)<=4)}
        assertEquals("ad corner",1,find("ad_dark").size)
    }
    @Test fun iconsAndTheTimesSignInASentenceAreNotCrosses(){
        assertTrue(find("not_icon").isEmpty())
        assertTrue(find("not_text",listOf(l("温泉×三徳",120,180,300,225))).isEmpty())
    }

    // ---- the way back ----
    @Test fun rakutenServerErrorPageIsReloadedFirst(){
        // 12/20 09:33, the page all four tasks stood on.
        val page=listOf(l("情報を取得できませんでした",155,464),l("しばらく待ってから再度お試しください。",120,599),l("再読み込みする",270,1027),l("楽天PointClubをブラウザで開く",176,1165))
        val m=CheckinAdapt.plan(page,emptyList(),emptyMap(),false)!!
        assertEquals(CheckinAdapt.Kind.RELOAD,m.kind);assertEquals(1027,m.target!!.top)
        assertEquals(CheckinAdapt.Kind.BACK,CheckinAdapt.plan(page,emptyList(),mapOf(m.key to 2),false)!!.kind)
    }
    @Test fun ladderEndsAndNeverLeavesAPageThatIsOnlyCovered(){
        val used=HashMap<String,Int>();val kinds=mutableListOf<CheckinAdapt.Kind>()
        while(true){val m=CheckinAdapt.plan(listOf(l("何か")),listOf(CheckinLine("close",640,650,676,686)),used,false)?:break;used[m.key]=(used[m.key]?:0)+1;kinds.add(m.kind);assertTrue(kinds.size<20)}
        assertEquals(listOf("CROSS","CROSS","BACK","RELAUNCH","BACK","BACK","RELAUNCH"),kinds.map{it.name})
        assertNull(CheckinAdapt.plan(listOf(l("何か")),emptyList(),emptyMap(),true))
    }
    @Test fun offersAreNeverPressedOnTheWayOut(){
        // 12/23 ふたり駅伝 cover, a store offer and a consent sheet.
        for(t in listOf("今すぐ遊ぶ","参加する","招待する","インストール","同意する","購入する","動画を見る","チェックイン","受け取る","許可"))assertTrue(t,CheckinAdapt.controls(listOf(l(t))).isEmpty())
        assertTrue(CheckinAdapt.controls(listOf(l("利用規約の変更に同意します"),l("OK"))).isEmpty())
        assertEquals(1,CheckinAdapt.controls(listOf(l("メンテナンスのお知らせ"),l("OK"))).size)
        assertEquals("あとで",CheckinAdapt.controls(listOf(l("アプリを更新してください"),l("あとで"))).single().target!!.text)
    }

    // ---- reworded screens ----
    @Test fun checkinIsFoundUnderAnyTitleButOnlyWhenItIsTheOnlyOne(){
        val new=listOf(l("新春チェックインボーナス",66,745,460,780),l("もらう",522,752,625,790),l("友達を招待して2,000円分",66,1000,460,1036),l("招待する",522,1000,625,1036))
        assertNull(TikTokCheckinPolicy.checkinButton(new));assertEquals("もらう",TikTokCheckinPolicy.looseCheckinButton(new)?.text)
        assertEquals("今すぐチェックイン",TikTokCheckinPolicy.looseCheckinButton(listOf(l("お年玉スタンプ"),l("今すぐチェックイン",200,900)))?.text)
        assertNull("two",TikTokCheckinPolicy.looseCheckinButton(new+l("ログインボーナス",66,1200,460,1236)+l("受け取る",522,1200,625,1236)))
        assertNull("friend card",TikTokCheckinPolicy.looseCheckinButton(listOf(l("友達がチェックインすると",66,745,460,780),l("受け取る",522,752,625,790))))
        assertNull("tomorrow",TikTokCheckinPolicy.looseCheckinButton(listOf(l("明日チェックインして獲得",66,745,460,780),l("受け取る",522,752,625,790))))
        assertTrue(TikTokCheckinPolicy.looseCheckinDone(listOf(l("本日はチェックイン済みです"))))
    }
    @Test fun popupCheckinOnlyOnTodaysStreakPopup(){
        // 12/23 10:01 real popup, after OCR repair.
        val p=listOf(l("年末年始特別企画! 14日連",138,466,585,502),l("続チェックインでポポイント",139,512,577,548),l("6日間チェックインしました",303,236,626,264),l("を受け取ろう",253,558,465,594),
            l("チェックイン",273,1161,448,1188),l("今日",462,881,500,900),l("8,000",455,964,510,985),l("チェックインしない日があると、記録はリセッ",130,1017,600,1045))
        assertEquals(1161,TikTokCheckinPolicy.popupCheckinButton(p)?.top)
        assertNull("no today cell",TikTokCheckinPolicy.popupCheckinButton(p.filter{it.text!="今日"}))
        assertTrue(TikTokCheckinPolicy.streakAdvanced(p,listOf(l("7日間チェックインしました"))))
        assertFalse(TikTokCheckinPolicy.streakAdvanced(p,p))
        assertNull(TikTokCheckinPolicy.popupCheckinButton(listOf(l("14日間連続チェックインで",60,585),l("チェックイン",270,980),l("今日",240,800))))
    }
    @Test fun rewordedClaimAndUnlockCards(){
        assertNotNull(TikTokCheckinPolicy.claimButton(listOf(l("本日のポイントを受け取ろう",66,1203,395,1238),l("受け取る",522,1210,625,1248))))
        assertNotNull(TikTokCheckinPolicy.unlockButton(listOf(l("明日の報酬を予約しよう",66,1203,395,1238),l("予約する",522,1210,625,1248))))
        assertNull("ad",TikTokCheckinPolicy.claimButton(listOf(l("今日の報酬を受け取ろう 広告",66,1203,395,1238).copy(text="今日のポイントをもらう 広告"),l("受け取る",522,1210,625,1248))))
        assertNull("the check-in's tomorrow line",TikTokCheckinPolicy.unlockTitle(listOf(l("明日チェックインしてを獲"))))
    }
    @Test fun pointsPageByContent(){
        val page=listOf(l("ポイント残高"),l("1,776円分"),l("177,609"),l("交換"),l("友達を招待"),l("プレイ"))
        assertFalse(TikTokCheckinPolicy.giftPage(page));assertTrue(TikTokCheckinPolicy.giftLike(page))
        assertFalse("feed",TikTokCheckinPolicy.giftLike(listOf(l("ギフト"),l("おすすめ"),l("友達"),l("ポイント"))))
    }
    @Test fun unknownSteakGame(){
        val home=listOf(l("新春!いきなりおみくじ",60,900),l("1日1回 肉マネーが当たる",60,945),l("ホーム",37,1523))
        assertEquals(945,SteakSlotPolicy.anyGameEntry(home,1650)?.top)
        assertNull("scratch needs a purchase",SteakSlotPolicy.anyGameEntry(listOf(l("スクラッチくじ 1日1回",60,900)),1650))
        val game=listOf(l("おみくじを引いて肉マネーをGETしよう!"),l("引く",300,1055))
        assertTrue(SteakSlotPolicy.freeGamePage(game));assertFalse(SteakSlotPolicy.freeGamePage(home))
        assertFalse(SteakSlotPolicy.freeGamePage(game+l("500円以上のご注文で参加できます")))
    }
    @Test fun movedPepUpAndMilesControls(){
        assertEquals("ポイントを受け取る",SimpleCheckinPolicy.pepupButton(listOf(l("ポイントを受け取る",366,802)),1650)?.text)
        assertNull(SimpleCheckinPolicy.pepupButton(listOf(l("ポイント獲得済み",366,802),l("ポイントをもらう",366,600)).drop(2),1650))
        assertNull(SimpleCheckinPolicy.pepupButton(listOf(l("ポイントを獲得しました",366,802).copy(text="ポイントをもらいました")),1650)?.takeIf{it.text.contains("ました")})
        assertEquals(700,SimpleCheckinPolicy.milesEntry(listOf(l("マイルチャレンジ",60,700)),1650)?.top)
    }

    // ---- second chances ----
    private fun row(task:String,state:String,reserved:Boolean=false,phase:String="",reason:String="")=CheckinRetryPolicy.Row(task,state,reserved,phase,reason)
    @Test fun onlyUnsentCheckinsGetAnotherTry(){
        val lost=listOf(row("checkin","BLOCKED",reason="tiktok_gift_page_load_timeout"))
        assertEquals(listOf(0,12,60,null),(0..3).map{CheckinRetryPolicy.next(lost,it,false,false)})
        assertNull("sent",CheckinRetryPolicy.next(listOf(row("checkin","UNCONFIRMED",true,"START_SUBMITTED")),0,false,false))
        assertNotNull("12/24 claim page opened, its button never pressed",CheckinRetryPolicy.next(listOf(row("claim","UNCONFIRMED",true,"START_SUBMITTED",TikTokCheckinPolicy.COLLECT_NOT_PRESSED)),0,false,false))
        assertNull("claim sent",CheckinRetryPolicy.next(listOf(row("claim","UNCONFIRMED",true,"START_SUBMITTED",TikTokCheckinPolicy.COLLECT_NOT_SEEN)),0,false,false))
        assertNull("done",CheckinRetryPolicy.next(listOf(row("checkin","SUCCESS",true,"START_SUBMITTED"),row("claim","ALREADY_DONE")),0,false,false))
        assertNull("hold",CheckinRetryPolicy.next(lost,0,true,false))
        assertNull("no steps",CheckinRetryPolicy.next(listOf(row("steps_points","BLOCKED",reason=SimpleCheckinPolicy.PEPUP_NO_STEPS)),0,false,false))
        assertNotNull("12/17 entry opened, game never started",CheckinRetryPolicy.next(listOf(row("darts","UNCONFIRMED",true,"ENTRY_RESERVED")),0,false,false))
        assertEquals(0,CheckinRetryPolicy.next(emptyList(),0,false,true))
    }
    @Test fun startedDrawIsNeverLeft(){
        assertFalse(CheckinRetryPolicy.mayLeave(listOf(row("lottery1","RUNNING",true,"START_SUBMITTED"))))
        assertTrue(CheckinRetryPolicy.mayLeave(listOf(row("lottery1","SUCCESS",true,"START_SUBMITTED"),row("checkin","UNCONFIRMED",true,"START_SUBMITTED"),row("bonus","RUNNING",true,"ENTRY_RESERVED"))))
    }
    /** 12/24: opening the claim page is no claim; its own button is granted once, also after a restart. */
    @Test fun claimPageReopensUntilItsButtonIsSent(){
        val root=java.nio.file.Files.createTempDirectory("claim").toFile()
        try{
            val x=StoreFixture(root);val d="2026-12-24"
            assertFalse("nothing reserved",x.store.reopenClaimPage("r1",d))
            assertTrue(x.store.reserve("claim","r1",d));assertTrue(x.store.submitted("claim","r1",d,preflightVerified=true))
            x.store.update("claim","r1",CheckinState.UNCONFIRMED,"claim_card_still_present",date=d)
            assertTrue(x.store.reopenClaimPage("r2",d));assertTrue(x.restart().submitCollect("r2",d))
            assertFalse(x.store.submitCollect("r2",d));assertFalse(x.restart().submitCollect("r3",d));assertFalse(x.store.reopenClaimPage("r3",d))
            assertEquals("SUCCESS",x.store.update("claim","r2",CheckinState.SUCCESS,"official_collect_page_receipt",evidence="e",date=d).optString("state"))
            val e="2026-12-23"
            assertTrue(x.store.reserve("claim","o",e));assertTrue(x.store.submitted("claim","o",e,preflightVerified=true))
            x.store.update("claim","o",CheckinState.UNCONFIRMED,TikTokCheckinPolicy.COLLECT_NOT_SEEN,date=e)
            assertFalse("pressed by an older version",x.store.reopenClaimPage("p",e))
            val g="2026-12-22";assertTrue(x.store.reserve("claim","g",g));assertTrue(x.store.submitted("claim","g",g,preflightVerified=true))
            assertEquals(TikTokCheckinPolicy.CLAIM_PAGE_OPENS-1,(1..20).count{x.store.reopenClaimPage("g",g)})
        }finally{root.deleteRecursively()}
    }
}
