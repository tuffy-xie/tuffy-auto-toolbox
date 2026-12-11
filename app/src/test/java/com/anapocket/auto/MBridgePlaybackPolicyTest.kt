package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
class MBridgePlaybackPolicyTest {
    /** 064a actual CAR_5 archive: same SDK end-card nodes and independently visible X at 13:13:35. */
    @Test fun protectedEndCardAcceptsOnlyTheActualMBridgeTemplateSemanticClose() {
        val template=setOf("privacyIcon","btnFeedback","portraitV","portraitVInfoWrap","adLogo","app","wrap")
        fun accepts(id:String="close",activity:String=MBridgePlaybackPolicy.REWARDED_PLAYER,sameWindow:Boolean=true,
            marks:Set<String> = template,labels:List<String> = listOf("install","mintegral"),action:Boolean=true,
            enabled:Boolean=true,clickable:Boolean=true,label:String="",header:Boolean=true)=
            MBridgePlaybackPolicy.protectedWebEndCard(activity,sameWindow,marks,labels,id,"android.widget.TextView",label,
                enabled,clickable,action,header)
        assertTrue(accepts())
        for(id in listOf("wrap","app","privacyIcon","install","m-playable-skip","m-playable-close"))assertFalse(accepts(id=id))
        assertFalse(accepts(activity="com.google.android.gms.ads.AdActivity"))
        assertFalse(accepts(sameWindow=false))
        assertFalse(accepts(marks=template-"adLogo"))
        assertFalse(accepts(labels=listOf("29s left to be rewarded")))
        assertFalse(accepts(labels=listOf("Confirm to close?","You will not be rewarded after closing the window","Close it","Continue")))
        assertFalse(accepts(labels=listOf("Confirm to close?")))
        assertFalse(accepts(action=false))
        assertFalse(accepts(header=false))
        assertFalse(accepts(enabled=false))
        assertFalse(accepts(clickable=false))
        assertFalse(accepts(label="Install"))
    }

    @Test fun protectedWebSelectorBindsAttestedNativeHostsAndSameDocumentHeader(){
        val pkg=StartupPolicy.ANA
        data class Node(val parent:Node?,val id:String?=null,val klass:String="View",val window:Int=47506)
        val root=Node(null)
        val reward=Node(root,"$pkg:id/mbridge_reward_root_container")
        val template=Node(reward,"$pkg:id/mbridge_video_templete_container")
        val host=Node(template,"$pkg:id/mbridge_windwv_content_rl")
        val outer=Node(host,klass="android.webkit.WebView")
        val document=Node(outer,klass="android.webkit.WebView")
        val creativeOuter=Node(template,klass="android.webkit.WebView")
        val creativeDocument=Node(creativeOuter,klass="android.webkit.WebView")
        val header=Node(document)
        val body=Node(document,"container")
        val close=Node(header,"close","android.widget.TextView")
        val info=Node(header,"privacyIcon")
        val marks=listOf("btnFeedback","portraitV","portraitVInfoWrap","adLogo").map{Node(body,it)}
        val visible=listOf(close,info)+marks
        fun select(n:Node=close,vis:List<Node> = visible)=MBridgePlaybackPolicy.protectedWebScope(n,vis,pkg,{it.parent},{it.id},
            {it.klass},{it.window==root.window})
        assertEquals(info,select()?.info)
        assertSame(document,select()?.document)
        val certified=select()
        val subtype=MBridgePlaybackPolicy.ownsBareWebSubtype(pkg,MBridgePlaybackPolicy.REWARDED_PLAYER,
            setOf("close","$pkg:id/mbridge_windwv_content_rl"))
        assertEquals(MBridgePlaybackPolicy.StallSurface.VERIFIED_WEB_END_CARD,
            MBridgePlaybackPolicy.stallSurface(subtype,certified!=null))
        assertEquals(MBridgePlaybackPolicy.StallSurface.UNVERIFIED,MBridgePlaybackPolicy.stallSurface(subtype,false))
        val pixels=IntArray(256){0x2a2a2a}
        val moving=pixels.copyOf().also{it[33]=0xababab;it[34]=0xffeedd}
        val stableScene=StalledAdRestart.WatchEvidence(StalledAdRestart.WatchSdk(root.window,
            MBridgePlaybackPolicy.REWARDED_PLAYER,4,9),"tree-identical")
        val before=stableScene.digest("mbridge_web_pixels:0")
        val after=stableScene.digest("mbridge_web_pixels:"+(if(MBridgePlaybackPolicy.endCardMovement(pixels,moving))1 else 0))
        assertTrue(StalledAdRestartPolicy.sameMeasuredQuiet(before,before))
        assertFalse(StalledAdRestartPolicy.sameMeasuredQuiet(before,after))
        var recents=0
        if(StalledAdRestartPolicy.attemptRemoval({StalledAdRestartPolicy.sameMeasuredQuiet(before,after)}){true})recents++
        assertEquals(0,recents)
        val creativeX=close.copy(parent=creativeDocument)
        assertNull(select(creativeX,visible-close+creativeX))
        assertNull(select(vis=visible+creativeX)) // A duplicate stays ambiguous.
        assertNull(select(vis=visible-info+info.copy(parent=body)))
        val logo=marks.last()
        assertNull(select(vis=visible-logo+logo.copy(parent=creativeDocument))) // No other document's marker.
        assertNull(select(close.copy(window=9),visible-close+close.copy(window=9)))
    }

