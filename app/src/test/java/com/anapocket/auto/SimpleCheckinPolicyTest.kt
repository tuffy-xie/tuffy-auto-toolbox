package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** Lines as read from the 12/20 phone screens (720x1650). */
class SimpleCheckinPolicyTest {
    private fun l(t:String,top:Int,left:Int=90,right:Int=600)=CheckinLine(t,left,top,right,top+40)
    private val pepHome=listOf(l("PepUp",90),l("1,091 pt",90,440,620),l("今日の歩数",480),l("目標 8,000 歩",555),
        l("昨日の歩数",700,100,250),l("0歩",740,200,250),l("5,000",760,410,470),l("ポイント獲得する",800,360,600),
        l("ホーム",1510,30,90),l("参加する",1510,500,580))

    @Test fun pepupHomeButtonAndSteps(){
        assertTrue(SimpleCheckinPolicy.pepupHome(pepHome.joinToString("\n"){it.text}))
        assertEquals("ポイント獲得する",SimpleCheckinPolicy.pepupButton(pepHome,1650)?.text)
        assertEquals(0,SimpleCheckinPolicy.yesterdaySteps(pepHome))
        val walked=pepHome.map{if(it.text=="0歩")it.copy(text="7,913歩") else it}
        assertEquals(7913,SimpleCheckinPolicy.yesterdaySteps(walked))
        assertNull(SimpleCheckinPolicy.yesterdaySteps(pepHome.filter{it.text!="0歩"}))
        assertEquals(42,SimpleCheckinPolicy.yesterdaySteps(listOf(l("昨日の歩数 42歩",700))))
    }
    @Test fun pepupButtonMustBeOneInsideTheBody(){
        assertNull(SimpleCheckinPolicy.pepupButton(listOf(l("ポイント獲得する",100)),1650))
        assertNull(SimpleCheckinPolicy.pepupButton(listOf(l("ポイント獲得する",800),l("ポイント獲得する",1000)),1650))
    }
    @Test fun pepupReceiptAndUnchangedPage(){
        assertFalse(SimpleCheckinPolicy.pepupReceipt(pepHome.joinToString("\n"){it.text}))
        assertTrue(SimpleCheckinPolicy.pepupReceipt("10ポイントを獲得しました"))
        assertTrue(SimpleCheckinPolicy.samePage(pepHome,pepHome.drop(1)))
        assertFalse(SimpleCheckinPolicy.samePage(pepHome,listOf(l("おめでとうございます",400),l("ポイント獲得する",800),l("閉じる",1000))))
    }
    // 12/21 real page after ポイント獲得する (OCR of the export), then the dig popup and the grey button.
    @Test fun pepupWalkDigStep(){
        val walk=listOf(l("ふれんどウォーク-Pep Up(ペップアップ)",81,149,690),l("2026年10月15日以降、手入力の歩数はポ",371,122,640),
            l("イント獲得の対象外になります。",415,123,530),l("今日の歩数",779,401,540),l("歩数履歴を見る",964,488,650),
            l("ごほうびをほりほりする",1160,208,512),l("今日のほりほり数",1355,125,380),l("(昨日集めたシャベル数)",1401,126,380))
        val text=walk.joinToString("\n"){it.text}
        assertEquals(1160,SimpleCheckinPolicy.walkButton(walk,1650)?.top)
        assertNull(SimpleCheckinPolicy.pepupButton(walk,1650))
        assertFalse(SimpleCheckinPolicy.pepupReceipt(text))
        assertFalse(SimpleCheckinPolicy.walkReceipt(text))
        assertTrue(SimpleCheckinPolicy.walkReceipt("3pepポイントGET!!"))
        assertEquals("3",SimpleCheckinPolicy.walkAmount("3pepポイントGET!!"))
        val b=walk.first{it.text.contains("ほりほりする")}
        val blue=0xFF00688C.toInt();val grey=0xFFC8C8C8.toInt();val white=-1
        assertTrue(SimpleCheckinPolicy.colouredFace({x,_->if(x in 172..548)blue else white},b))
        assertFalse(SimpleCheckinPolicy.colouredFace({x,_->if(x in 172..548)grey else white},b))
        assertFalse(SimpleCheckinPolicy.colouredFace({_,_->null},b))
    }
    @Test fun milesChallengeEntryAndPage(){
        val home=listOf(l("Miles Challenge",95,200,500),l("ANA CARD",360),l("65,382",500),l("Recommended Spots",1190))
        assertTrue(SimpleCheckinPolicy.milesHome(home.joinToString("\n"){it.text}))
        assertEquals("Miles Challenge",SimpleCheckinPolicy.milesEntry(home,1650)?.text)
        assertNull(SimpleCheckinPolicy.milesEntry(listOf(l("Challenge",900)),1650))
        assertTrue(SimpleCheckinPolicy.milesPage("お持ちの抽選券\n24枚\nアクセスのみでも、1日1枚抽選券を獲得！\nウィークリーミッション"))
        assertFalse(SimpleCheckinPolicy.milesPage(home.joinToString("\n"){it.text}))
    }
    /** 12/20 Miles Challenge page with this week's missions all answered. */
    private val milesPageLines=listOf(l("お持ちの抽選券",200),l("24枚",270),l("アクセスのみでも、1日1枚抽選券を獲得！",500),
        l("ウィークリーミッション",820),l("今日の旅気分は？",950),l("10枚 獲得",1000,100,240),l("あと3時間",1000,300,420),l("挑戦済み",975,450,650),
        l("航空券の購入で貯まる",1110),l("ものは？",1150),l("挑戦済み",1150,450,650))
    @Test fun milesWeeklyQuiz(){
        val text=milesPageLines.joinToString("\n"){it.text}
        assertNull(SimpleCheckinPolicy.quizButton(milesPageLines,1650))
        assertTrue(SimpleCheckinPolicy.quizDone(text))
        assertFalse(SimpleCheckinPolicy.quizResult(text))
        val monday=milesPageLines.map{if(it.text=="挑戦済み"&&it.top==1150)it.copy(text="挑戦する") else it}
        assertEquals(1150,SimpleCheckinPolicy.quizButton(monday,1650)?.top)
        val quiz=listOf(l("×",80,620,680),l("特典航空券は何マイルから？",400),l("5,000マイル",700),l("1万マイル",820),l("3万マイル",940),l("回答する",1300))
        assertEquals(listOf("5,000マイル","1万マイル","3万マイル"),SimpleCheckinPolicy.quizOptions(quiz,1650).map{it.text})
        assertEquals("回答する",SimpleCheckinPolicy.quizSubmit(quiz)?.text)
        assertTrue(SimpleCheckinPolicy.quizResult("不正解…\n抽選券10枚獲得しました"))
        assertTrue(SimpleCheckinPolicy.quizResult("正解！"))
        assertEquals("閉じる",SimpleCheckinPolicy.quizClose(listOf(l("正解！",400),l("閉じる",1300)))?.text)
    }
}
