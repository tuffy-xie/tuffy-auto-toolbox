package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.UUID
class FixedSweepBookTest {
    private val p=FixedSweepPlan
    private fun cfg(g:String="A")=FixedSweepPlan.Config(FixedSweepPlan.Anchor(3,true),FixedSweepPlan.Anchor(720,true),g)
    private val d=LocalDate.parse("2026-12-09")
    @Test fun priorRefreshDoesNotConsumeCurrentTicketAndDuplicateDenied(){
        var raw:String?=null;val book=FixedSweepBook({raw},{raw=it},{UUID.randomUUID().toString()});val first=p.at(d,843)
        val arms=mutableMapOf<Long,String>()
        fun refresh(now:Long){book.refresh(cfg(),now,{arms[it.slot.at]=it.token},{_,_->})}
        refresh(first-60000);val id=arms.getValue(first);refresh(first+100)
        assertNotNull(book.consume(cfg(),first,id,first+120));assertNull(book.consume(cfg(),first,id,first+160))
        assertTrue(arms.containsKey(p.at(d,963)))
    }
    @Test fun reconfiguredAndOldTokensCannotReplay(){
        var raw:String?=null;val book=FixedSweepBook({raw},{raw=it},{UUID.randomUUID().toString()});val first=p.at(d,840)
        val arms=mutableMapOf<Long,String>();fun refresh(g:String){book.refresh(cfg(g),first-100,{arms[it.slot.at]=it.token},{_,_->})}
        refresh("A");val old=arms.getValue(first);refresh("B");refresh("C")
        assertNotEquals(old,arms.getValue(first));assertNull(book.consume(cfg("C"),first,old,first))
    }
    @Test fun rejectedPersistenceCannotArmOrAdmit(){
        var raw:String?=null;var failed=true;var arms=0
        val b=FixedSweepBook({raw},{if(failed)throw java.io.IOException();raw=it},{UUID.randomUUID().toString()})
        val at=p.at(d,840);var token=""
        try{b.refresh(cfg(),at-1,{arms++},{_,_->});fail()}catch(_:java.io.IOException){}
        assertEquals(0,arms);failed=false;b.refresh(cfg(),at-1,{if(it.slot.at==at)token=it.token},{_,_->})
        failed=true;try{b.consume(cfg(),at,token,at);fail()}catch(_:java.io.IOException){}
    }
}
