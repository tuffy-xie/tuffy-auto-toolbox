package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
import com.anapocket.auto.ChallengeScanPolicy.ScanNode

/** 12/03 00:08 WALK list end (fault CH63f2bdd0…challenge_navigation): only the ad card's video bar was a ProgressBar. */
class R4gScanAdProgressTest {
    private val p="us.ana_pocket.ANAPocket:id/"
    private val list=ScanNode("androidx.recyclerview.widget.RecyclerView",p+"list",0,409,720,1444)
    private val card10=ScanNode("android.widget.TextView",p+"text_name",270,432,680,526)
    private val adView=ScanNode("android.view.ViewGroup",p+"max_native_ad_view",0,966,720,1306)
    private val adBar=ScanNode("android.widget.ProgressBar",p+"mbridge_progress",40,1209,280,1213)

    @Test fun observedListEndWithAdVideoBarIsNotLoading(){
        assertFalse(ChallengeScanPolicy.listLoading(listOf(list,card10,adView,adBar)))
        // With loading false, the stopped list that no longer scrolls forward is a verified end.
        assertTrue(ChallengeScanPolicy.verifiedJoinableEnd(3,false,false,2,false))
    }
    @Test fun adSdkBarOutsideAdContainerIsStillAdPlayback(){
        assertFalse(ChallengeScanPolicy.listLoading(listOf(list,adBar)))
    }
    @Test fun unnamedBarInsideAdCardIsAdPlayback(){
        assertFalse(ChallengeScanPolicy.listLoading(listOf(list,adView,ScanNode("android.widget.ProgressBar",null,40,1209,280,1213))))
    }
    @Test fun anaListSpinnerStillKeepsScanOpen(){
        val spinner=ScanNode("android.widget.ProgressBar",null,330,1300,390,1360)
        assertTrue(ChallengeScanPolicy.listLoading(listOf(list,card10,spinner)))
        assertTrue(ChallengeScanPolicy.listLoading(listOf(list,adView,adBar,spinner)))
        assertTrue(ChallengeScanPolicy.listLoading(listOf(list,ScanNode("android.view.View",p+"loading",0,1300,720,1360))))
        assertFalse(ChallengeScanPolicy.verifiedJoinableEnd(3,false,true,2,false))
    }
    @Test fun barOnlyPartlyInsideAdCardStillCounts(){
        assertTrue(ChallengeScanPolicy.listLoading(listOf(adView,ScanNode("android.widget.ProgressBar",null,40,1280,280,1340))))
    }
    @Test fun containerIdsRecognised(){
        assertTrue(ChallengeScanPolicy.adContainer(p+"max_native_ad_view"))
        assertFalse(ChallengeScanPolicy.adContainer(p+"list"))
        assertFalse(ChallengeScanPolicy.adContainer(null))
    }
}
