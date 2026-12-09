package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
class FixedCardCoverageTest{
    @Test fun optionalEvidenceFailureDoesNotPreventOrdinaryTransactionButCancellationDoes(){
        var original=0
        fun ordinary(capture:()->String){ FixedCardCoverage.optional(capture); original++ }
        ordinary{error("native diagnostics unavailable")}
        assertEquals(1,original)
        try {ordinary{throw kotlinx.coroutines.CancellationException("stopped")};fail("swallowed stop")}
        catch(expected:kotlinx.coroutines.CancellationException){assertEquals(1,original)}
    }
    @Test fun wholeDaySourceCrosswalkNeedsBothEndsAndSameOpenedCard(){
        val p=ReserveDay.Pass("2026-12-09","2026-12-10","TM123")
        val title="自転車で500m移動しよう！";val card=Cards.fromTitle(title)!!
        val fromList=TomorrowCard(card.cat,title,"2026/12/10まで")
        val key=FixedCardCoverage.key(p.target,card.cat,card,fromList.period)
        assertNotNull(key)
        assertEquals(FixedCardCoverage.nativeSheetKey(p,card,"明日から 2026/12/10",emptyList()),FixedCardCoverage.nativeSheetKey(p,card,"明日から",listOf("明日から","2026/12/10")))
        assertNull(FixedCardCoverage.nativeSheetKey(p,card,"明日から 2026/12/10 11:00",emptyList()))
        assertEquals(key,FixedCardCoverage.linkedListKey(p,card,fromList,"明日から 2026/12/10",emptyList()))
        assertEquals(key,FixedCardCoverage.linkedListKey(p,card,fromList,"明日から",listOf("明日から","2026/12/10")))
        assertNull(FixedCardCoverage.linkedListKey(p,card,fromList,"2026/12/10",emptyList()))
        assertNull(FixedCardCoverage.linkedListKey(p,card,fromList,"明日から 2026/12/11",emptyList()))
        assertNull(FixedCardCoverage.linkedListKey(p,card,fromList.copy(period="2026/12/10 12:00まで"),"明日から 2026/12/10",emptyList()))
        assertNull(FixedCardCoverage.linkedListKey(p,card,fromList.copy(title="Other"),"明日から 2026/12/10",emptyList()))
    }
    @Test fun identicalTitlesDifferentNativePeriodsCantShareOneReceipt(){
        val card=ChallengeCard(Cat.BIKE,"自転車で2km",2000,"自転車で2km")
        val a=FixedCardCoverage.key("2026-12-10",Cat.BIKE,card,"2026/12/10 9:00-11:00")
        val b=FixedCardCoverage.key("2026-12-10",Cat.BIKE,card,"2026/12/10 15:00-17:00")
        assertNotNull(a);assertNotNull(b);assertNotEquals(a,b);assertFalse(FixedCardCoverage.paired(listOf(a,b),listOf(a)))
        assertFalse(FixedCardCoverage.paired(listOf(a,a),listOf(a,a)));assertFalse(FixedCardCoverage.paired(listOf(null),listOf(null)))
        assertTrue(FixedCardCoverage.paired(listOf(a,b),listOf(b,a)))
    }
}