    @Test fun protectedWebHeaderRejectsCenteredCreativeAndSiblingDocumentEvenWithARealId(){
        val close=MBridgePlaybackPolicy.WebControlBox(630,78,60,62)
        val info=MBridgePlaybackPolicy.WebControlBox(30,78,60,62)
        fun accepts(x:MBridgePlaybackPolicy.WebControlBox=close,i:MBridgePlaybackPolicy.WebControlBox=info,same:Boolean=true)=
            MBridgePlaybackPolicy.protectedWebHeader(x,i,720,1650,2f,same)
        assertTrue(accepts())
        assertFalse(accepts(x=close.copy(left=330,top=700)))
        assertFalse(accepts(x=close.copy(top=180)))
        assertFalse(accepts(i=info.copy(left=100,top=240)))
        assertFalse(accepts(same=false))
        assertFalse(accepts(x=close.copy(width=600)))
    }

    @Test fun actualWebSubtypeMustUsePixelProbeAndMissingEvidenceCannotUseTreeFallback(){
        fun source(file:String)=java.io.File("src/main/java/com/anapocket/auto/$file.kt").readText()
        val branch=source("ChallengeBoost").substringAfter("val progress=when(closeDriver.stalledMBridgeSurface())").substringBefore("return progress")
        assertTrue(branch.contains("VERIFIED_WEB_END_CARD->closeDriver.stallProgressKey(forceFresh=force,exactMBridgeEndCard=true)"))
        assertTrue(branch.contains("UNVERIFIED->null"))
        val driver=source("AdUiClose").substringAfter("suspend fun stallProgressKey").substringBefore("fun stallTreeKey")
        assertTrue(driver.contains("bridge?.document"))
        assertTrue(driver.contains("MBridgePlaybackPolicy.endCardMovement(previous.second,pixels)"))
        assertTrue(driver.contains("readCommonMBridgeEndCard()!=bridge"))
    }

    @Test fun commonSemanticEdgeSeparatesOtherKindsFromRefusalAndUncertainDelivery() {
        val noType=MBridgePlaybackPolicy.CommonClose.NOT_THIS_TYPE
        val refused=MBridgePlaybackPolicy.CommonClose.REFUSED
        val uncertain=MBridgePlaybackPolicy.CommonClose.UNCERTAIN
        var clicks=0
        val semantic:(()->Boolean)->Boolean={edge->if(edge())clicks++;false}
        val owned=MBridgePlaybackPolicy.EndCardAction()
        assertEquals(noType,owned.dispatch(false,{true},{true},semantic))
        assertEquals(refused,owned.dispatch(true,{false},{true},semantic))
        assertEquals(refused,owned.dispatch(true,{true},{false},semantic))
        assertEquals(uncertain,owned.dispatch(true,{true},{true},semantic))
        assertEquals(refused,owned.dispatch(true,{true},{true},semantic))
        assertEquals(1,clicks)
        val fresh=MBridgePlaybackPolicy.EndCardAction()
        assertEquals(MBridgePlaybackPolicy.CommonClose.SENT,fresh.dispatch(true,{true},{true}){edge->edge()})
    }

