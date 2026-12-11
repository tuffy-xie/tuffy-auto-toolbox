package com.anapocket.auto
import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import org.json.JSONObject

internal object FixedPlainJoin{
    private const val AREA="fixed_plain_native_enrolment_v1"
    private val pay=Regex("支払|消費|購入|残高|クーポン|課金|有料|ポイントを使|ポイント使用|動画|広告を見|予約|抽選|応募")
    private fun key(date:String,card:ChallengeCard)=DayReviewFacts.sha(date+"|"+card.key)
    fun held(c:Context,date:String,card:ChallengeCard):Boolean{
        val j=ReliableLedger.readForDisplay(c,AREA,date,"items"){null}?.let{JSONObject(it)}?:return false
        return FixedPlainGuard.blockKey(j,date,card)
    }
    internal fun independentEligible(c:AutoAccessibilityService,day:String):Boolean{
        if(DailyAggregatePass.protectsNativeInput(c,day))return false
        val rt=RoutineStore.read(c,day)?:return false
        return rt.optString("date")==day&&UnifiedSweepFacts.id(rt.optString("runId"),"RT")&&rt.optJSONObject("steps")?.optJSONObject("CHALLENGES")!=null&&
            OfficialAdStore.allResolved(c,day,readOnly=true)&&!ChallengeStore.blocksIndependentNavigation(c,day,readOnly=true)&&!MaxBoostCoordinator.hasPending(c,day,readOnly=true)
    }
    private fun oldClear(c:AutoAccessibilityService,day:String,card:ChallengeCard):Boolean{
        if(DailyAggregatePass.protectsNativeInput(c,day)||ChallengeStore.hasPending(c,day,readOnly=true)||FixedSweepEvidence.travelRow(c,day,card.key)!=null||
           LimitedVideoHold.active(c,day)||AccountSafetyStore.safeEpoch(c)==null)return false
        val login=LoginBonusStore.readForDisplay(c,day)
        if(login?.optString("state") in setOf("AD_OPENING","AD_PLAYING","UNCONFIRMED"))return false
        return !ChallengeStore.blocksIndependentNavigation(c,day,readOnly=true)&&!MaxBoostCoordinator.hasPending(c,day,readOnly=true)&&OfficialAdStore.allResolved(c,day,readOnly=true)
    }
    private data class Seen(val proof:FixedPlainPolicy.Before,val node:AccessibilityNodeInfo?,val seq:Long,val at:Long)
    /** One complete proof bound to one current native sheet. Unknown argument or multiple actions => no gesture. */
    private suspend fun seen(s:AutoAccessibilityService,e:AutomationEngine,u:Ui,c:ChallengeCard,day:String,live:()->Boolean):Seen?{
        val seq=s.fixedEventSeq.get();val w=ManualTomorrow.nativeShape(s,true)?:return null
        if(!live())return null
        val identity=u.officialChallengeIdentity()?:return null
        if(!live()||ManualTomorrow.nativeShape(s,true)!=w)return null
        val d=e.limitedDetail()
        val nodes=u.foregroundNodes().filter{it.windowId==w&&it.isVisibleToUser}
        val flags=nodes.filter{it.viewIdResourceName==StartupPolicy.ANA+":id/button_join"}
        val button=flags.singleOrNull()?.takeIf{it.isVisibleToUser&&it.isEnabled&&it.isClickable}
        val label=button?.let{u.label(it).trim()}.orEmpty()
        val title=d.title?.let{Cards.sameListTitle(it,c.title)&&Cards.fromTodayTitle(it)?.meters==c.meters}==true
        val period=TomorrowReservePolicy.day(d.period)==day
        // Includes the CTA subtree: a free-looking parent may hide a spend instruction in a child.
        val labels=nodes.map{u.label(it).trim()}
        val bad=labels.any{pay.containsMatchIn(it)||Regex("""[0-9０-９][0-9０-９,.，]*\s*(円|pt|ポイント)""",RegexOption.IGNORE_CASE).containsMatchIn(it)}
        if(seq!=s.fixedEventSeq.get()||!live()||ManualTomorrow.nativeShape(s,true)!=w)return null
        return Seen(FixedPlainPolicy.Before(day,c.key,identity.missionId,identity.participationId,w,title,period,d.attended,
            if(button!=null)flags.size else 0,label,d.boostPresent,bad),button,seq,android.os.SystemClock.elapsedRealtime())
    }
    internal suspend fun finishPrior(s:AutoAccessibilityService,e:AutomationEngine,day:String,d:FixedPlainGuard.Debt,live:()->Boolean):Boolean{
        fun allowed()=live()&&!DailyAggregatePass.protectsNativeInput(s,day)
        if(!allowed())return false
        val w=ManualTomorrow.nativeShape(s,true)?:return false
        if(!FixedPlainScene.matches(s,d,day,w))return false
        val ok=closeOwn(s,e,Ui(s),d.card,day,d.mission,::allowed){FixedPlainScene.matches(s,d,day,w)}
        if(ok)FixedPlainScene.clear();return ok
    }
    private suspend fun closeOwn(s:AutoAccessibilityService,e:AutomationEngine,u:Ui,c:ChallengeCard,day:String,mission:Long,live:()->Boolean,atDispatch:()->Boolean={true}):Boolean{
        if(!live()||!atDispatch()||mission<=0)return false
        val a=seen(s,e,u,c,day,live)?:return false
        if(a.proof.mission!=mission||!a.proof.titleMatches||!a.proof.periodMatches)return false
        val w=a.proof.window
        val close=u.foregroundNodes().singleOrNull{it.windowId==w&&it.viewIdResourceName==StartupPolicy.ANA+":id/close"&&it.isVisibleToUser&&it.isEnabled&&it.isClickable}?:return false
        if(!u.clickSemanticSent(close){live()&&atDispatch()&&s.fixedEventSeq.get()==a.seq&&ManualTomorrow.nativeShape(s,true)==w&&close.refresh()&&close.isVisibleToUser&&close.isEnabled&&close.isClickable})return false
        repeat(12){delay(150);if(!live())return false
            if(ManualTomorrow.navigationFrame(s)!=null&&e.fixedReturnedToday(c.cat))return true}
        return false
    }
    suspend fun one(s:AutoAccessibilityService,e:AutomationEngine,slot:FixedSweepPlan.Slot,c:ChallengeCard,live:()->Boolean):String{
        val day=slot.day;val h=key(day,c);val run=AutoAccessibilityService.currentRunId
        fun awake()=live()&&TokyoDate.of()==day&&AutoAccessibilityService.currentRunId==run&&UnifiedSweepFacts.id(run,"FX")&&
            !DailyAggregatePass.protectsNativeInput(s,day)
        if(!awake()||!oldClear(s,day,c)||held(s,day,c))return "plain_existing_or_original_pending"
        if(s.checkSelfPermission("android.permission.DUMP")!=android.content.pm.PackageManager.PERMISSION_GRANTED)return "plain_identity_permission_unavailable_no_open"
        fun browsing()=awake()&&(ManualTomorrow.navigationFrame(s)!=null||ManualTomorrow.nativeShape(s,true)!=null)
        if(!e.manualNative(::browsing){e.openChallenge(c)}||!awake())return "plain_detail_unavailable"
        val u=Ui(s)
        val a=seen(s,e,u,c,day,::awake)?:return "plain_sheet_unverified"
        if(!FixedPlainPolicy.permits(a.proof))return if(a.proof.titleMatches&&a.proof.periodMatches&&closeOwn(s,e,u,c,day,a.proof.mission,::awake))"plain_skip_clean" else "plain_noneligible_scene_preserved"
        delay(300)
        val z=seen(s,e,u,c,day,::awake)?:return "plain_sheet_changed"
        val node=z.node?:return "plain_no_control"
        if(!FixedPlainPolicy.same(a.proof,z.proof)||!oldClear(s,day,c))return "plain_source_changed"
        var finalNode:AccessibilityNodeInfo?=null;var thisArmed=false;var potentialDispatch=false
        val sent=FixedPlainDispatch.send(a.proof,{
            if(!awake()||ManualTomorrow.nativeShape(s,true)!=z.proof.window||!oldClear(s,day,c))false
            else ReliableLedger.mutate(s,AREA,day,"items"){old->
                    val j=old?:JSONObject()
                    val existing=j.keys().asSequence().mapNotNull{j.optJSONObject(it)}.filter{it.optString("state")=="armed_unknown"}.toList()
                    if(FixedPlainGuard.blockKey(j,day,c)||existing.size>=8||existing.any{it.optLong("mission")==z.proof.mission}||j.length()>=300||!awake())null
                    else j.put("open",h).put(h,JSONObject().put("mission",z.proof.mission).put("run",run).put("due",slot.at)
                        .put("at",System.currentTimeMillis()).put("state","armed_unknown").put("title",c.title).put("cat",c.cat.name).put("meters",c.meters))
                }.also{thisArmed=it!=null}!=null
        },{
            val end=seen(s,e,u,c,day,::awake)
            finalNode=end?.node
            end?.let{FixedPlainDispatch.Stamp(it.proof,it.seq,it.at)}
        },::awake,{s.fixedEventSeq.get()},{android.os.SystemClock.elapsedRealtime()}){guard->
            val key=finalNode
            if(key==null||!key.refresh()||!key.isVisibleToUser||!key.isEnabled||!key.isClickable||key.windowId!=z.proof.window)false
            else TravelSelection.reserve(s,c.cat){
                if(!guard())false else{potentialDispatch=true;u.clickSemanticSent(key){guard()&&ManualTomorrow.nativeShape(s,true)==z.proof.window&&guard()}}
            }==true
        }
        if(!sent){
            if(thisArmed&&!potentialDispatch)ReliableLedger.mutate(s,AREA,day,"items"){j->
                val row=j?.optJSONObject(h)?:return@mutate null
                if(row.optString("run")!=run||row.optLong("mission")!=z.proof.mission||row.optString("state")!="armed_unknown")null
                else {row.put("state","no_dispatch");if(j.optString("open")==h)j.remove("open");j}
            }
            return "plain_not_confirmed_no_repeat"
        }
        repeat(5){
            delay(550)
            if(!awake())return "plain_sent_unknown_no_repeat"
            val post=seen(s,e,u,c,day,::awake)?.proof
            if(post!=null&&FixedPlainPolicy.credited(a.proof,post.mission,post.participation,post.titleMatches&&post.periodMatches,post.attended)){
                val debt=FixedPlainGuard.Debt(h,a.proof.mission,run,c)
                val written=FixedPlainGuard.verifyOpen(s,e,day,debt,::awake)
                return if(!written)"plain_receipt_unwritten_no_repeat" else if(closeOwn(s,e,u,c,day,a.proof.mission,::awake))"plain_native_join_confirmed_list_restored_"+h.take(12) else "plain_native_join_confirmed_scene_preserved_"+h.take(12)
            }
        }
        val last=seen(s,e,u,c,day,::awake)
        if(last!=null&&last.proof.mission==a.proof.mission&&last.proof.window==a.proof.window&&last.proof.titleMatches&&last.proof.periodMatches)
            FixedPlainScene.remember(s,run,day,h,a.proof.mission,a.proof.window)
        return "plain_sent_unknown_no_repeat"
    }
}
