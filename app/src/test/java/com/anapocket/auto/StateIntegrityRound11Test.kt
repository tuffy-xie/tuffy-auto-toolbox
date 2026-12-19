package com.anapocket.auto

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Codex review of B11 (5a93695), local synthetic states only. */
class StateIntegrityRound11Test {
    /** Codex B11: an unread date control is never tapped; only 「明日」 is switched, only 「今日」 is done. */
    @Test fun theWayBackNeverTapsAnUnreadDateControl(){
        assertEquals(TomorrowBackPolicy.UNREAD,TomorrowBackPolicy.of(emptyList()))
        assertEquals(TomorrowBackPolicy.UNREAD,TomorrowBackPolicy.of(listOf("")))
        assertEquals(TomorrowBackPolicy.SWITCH,TomorrowBackPolicy.of(listOf("明日")))
        assertEquals(TomorrowBackPolicy.DONE,TomorrowBackPolicy.of(listOf("今日")))
    }

    /** Codex B11: a safety hold, a newer run or an abort (each skips the way back) never leaves the pass complete. */
    @Test fun everySkipReasonOfTheWayBackMarksThePassUnfinished(){
        assertFalse(TomorrowLogPolicy.stopped(false,true,false,true,false,false))
        assertTrue(TomorrowLogPolicy.stopped(true,true,false,true,false,false))
        assertTrue(TomorrowLogPolicy.stopped(false,false,false,true,false,false))
        assertTrue(TomorrowLogPolicy.stopped(false,true,true,true,false,false))
        assertTrue(TomorrowLogPolicy.stopped(false,true,false,false,false,false))
        assertTrue(TomorrowLogPolicy.stopped(false,true,false,true,true,false))
        assertTrue(TomorrowLogPolicy.stopped(false,true,false,true,false,true))
    }

    /** Codex B11: the scheduler reads completion from the file on disk; unreadable, missing or broken means not complete. */
    @Test fun completionIsReadFromTheSavedFileOnly(){
        val day="2026-12-06"
        val done=JSONObject().put("run","TM1").put("complete",true).toString()
        val open=JSONObject().put("run","TM2").put("complete",false).toString()
        assertTrue(TomorrowLogPolicy.completeOnDisk(mapOf(day to done),day))
        assertFalse(TomorrowLogPolicy.completeOnDisk(mapOf(day to open),day))
        assertFalse(TomorrowLogPolicy.completeOnDisk(null,day))                 // backup present / unreadable
        assertFalse(TomorrowLogPolicy.completeOnDisk(emptyMap(),day))           // nothing saved
        assertFalse(TomorrowLogPolicy.completeOnDisk(mapOf(day to null),day))   // non-string value
        assertFalse(TomorrowLogPolicy.completeOnDisk(mapOf(day to "{broken"),day))
        assertFalse(TomorrowLogPolicy.completeOnDisk(mapOf("2026-12-05" to done),day)) // another day never counts
    }

    /** 12/19: 22:30 is skipped only for a complete pass that covered the categories and km limits set now. */
    @Test fun completionCountsOnlyForTheSameTravelRange(){
        val day="2026-12-19"
        fun s(walkKm:Int,bikeOn:Boolean)=AppSettings(catEnabled=Cat.values().associate{it.name to (it!=Cat.BIKE||bikeOn)},
            catKm=Cat.values().associate{it.name to (if(it==Cat.WALK)walkKm else it.defaultKm)})
        val noon=TomorrowLogPolicy.scope(s(5,true))
        val done=JSONObject().put("run","TM1").put("complete",true).put("scope",noon).toString()
        assertTrue(TomorrowLogPolicy.completeOnDisk(mapOf(day to done),day,noon))
        assertTrue(TomorrowLogPolicy.completeOnDisk(mapOf(day to done),day))                              // display: completion alone
        assertFalse(TomorrowLogPolicy.completeOnDisk(mapOf(day to done),day,TomorrowLogPolicy.scope(s(10,true))))  // limit raised
        assertFalse(TomorrowLogPolicy.completeOnDisk(mapOf(day to done),day,TomorrowLogPolicy.scope(s(5,false))))  // category changed
        // A pass saved before the range was recorded is not taken as complete for the skip (one more 22:30 read, never a skip).
        val old=JSONObject().put("run","TM0").put("complete",true).toString()
        assertFalse(TomorrowLogPolicy.completeOnDisk(mapOf(day to old),day,noon))
        // Long-distance categories are not part of the evening pass and do not change its range.
        assertEquals(noon,TomorrowLogPolicy.scope(s(5,true).copy(catEnabled=s(5,true).catEnabled+(Cat.FLIGHT.name to true))))
    }

    /** The disk parser the scheduler now relies on: a real prefs file round-trips, a DTD is refused. */
    @Test fun thePrefsFileParserReadsTheSavedEntry(){
        val v=JSONObject().put("complete",true).toString().replace("\"","&quot;")
        val xml="<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    <string name=\"2026-12-06\">$v</string>\n</map>\n"
        assertTrue(TomorrowLogPolicy.completeOnDisk(TomorrowHome.parsePrefsXml(xml),"2026-12-06"))
        assertNull(TomorrowHome.parsePrefsXml("<!DOCTYPE x><map/>"))
    }
}