    @Test fun ordinaryAndProtectedWatchersUseSharedSemanticBeforeAnyFallback() {
        fun source(file:String)=java.io.File("src/main/java/com/anapocket/auto/$file.kt").readText()
        val driver=source("AdUiClose")
        val common=driver.substringAfter("fun dispatchCommonMBridgeClose(").substringBefore("fun observeProtectedClose(")
        assertTrue(common.contains("ownedFlow()"))
        assertTrue(common.contains("clickExactSemanticOwned(n,it,edge)"))
        assertTrue(common.contains("if(mbridgeWait(warningNodes,warningNodes.map{ui.label(it)}))"))
        assertFalse(common.contains("ui.tap("))
        assertFalse(common.contains("clickSemanticSent("))
        assertTrue(driver.indexOf("if(commonMBridge){")<driver.indexOf("MBridgePlaybackPolicy.playableControl("))
        assertTrue(driver.contains("if(commonMBridgeOwnsWatch())return observeCommonMBridge"))
        val challenge=source("ChallengeBoost").substringAfter("override suspend fun close(): Boolean").substringBefore("override suspend fun receiptObserved")
        assertTrue(challenge.contains("shared==null||sharedLive?.invoke()==true"))
        assertTrue(challenge.indexOf("dispatchCommonMBridgeClose") in 0 until challenge.indexOf("ui.tap("))
        val standalone=source("DailyAdTask")
        assertTrue(standalone.contains("dispatchCommonMBridgeClose(n){false}")) // Idle debug observer never gets this action.
        assertTrue(standalone.substringAfter("override suspend fun close(): Boolean").trimStart().contains(
            "return common==MBridgePlaybackPolicy.CommonClose.SENT"))
        assertTrue(source("StartupFlow").contains("dispatchCommonMBridgeClose(n){thisSessionSawAd"))
    }

    @Test fun protectedEndCardEdgeIsUsedOnceEvenIfDeliveryIsNotConfirmed() {
        val edge=MBridgePlaybackPolicy.EndCardAction()
        assertFalse(edge.enter{false})
        assertFalse(edge.entered)
        var attempts=0
        fun platformReportsFalse():Boolean {
            if(!edge.enter{true})return false
            attempts++
            return false
        }
        assertFalse(platformReportsFalse())
        assertTrue(edge.entered)
        assertFalse(platformReportsFalse())
        assertEquals(1,attempts)
    }

