package com.anapocket.auto
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test
class GridReceiptLockTest{
    @Test fun realStoreAndLedgerMonitorsNeverInvertAndAStopBeforeCommitWritesNothing(){
        val hasStore=CountDownLatch(1);val readerGo=CountDownLatch(1);val attempting=CountDownLatch(1)
        val changed=AtomicBoolean(false);val wrote=AtomicBoolean(false);val finished=CountDownLatch(2)
        val r=Thread{try{synchronized(ChallengeStore){hasStore.countDown();readerGo.await(2,TimeUnit.SECONDS)
            synchronized(ReliableLedger){changed.set(true)}}}finally{finished.countDown()}}.also{it.isDaemon=true;it.start()}
        assertTrue(hasStore.await(2,TimeUnit.SECONDS))
        val w=Thread{try{attempting.countDown();ChallengeStore.scopedCommit({!changed.get()},{wrote.set(true)})}finally{finished.countDown()}}.also{it.isDaemon=true;it.start()}
        assertTrue(attempting.await(2,TimeUnit.SECONDS));readerGo.countDown();assertTrue(finished.await(2,TimeUnit.SECONDS));assertFalse(wrote.get())
        r.join(200);w.join(200)
        assertTrue(ChallengeStore.scopedCommit({true},{assertTrue(Thread.holdsLock(ChallengeStore));assertTrue(Thread.holdsLock(ReliableLedger));assertTrue(Thread.holdsLock(AccountSafetyStore))}))
    }
}
