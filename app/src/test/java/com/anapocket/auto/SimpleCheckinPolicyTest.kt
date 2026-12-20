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
    @Test fun milesChallengeEntryAndPage(){
        val home=listOf(l("Miles Challenge",95,200,500),l("ANA CARD",360),l("65,382",500),l("Recommended Spots",1190))
        assertTrue(SimpleCheckinPolicy.milesHome(home.joinToString("\n"){it.text}))
        assertEquals("Miles Challenge",SimpleCheckinPolicy.milesEntry(home,1650)?.text)
        assertNull(SimpleCheckinPolicy.milesEntry(listOf(l("Challenge",900)),1650))
        assertTrue(SimpleCheckinPolicy.milesPage("お持ちの抽選券\n24枚\nアクセスのみでも、1日1枚抽選券を獲得！\nウィークリーミッション"))
        assertFalse(SimpleCheckinPolicy.milesPage(home.joinToString("\n"){it.text}))
    }
}