    private val actual=listOf("Confirm to close?","You will not be rewarded after closing the window","Close it","Continue","28s left to be rewarded")
    @Test fun archivedMBridgeWarningOnlyAllowsTheExactNativeContinueAction(){
        val p=StartupPolicy.ANA;val a=MBridgePlaybackPolicy.REWARDED_PLAYER
        val id="$p:id/mbridge_video_common_alertview_cancel_button"
        fun exact(pkg:String=p,cls:String=a,view:String?=id,title:String="Continue",copy:List<String> = actual,
            canClick:Boolean=true)=MBridgePlaybackPolicy.exactWarningControl(pkg,cls,copy,view,"android.widget.Button",
                title,true,true,canClick)
        assertTrue(exact())
        assertFalse(exact(pkg="foreign.app"));assertFalse(exact(cls="com.google.android.gms.ads.AdActivity"))
        assertFalse(exact(view="$p:id/mbridge_video_common_alertview_confirm_button",title="Close it"))
        assertFalse(exact(view=null));assertFalse(exact(copy=listOf("Continue")))
        assertFalse(exact(copy=actual+"Continue"));assertFalse(exact(canClick=false))
    }
    @Test fun actualTwentyEightSecondCountdownBlocksEarlyX(){assertEquals(28,MBridgePlaybackPolicy.remaining(actual));assertTrue(MBridgePlaybackPolicy.mustWait(actual))}
    @Test fun onlyExactObservedWarningCanContinueSameAdTwice(){assertTrue(MBridgePlaybackPolicy.mayContinue(actual,0));assertTrue(MBridgePlaybackPolicy.mayContinue(actual,1));assertFalse(MBridgePlaybackPolicy.mayContinue(actual,2));assertFalse(MBridgePlaybackPolicy.mayContinue(listOf("Continue"),0))}
    @Test fun zeroTimerIsNotARewardButDoesNotBlockRealClose(){assertFalse(MBridgePlaybackPolicy.mustWait(listOf("0s left to be rewarded")));assertNull(MBridgePlaybackPolicy.remaining(listOf("Earn rewards today")))}
    @Test fun duplicatedOrMixedCountdownNodesStayConservative(){assertTrue(MBridgePlaybackPolicy.mustWait(listOf("28s left to be rewarded","28s left to be rewarded","0s left to be rewarded")))}
    private fun control(id:String="m-playable-skip",cls:String="android.widget.TextView",clickable:Boolean=true,left:Int=630,top:Int=30,w:Int=60,h:Int=60,labels:List<String> = emptyList())=
        MBridgePlaybackPolicy.playableControl(id,cls,clickable,left,top,w,h,720,1650,2f,labels)
    @Test fun actualPlayableNextAndCloseAreSmallTopRightSdkControls(){assertTrue(control());assertTrue(control(id="m-playable-close"))}
    @Test fun bareEndCardCloseHasNoPlayableGeometryFallback(){assertFalse(control(id="close",left=630,top=78,w=60,h=62))}
    @Test fun wholeInstallPageAndInfoOrUnclickableNodesAreExcluded(){assertFalse(control(id="m-playable-skip-page",left=0,top=0,w=720,h=1650));assertFalse(control(id="Install"));assertFalse(control(left=20));assertFalse(control(clickable=false));assertFalse(control(cls="android.widget.Image"))}
    @Test fun providerNativeHostOwnsBareCloseEvenWhenItsActivityEventIsStale(){
        val pkg=StartupPolicy.ANA
        val markers=setOf("close","$pkg:id/mbridge_reward_root_container","$pkg:id/mbridge_windwv_content_rl")
        assertTrue(MBridgePlaybackPolicy.ownsBareWebSubtype(pkg,"stale_activity",markers))
        assertFalse(MBridgePlaybackPolicy.ownsBareWebSubtype("another.app","stale_activity",markers))
        assertFalse(MBridgePlaybackPolicy.ownsBareWebSubtype(pkg,"stale_activity",setOf("close")))
        assertFalse(MBridgePlaybackPolicy.ownsBareWebSubtype(pkg,MBridgePlaybackPolicy.REWARDED_PLAYER,setOf("m-playable-skip")))
        assertFalse(control(id="close"))
        assertTrue(control(id="m-playable-close"))
    }
    @Test fun nov21ChineseCountdownBlocksEarlyX(){assertEquals(29,MBridgePlaybackPolicy.remaining(listOf("29s后即可获得奖励")));assertTrue(MBridgePlaybackPolicy.mustWait(listOf("29s后即可获得奖励")));assertFalse(MBridgePlaybackPolicy.mustWait(listOf("0s后即可获得奖励")))}
    @Test fun nov21ContinueIsAButtonAndCloseItNeverMatches(){
        val pre="us.ana_pocket.ANAPocket:id/"
        assertTrue(MBridgePlaybackPolicy.continueControl(pre+"mbridge_video_common_alertview_cancel_button","android.widget.Button","Continue",true))
        assertTrue(MBridgePlaybackPolicy.continueControl(null,"android.widget.TextView","Continue",true))
        assertFalse(MBridgePlaybackPolicy.continueControl(pre+"mbridge_video_common_alertview_confirm_button","android.widget.Button","Close it",true))
        assertFalse(MBridgePlaybackPolicy.continueControl(pre+"mbridge_video_common_alertview_confirm_button","android.widget.Button","Continue",true))
        assertFalse(MBridgePlaybackPolicy.continueControl(pre+"mbridge_video_common_alertview_cancel_button","android.widget.Button","Continue",false))
        val nov21=listOf("Confirm to close?","You will not be rewarded after closing the window","Close it","Continue")
        assertTrue(MBridgePlaybackPolicy.mustWait(nov21));assertTrue(MBridgePlaybackPolicy.mayContinue(nov21,0))}
    @Test fun rewardCountdownAndForfeitWarningStillOverridePlayableControl(){assertFalse(control(labels=listOf("28s left to be rewarded")));assertFalse(control(labels=actual))}
}
