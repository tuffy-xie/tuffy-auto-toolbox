package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class AnyPhoneTest {
    @Test fun theMeasuredPhoneIsNotScaledAtAll(){
        val s=ScreenScale(2f);assertTrue(s.identity)
        for(v in listOf(0,1,12,719,1649)){assertEquals(v,s.design(v));assertEquals(v,s.real(v))}
        val l=CheckinLine("受け取る",3,5,77,99);assertSame(l,s.design(l))
    }
    @Test fun otherDensitiesKeepTheSameDistancesAndComeBackToTheSamePixel(){
        for((density,width) in listOf(3f to 1080,2.625f to 1080,3.5f to 1440,1.5f to 540)){
            val s=ScreenScale(density)
            assertEquals(100,s.design(Math.round(50*density))) // 50 dp is 100 in every rule
            for(x in 0 until width step 7)assertTrue("$density $x",kotlin.math.abs(s.real(s.design(x))-x)<=1)
        }
        assertEquals(720,ScreenScale(3f).design(1080))
    }
    private fun node(t:String,l:Int,r:Int,top:Int=100,click:Boolean=false,target:Int=-1,enabled:Boolean=true,id:String="")=StopNode(t,id,click,enabled,l,top,r,top+60,target)
    private val ja=setOf("強制停止")
    @Test fun theStopButtonIsFoundInEachObservedLayoutAndNeverItsNeighbour(){
        val plain=listOf(node("アンインストール",0,300,click=true,target=0),node("強制停止",320,640,click=true,target=1))
        assertEquals(AppInfoStopPolicy.Choice(AppInfoStopPolicy.Kind.CLICK,1),AppInfoStopPolicy.button(plain,ja))
        // Android 15: icon, label and the pressed box are separate; only the box of the same column counts.
        val split=listOf(node("",0,300,40,true,0),node("",320,640,40,true,1),node("アンインストール",40,260),node("強制停止",360,600))
        assertEquals(AppInfoStopPolicy.Choice(AppInfoStopPolicy.Kind.CLICK,1),AppInfoStopPolicy.button(split,ja))
        assertEquals(AppInfoStopPolicy.Kind.DISABLED,AppInfoStopPolicy.button(listOf(split[0],split[2],split[3]),ja).kind)
        assertEquals(AppInfoStopPolicy.Kind.DISABLED,AppInfoStopPolicy.button(listOf(node("強制停止",0,300,click=true,target=0,enabled=false)),ja).kind)
        assertEquals(AppInfoStopPolicy.Kind.NONE,AppInfoStopPolicy.button(listOf(node("アンインストール",0,300,click=true,target=0)),ja).kind)
    }
    @Test fun aNamedOrDoubtfulNeighbourInTheSameColumnIsNeverPressed(){
        val label=node("強制停止",360,600)
        assertEquals(AppInfoStopPolicy.Kind.DISABLED,AppInfoStopPolicy.button(listOf(node("無効にする",330,630,40,true,0),label),ja).kind)
        // An unnamed box around another action's wording, and two boxes that both fit.
        assertEquals(AppInfoStopPolicy.Kind.DISABLED,AppInfoStopPolicy.button(listOf(node("",330,630,40,true,0),node("無効にする",340,620,40),label),ja).kind)
        assertEquals(AppInfoStopPolicy.Kind.DISABLED,AppInfoStopPolicy.button(listOf(node("",330,630,40,true,0),node("",330,630,150,true,1),label),ja).kind)
    }
    @Test fun anotherQuestionIsNeverAnswered(){
        val other=listOf(node("このアプリをアンインストールしますか？",0,600,id="android:id/alertTitle"),node("キャンセル",0,200,300,true,1,id="android:id/button2"),node("OK",300,500,300,true,2,id="android:id/button1"))
        assertEquals(-1,AppInfoStopPolicy.confirm(other,ja,setOf("強制停止しますか？"),setOf("OK")))
    }
    @Test fun onlyTheStopDialogIsConfirmed(){
        val titles=setOf("強制停止しますか？");val oks=setOf("OK")
        val aosp=listOf(node("強制停止しますか？",0,600,id="android:id/alertTitle"),node("キャンセル",0,200,300,true,1,id="android:id/button2"),node("OK",300,500,300,true,2,id="android:id/button1"))
        assertEquals(2,AppInfoStopPolicy.confirm(aosp,ja,titles,oks))
        // ColorOS: no title, the positive button repeats the verb.
        assertEquals(0,AppInfoStopPolicy.confirm(listOf(node("強制停止",300,500,300,true,0,id="android:id/button1")),ja,titles,oks))
        // The app-info page itself, or an unrelated OK, is not the dialog.
        assertEquals(-1,AppInfoStopPolicy.confirm(listOf(node("強制停止",320,640,click=true,target=0)),ja,titles,oks))
        assertEquals(-1,AppInfoStopPolicy.confirm(listOf(node("OK",320,640,click=true,target=0)),ja,titles,oks))
    }
    @Test fun onlyAKnownWindowCountsAsTheOldPage(){
        assertEquals(AdTaskReturn.Outcome.RESTORED,AnaReturnPolicy.step(listOf(7,9),setOf(9)))
        assertEquals(AdTaskReturn.Outcome.ABSENT,AnaReturnPolicy.step(listOf(7,9),setOf(12,13)))
        // One new window alone proves neither; it is never called restored.
        assertEquals(AdTaskReturn.Outcome.FAILED,AnaReturnPolicy.step(listOf(7,9),setOf(12)))
        assertEquals(AdTaskReturn.Outcome.FAILED,AnaReturnPolicy.step(listOf(7,9),emptySet()))
    }
    @Test fun japaneseXiaomiCardsAreRead()=assertTrue(ManagedCleanupPolicy.card("ANA Pocket,ロック解除",setOf("ANA Pocket")))
}
