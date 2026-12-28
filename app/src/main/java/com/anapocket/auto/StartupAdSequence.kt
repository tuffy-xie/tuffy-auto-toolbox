package com.anapocket.auto
import kotlinx.coroutines.delay

data class StartupAdFrame(val ad:Boolean=false,val receipt:Boolean=false,val normal:Boolean=false,val login:Boolean=false,
    val close:Boolean=false,val store:Boolean=false,val part:AdPart?=null,val error:Boolean=false,val popup:Boolean=false,val manualRequired:Boolean=false,val advanceControl:Boolean=false,val cornerAdvance:Boolean=false,val challengeResume:Boolean=false)
data class StartupAdOutcome(val state:String,val reason:String="")
interface StartupAdPort {
    fun now():Long
    fun stopped():Boolean
    fun sameDate():Boolean
    suspend fun frame():StartupAdFrame
    suspend fun close()
    suspend fun dismissPopup():Boolean=false
    suspend fun diagnostic(reason:String) {}
    suspend fun observedAd()
    suspend fun confirmedReceipt() {}
    suspend fun pause(ms:Long){delay(ms)}
    /** Same stillness probe as the other ad flows; null when it cannot be read. */
    suspend fun stallKey():String?=null
    /** The single Back of the stall rule; true only when it was sent. */
    suspend fun stallBack():Boolean=false
}
/** Startup dismissal is navigation evidence only; a login reward needs a new official receipt after an observed ad. */
class StartupAdSequence(private val p:StartupAdPort){
    // 11/10 Ogury closed at 7 s and 11/12 closed at 35 s both forfeited the login bonus; 11/08 credited after ~70 s.
    companion object {
        const val REWARD_VIEW_MS=90_000L
        /**
         * 11/14 00:03: after the login video button was pressed no ad ever covered ANA; its home page stayed on screen
         * with the SDK activity flag set. Tuffy counted that as a playing ad, waited 90 s and pressed a control on the
         * home page. While ANA's own home is visible there is no ad, and after this long none is coming.
         */
        const val NEVER_OPENED_MS=45_000L
        const val NEVER_OPENED="login_ad_never_opened"
        const val CHALLENGE_RESUME="startup_challenge_resume_pending"
        /**
         * 12/18: the agreed stall rule, as in every other ad flow. 12/10 (Fyber) and 12/12 (AdMob) the login video showed no
         * close we could find and waited the full 300 s before the restart. Watched from 65 s of play, 30 s without
         * progress gives one Back; still in front 10 s later, the attempt ends and the existing restart takes over.
         */
        const val STALLED="startup_ad_stalled"
    }
    suspend fun run(requireReward:Boolean):StartupAdOutcome{
        val diagnostic=DiagnosticCapturePolicy()
        val start=p.now();var departed=false;var nativeClosed=0;var advanceClosed=0;var cornerClosed=0;var storeClosed=0;var lastClose=-100_000L
        var part:AdPart?=null;var returned:Long?=null;var stable=0;var popupCloses=0;var adSince:Long?=null;var idleSince:Long?=null
        var stallKey:String?=null;var quietSince=0L;var backAt:Long?=null
        while(p.now()-start<300_000L){
            if(p.stopped())return StartupAdOutcome("UNCONFIRMED","user_stopped")
            if(!p.sameDate())return StartupAdOutcome("UNCONFIRMED","phone_date_changed")
            val f=p.frame()
            if(f.manualRequired)return StartupAdOutcome("BLOCKED","account_safety_human_required")
            if(f.challengeResume)return StartupAdOutcome("UNCONFIRMED",CHALLENGE_RESUME)
            if(!f.receipt&&diagnostic.shouldCapture(p.now()-start,f.ad,!f.normal&&!f.receipt&&!f.close&&!f.popup))p.diagnostic("slow_or_unrecognized_startup_ad")
            if(f.error)return StartupAdOutcome("FAILED","official_login_or_startup_ad_error")
            if(f.popup){
                if(popupCloses>=6||!p.dismissPopup())return StartupAdOutcome("UNCONFIRMED","native_popup_not_dismissed")
                popupCloses++;p.pause(750);continue
            }
            // For the login video only: ANA's own home on screen is never the ad, whatever the SDK activity flag says.
            val adNow=f.ad&&!(requireReward&&f.normal)
            if(adNow&&!departed){departed=true;adSince=p.now();p.observedAd()}
            if(StartupPolicy.loginConfirmed(requireReward,departed,f.receipt,p.sameDate())){p.confirmedReceipt();return StartupAdOutcome("REWARD_CONFIRMED")}
            if(!requireReward&&!f.ad&&!f.store&&(f.normal||f.login)){
                if(++stable>=3)return StartupAdOutcome("DISMISSED")
            }else stable=0
            if(requireReward&&!departed&&!f.receipt&&!f.store&&(f.normal||f.login)){
                if(idleSince==null)idleSince=p.now()
                if(p.now()-idleSince!!>=NEVER_OPENED_MS)return StartupAdOutcome("UNCONFIRMED",NEVER_OPENED)
            }else idleSince=null
            if(requireReward&&departed&&!adNow&&(f.normal||f.login)&&!f.receipt){
                if(returned==null)returned=p.now()
                if(p.now()-returned!!>=12_000L)return StartupAdOutcome("UNCONFIRMED",if(f.login)"login_reward_not_confirmed_after_offer_return" else "login_reward_not_confirmed")
            }
            val next=f.part
            if(next!=null&&(part==null||next.total==part!!.total&&next.current>part!!.current)){
                if(part!=null)cornerClosed=0 // the first label read late is still the same part
                part=next;nativeClosed=0;advanceClosed=0;storeClosed=0
            }
            // 11/10: Ogury shows its close at once; tapping it 7 s in forfeited the login video bonus.
            // A reward video's own plain close waits until a full video could have played.
            val early=requireReward&&!f.store&&!f.advanceControl&&f.part==null&&adSince!=null&&p.now()-adSince!!<REWARD_VIEW_MS
            if(f.close&&(!requireReward||adNow||f.store)&&!early&&!f.login&&!f.receipt&&p.now()-lastClose>=2000L&&(if(f.store)storeClosed<2 else if(f.cornerAdvance)cornerClosed<3 else if(f.advanceControl)advanceClosed<3 else nativeClosed<3)){
                if(f.store)storeClosed++ else if(f.cornerAdvance)cornerClosed++ else if(f.advanceControl)advanceClosed++ else nativeClosed++
                lastClose=p.now();p.close()
            }else if(adNow&&!f.store&&!f.receipt&&adSince!=null&&p.now()-adSince!!>=OpaqueRecoveryPolicy.STALL_BACK_MIN_PLAY_MS){
                val sent=backAt
                if(sent!=null){
                    if(p.now()-sent>=10_000L)return StartupAdOutcome("UNCONFIRMED",STALLED)
                }else{
                    val key=p.stallKey()
                    if(key!=null&&key!=stallKey){stallKey=key;quietSince=p.now()}
                    if(key!=null&&p.now()-quietSince>=OpaqueRecoveryPolicy.STALL_QUIET_MS){backAt=p.now();p.stallBack()}
                }
            }
            p.pause(750)
        }
        return StartupAdOutcome("UNCONFIRMED","startup_ad_timeout_300s")
    }
}
