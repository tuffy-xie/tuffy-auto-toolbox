package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
class FixedTomorrowAuditTest{
 private val fresh=FixedTomorrowAudit.Facts(true,true,10,null,false,true,false,null)
 @Test fun proofFromActualInitialRowAndLaterCorruption(){
  val day="2026-12-10";val key="walk";val start=1500L
  val b=OfficialChallengeBinding.reserve(OfficialChallengeIdentity(10,null,null),day,key,"child",1,start,"owner",0,null,true,start-1)
  val ad=org.json.JSONObject().put("runId","child").put("index",1).put("startedAt",start).put("initialJoin",true).put("officialBinding",b)
  val list=org.json.JSONArray().put(ad)
  val row=org.json.JSONObject().put("date",day).put("key",key).put("ads",list)
  assertEquals(FixedTomorrowAudit.Origin(10,null,false),FixedTomorrowAudit.origin(row))
  val receipt=org.json.JSONObject().put("source",OfficialChallengeBinding.SOURCE).put("missionId",10).put("participationId",123).put("observedAt",1508L)
  ad.put("confirmed",true).put("state",AdState.REWARD_CONFIRMED.name).put("officialReceiptIdentity",receipt).put("receiptObservedAt",1510L)
  assertEquals(FixedTomorrowAudit.Origin(10,123,false),FixedTomorrowAudit.origin(row))
  receipt.put("missionId",11)
  assertTrue(FixedTomorrowAudit.origin(row).conflict)
  receipt.put("missionId",10).put("source","wrong")
  assertTrue(FixedTomorrowAudit.origin(row).conflict)
  receipt.put("source",OfficialChallengeBinding.SOURCE)
  list.put(org.json.JSONObject(ad.toString()))
  assertTrue(FixedTomorrowAudit.origin(row).conflict)
 }
 @Test fun cleanOfficialNewAndOldPendingAreDifferent(){
  assertEquals(FixedTomorrowAudit.Kind.NEW_OFFICIAL_VIDEO_OPTION,FixedTomorrowAudit.classify(fresh))
  assertEquals(FixedTomorrowAudit.Kind.ORIGINAL_BOUND_NO_RESUME_PROOF,FixedTomorrowAudit.classify(fresh.copy(prior=true,boundMission=10)))
  assertEquals(FixedTomorrowAudit.Kind.UNKNOWN,FixedTomorrowAudit.classify(fresh.copy(prior=true)))
 }
 @Test fun originalReservationNeedsSameMissionPositiveParticipationAndOfficialTarget(){
  val a=fresh.copy(prior=true,boundMission=10,participant=20,officialReservedDay=true,boundParticipant=20)
  assertEquals(FixedTomorrowAudit.Kind.ORIGINAL_RESERVED,FixedTomorrowAudit.classify(a))
  assertEquals(FixedTomorrowAudit.Kind.UNKNOWN,FixedTomorrowAudit.classify(a.copy(boundMission=11)))
  assertEquals(FixedTomorrowAudit.Kind.UNKNOWN,FixedTomorrowAudit.classify(a.copy(targetDay=false)))
  assertNotEquals(FixedTomorrowAudit.Kind.ORIGINAL_RESERVED,FixedTomorrowAudit.classify(a.copy(participant=null)))
 }
 @Test fun prior123Current456IsNotAnOriginalReceipt(){
  val a=fresh.copy(prior=true,boundMission=10,participant=456,officialReservedDay=true,boundParticipant=123)
  assertEquals(FixedTomorrowAudit.Kind.UNKNOWN,FixedTomorrowAudit.classify(a))
  assertEquals(FixedTomorrowAudit.Kind.PAGE_RESERVED_UNATTRIBUTED,FixedTomorrowAudit.classify(a.copy(boundParticipant=null)))
  assertEquals(FixedTomorrowAudit.Kind.UNKNOWN,FixedTomorrowAudit.classify(a.copy(boundParticipant=456,conflict=true)))
 }
 @Test fun unreadableReservationStampIsNotNew(){
  assertTrue(FixedTomorrowAudit.unreadableReservation(listOf("参加予約日", "---"),null))
  assertFalse(FixedTomorrowAudit.unreadableReservation(listOf("動画"),null))
  assertFalse(FixedTomorrowAudit.unreadableReservation(listOf("参加予約日"),"2026-12-10"))
 }
 @Test fun plainTodayControlIsNeverTomorrowPermission(){
  assertEquals(FixedTomorrowAudit.Kind.UNKNOWN,FixedTomorrowAudit.classify(fresh.copy(videoOption=false)))
  assertEquals(FixedTomorrowAudit.Kind.UNKNOWN,FixedTomorrowAudit.classify(fresh.copy(participant=2)))
 }
}
