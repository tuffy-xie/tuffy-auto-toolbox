package com.anapocket.auto

import kotlinx.coroutines.*
import android.os.SystemClock
import org.json.JSONObject

/** Only current, observed free task entries. An unknown page is evidence, never a successful reward. */
class CheckinController(private val ui:CheckinUi,private val store:CheckinStore,private val run:String,private val date:String) {
    private suspend fun frame():CheckinFrame {
        val f=ui.frame();val text=f.text
        if(Regex("アカウント.{0,12}(停止|制限)|ご利用を制限|本人確認が必要|画像に表示.{0,12}入力|私はロボットでは|追加認証が必要").containsMatchIn(text)){
            val e=ui.evidence(store,run,"human_required")
            currentCoroutineContext().ensureActive();check(ui.owns()){"UI_lease_expired_or_preempted"}
            mutate {
                store.hold("verification_or_account_warning")
                store.tasks().forEach{t->if(store.read(t,date)?.optString("state") !in setOf("SUCCESS","ALREADY_DONE"))store.update(t,run,CheckinState.NEEDS_USER_ACTION,"verification_or_account_warning",evidence=e,date=date)}
            }
            error("verification_or_account_warning")
        }
        return f
    }
    private fun done(task:String)=store.read(task,date)?.optString("state") in setOf("SUCCESS","ALREADY_DONE")
    private fun reserved(task:String)=store.read(task,date)?.optBoolean("reserved")==true
    private suspend fun set(task:String,state:CheckinState,why:String="",evidence:String="",asset:String="",amount:String?=null,confirmed:Boolean=false):JSONObject {
        return mutate {store.update(task,run,state,why,asset,amount,confirmed,evidence,date=date)}
    }
    private suspend fun <T:Any> mutate(block:()->T):T {
        currentCoroutineContext().ensureActive();check(ui.owns()){"UI_lease_expired_or_preempted"}
        return store.withActiveRun(run,block)?:throw CancellationException("checkin_run_replaced")
    }
    private suspend fun capture(label:String)=ui.evidence(store,run,label)
    private suspend fun captureFailure(label:String):String = try {capture(label)}
        catch(e:CancellationException){throw e}
        catch(_:Exception){currentCoroutineContext().ensureActive();check(ui.owns()){"UI_lease_expired_or_preempted"};""}
    // Review R3 (S1/I6): navigation targets too are taken only when exactly one line matches; two name nothing.
    private suspend fun target(f:CheckinFrame,pattern:Regex,filter:(CheckinLine)->Boolean={true}):Boolean {
        val all=f.lines.filter{pattern.containsMatchIn(it.text)&&filter(it)}
        val line=CheckinTargetPolicy.line(all){true}?:run{if(all.size>1)store.log(run,"CHECKIN_TARGET_AMBIGUOUS pattern=${pattern.pattern.take(40)} count=${all.size}");return false}
        return ui.click(f,line)
    }
    // ---- 12/23: finding the way back when a screen changed (rules in CheckinAdapt) ----
    private enum class Lost { NO, COVERED, ANY }
    private val used=HashMap<String,Int>()
    private var moves=0
    private fun crosses(f:CheckinFrame):List<CheckinLine> {
        val bmp=android.graphics.BitmapFactory.decodeByteArray(f.png,0,f.png.size)?:return emptyList()
        try{
            val w=bmp.width;val h=bmp.height;val px=IntArray(w*h);bmp.getPixels(px,0,w,0,0,w,h)
            for(i in px.indices){val c=px[i];px[i]=((c shr 16 and 255)*299+(c shr 8 and 255)*587+(c and 255)*114)/1000}
            return CheckinAdapt.crosses(px,w,h,f.lines)
        }finally{bmp.recycle()}
    }
    /** One step out of an unexpected page. False: nothing left to try (or a started draw must not be left). */
    private suspend fun jumpBack(label:String,f:CheckinFrame,mode:Lost):Boolean {
        if(mode==Lost.NO||moves>=16||!CheckinRetryPolicy.mayLeave(store.retryRows(date)))return false
        val m=CheckinAdapt.plan(f.lines,crosses(f),used,mode==Lost.COVERED)?:return false
        used[m.key]=(used[m.key]?:0)+1;moves++
        store.log(run,"ADAPT at=$label step=${m.kind} "+(m.target?.let{"x=${it.x} y=${it.y} "}?:"")+"page="+TikTokCheckinPolicy.missDigest(f.lines).take(300))
        capture("adapt_"+m.kind.name.lowercase())
        when(m.kind){
            CheckinAdapt.Kind.BACK->try{ui.back()}catch(e:TimeoutCancellationException){currentCoroutineContext().ensureActive();ui.launch(true)}
                catch(e:IllegalStateException){check(ui.owns()){"UI_lease_expired_or_preempted"};ui.launch(true)}
            CheckinAdapt.Kind.RELAUNCH->{ui.launch(true);delay(3000)}
            else->ui.click(f,m.target!!)
        }
        delay(1200);return true
    }
    private suspend fun submitNative(task:String,label:String,legacy:Boolean=false):Boolean {
        repeat(6){attempt->
            if(store.read(task,date)?.optString("phase")=="START_SUBMITTED")return false
            // Review R3: a submitting control is one control (two places carrying the label name none).
            val fresh=frame();val control=ui.nativeControl(label)
            // 12/18, 12/19 and 12/16: スタート itself pulses, so its pixels never held still. From the fourth try the same single
            // control read twice at the same place is enough; the press is still sent only once.
            val steady=attempt>=3&&control!=null&&ui.nativeControl(label)?.let{Math.abs(it.x-control.x)<=4&&Math.abs(it.y-control.y)<=4}==true
            if(control!=null&&ui.click(fresh,control,steady){mutate {store.submitted(task,run,date,legacy,preflightVerified=true)}})return true
            if(store.read(task,date)?.optString("phase")=="START_SUBMITTED")return false
            delay(500) // Retry only preflight; a submitted opportunity is never tapped again.
        }
        return false
    }
    private fun already(text:String)=CheckinReceiptPolicy.alreadyDone(text,text.contains("ご利用ガイド")||Regex("STEP\\s*[0-9]").containsMatchIn(text))
    private fun paid(text:String)=Regex("有料|購入が必要|支払い|決済|円以上.{0,10}(購入|注文)|クレジットカード.{0,10}登録").containsMatchIn(text)
    suspend fun execute(){
        if(store.hold().isNotBlank())return
        try{
            awaitFrame("app_content",35_000,Lost.ANY){f->when(ui.app){
                CheckinApp.RAKUTEN->Regex("楽天|PointClub|ログイン|ザクザク|もらう|ピックアップ").containsMatchIn(f.text)
                CheckinApp.TIKTOK->TikTokCheckinPolicy.loaded(f.lines)
                CheckinApp.PEPUP->SimpleCheckinPolicy.pepupHome(f.text)
                CheckinApp.ANAMILE->SimpleCheckinPolicy.milesHome(f.text)||SimpleCheckinPolicy.milesPage(f.text)
                else->Regex("いきなり|ダーツ|肉マネー|ホーム|ログイン|クーポン").containsMatchIn(f.text)}}
        }catch(e:IllegalStateException){
            val row=store.read("darts",date)
            val unsubmitted=row?.optString("phase")=="ENTRY_RESERVED"||store.mayLocateUnissuedDartsStart(date)
            if(e.message!="app_content_load_timeout"||ui.app!=CheckinApp.STEAK||!unsubmitted||
                ui.nativeLabel("スタート")==null||!CheckinReceiptPolicy.boundDartsStartPage(ui.nativeText(),true))throw e
            capture("unissued_game_blank_resume_before_normal_back")
            ui.back() // Observed blank retained game; no Start had been dispatched. Never resets a submitted game.
            awaitFrame("unissued_game_home_recovered",20_000){it.text.contains("ホーム")&&it.text.contains("肉")}
        }
        if(ui.app==CheckinApp.RAKUTEN){
            val liveBonus=reserved("bonus")&&!done("bonus")&&ui.nativeLabel("今日のボーナスくじ")!=null
            if(liveBonus){
                task("bonus"){rakutenBonus(true)}
                if(!done("bonus")&&store.read("bonus",date)?.optString("failureReason")!="bonus_official_loading_error_after_submission")return
            }
            val submitted=listOf("lottery1","lottery2").firstOrNull{task->val row=store.read(task,date)
                CheckinLotteryReview.mayReview(row?.optBoolean("reserved")==true,row?.optString("phase").orEmpty(),
                    row?.optString("state").orEmpty(),row?.optString("businessDate").orEmpty(),date)}
            if(submitted!=null&&ui.nativeLabel(CheckinLotteryReview.TITLE)!=null){
                task(submitted){reviewSubmittedLottery(submitted)}
                if(!done(submitted))return // Unknown submitted scenes are never reopened or submitted again.
            }
            val pickupLive=ui.nativeLabel("今日のピックアップ")!=null
            if(pickupLive)task("pickup"){rakutenPickup(true)}
            val pending=if(done("lottery1"))"lottery2" else "lottery1"
            val old=store.read(pending,date)
            val live=reserved(pending)&&!done(pending)&&old?.optString("phase")!="START_SUBMITTED"&&ui.nativeText().contains("楽天PointClubアプリラッキーくじ")
            if(live)task(pending){rakutenLottery(true)}
            task("points"){rakutenPoints()}
            if(!live&&store.hold().isBlank())task("lottery1"){rakutenLottery()}
            if(done("lottery1")&&!done("lottery2")&&store.hold().isBlank())task("lottery2"){rakutenLottery()}
            if(!pickupLive&&store.hold().isBlank())task("pickup"){rakutenPickup()}
            if(store.hold().isBlank())task("bonus"){rakutenBonus()}
        }else if(ui.app==CheckinApp.TIKTOK)tiktok()
        else if(ui.app==CheckinApp.PEPUP)task(SimpleCheckinPolicy.PEPUP_TASK){pepup()}
        else if(ui.app==CheckinApp.ANAMILE){task(SimpleCheckinPolicy.MILES_TASK){milesChallenge()};task(SimpleCheckinPolicy.MILES_WEEKLY){milesWeekly()}}
        else task("darts"){when(store.steakGame()){
            SteakGame.DARTS->steak()
            SteakGame.SLOT->steakSlot()
            // Auto (user 12/03): a day already entered is reviewed with the game the official page last proved.
            SteakGame.AUTO->if(reserved("darts")&&store.steakGameSeen()==SteakGame.DARTS)steak() else steakSlot(auto=true)
        }}
        store.tasks().forEach{if(store.read(it,date)?.optString("state")=="RUNNING")set(it,CheckinState.UNCONFIRMED,"controller_finished_without_receipt")}
    }
    /** Pep Up (user 12/20): only the home 「ポイント獲得する」; greyed out on a day without steps, which is not a failure. */
    private suspend fun pepup(){
        val task=SimpleCheckinPolicy.PEPUP_TASK
        set(task,CheckinState.RUNNING)
        val home=awaitFrame("pepup_home",30_000,Lost.ANY){SimpleCheckinPolicy.pepupButton(it.lines,screenHeight)!=null}
        val steps=SimpleCheckinPolicy.yesterdaySteps(home.lines)
        store.log(run,"PEPUP yesterdaySteps="+steps)
        if(SimpleCheckinPolicy.pepupReceipt(home.text)){set(task,CheckinState.ALREADY_DONE,"official_already_received",capture("pepup_already"));return}
        if(steps==0){set(task,CheckinState.BLOCKED,SimpleCheckinPolicy.PEPUP_NO_STEPS,capture("pepup_no_steps"));return}
        val button=SimpleCheckinPolicy.pepupButton(home.lines,screenHeight)?:error("pepup_button_not_found")
        check(ui.click(home,button)){"pepup_button_moved"}
        store.log(run,"PEPUP button_tapped")
        val until=SystemClock.elapsedRealtime()+40_000;var unchanged=0
        while(SystemClock.elapsedRealtime()<until){
            delay(1500);val f=frame()
            if(SimpleCheckinPolicy.pepupReceipt(f.text)){set(task,CheckinState.SUCCESS,"official_receipt",capture("pepup_receipt"),"Pepポイント");return}
            // 12/21: the button opens 「ふれんどウォーク」; its 「ごほうびをほりほりする」 is what pays (popup 「3pepポイントGET!!」).
            if(SimpleCheckinPolicy.walkButton(f.lines,screenHeight)!=null){pepupDig(task);return}
            // Still the same home with the same button: the press did nothing (greyed out, no steps).
            val same=SimpleCheckinPolicy.pepupButton(f.lines,screenHeight)?.let{kotlin.math.abs(it.y-button.y)<30}==true&&SimpleCheckinPolicy.samePage(home.lines,f.lines)
            unchanged=if(same)unchanged+1 else 0
            if(unchanged>=4){set(task,CheckinState.BLOCKED,SimpleCheckinPolicy.PEPUP_NO_STEPS,capture("pepup_button_inactive"));return}
        }
        set(task,CheckinState.UNCONFIRMED,"pepup_after_tap_page_not_recognised",capture("pepup_after_tap"))
    }
    /** Blue (pressable) or grey (done today) 「ごほうびをほりほりする」: the button face beside its text decides. */
    private fun walkActive(f:CheckinFrame,b:CheckinLine):Boolean {
        val bmp=android.graphics.BitmapFactory.decodeByteArray(f.png,0,f.png.size)?:return false
        try{return SimpleCheckinPolicy.colouredFace({x,y->if(x<0||y<0||x>=bmp.width||y>=bmp.height)null else bmp.getPixel(x,y)},b)}finally{bmp.recycle()}
    }
    private suspend fun pepupDig(task:String){
        delay(1500) // the web page draws its button colour a moment after the text
        var f=frame();val b=SimpleCheckinPolicy.walkButton(f.lines,screenHeight)?:error("pepup_walk_button_moved")
        if(!walkActive(f,b)){set(task,CheckinState.ALREADY_DONE,"walk_dig_button_grey",capture("pepup_walk_done"));return}
        capture("pepup_walk_page")
        check(ui.click(f,b)){"pepup_walk_button_moved"}
        store.log(run,"PEPUP dig_tapped")
        val until=SystemClock.elapsedRealtime()+20_000
        while(SystemClock.elapsedRealtime()<until){
            delay(1200);f=frame()
            if(SimpleCheckinPolicy.walkReceipt(f.text)){val amt=SimpleCheckinPolicy.walkAmount(f.text)
                set(task,CheckinState.SUCCESS,"official_dig_get",capture("pepup_dig_receipt"),"Pepポイント",amt,amt!=null);return}
            val now=SimpleCheckinPolicy.walkButton(f.lines,screenHeight)
            if(now!=null&&!walkActive(f,now)){set(task,CheckinState.SUCCESS,"dig_button_grey_after_tap",capture("pepup_dig_done"),"Pepポイント");return}
        }
        set(task,CheckinState.UNCONFIRMED,"dig_result_not_seen",capture("pepup_dig_unconfirmed"))
    }
    /** ANA Mileage Club (user 12/20): opening 「Miles Challenge」 is the daily check-in; nothing on that page is pressed. */
    private suspend fun milesChallenge(){
        val task=SimpleCheckinPolicy.MILES_TASK
        set(task,CheckinState.RUNNING)
        openMilesPage()
        delay(2000) // let the day's stamp register before the proof
        set(task,CheckinState.SUCCESS,"miles_challenge_opened_access_ticket",capture("miles_challenge_page"),"抽選券","1")
    }
    private suspend fun openMilesPage(){
        if(SimpleCheckinPolicy.milesPage(frame().text))return
        val home=awaitFrame("miles_home",30_000,Lost.ANY){SimpleCheckinPolicy.milesEntry(it.lines,screenHeight)!=null}
        check(ui.click(home,SimpleCheckinPolicy.milesEntry(home.lines,screenHeight)!!)){"miles_entry_moved"}
        awaitFrame("miles_page",30_000,Lost.COVERED){SimpleCheckinPolicy.milesPage(it.text)}
    }
    /** Weekly quizzes (user 12/20): open each 「挑戦する」, press any answer (right or wrong both pay), come back. */
    private suspend fun milesWeekly(){
        val task=SimpleCheckinPolicy.MILES_WEEKLY
        set(task,CheckinState.RUNNING)
        var answered=0;var seenDone=false;var proof=""
        openMilesPage() // the daily visit may already be done (resume, manual rerun): the page is opened here too
        val until=SystemClock.elapsedRealtime()+150_000
        while(SystemClock.elapsedRealtime()<until&&answered<8){
            var page=awaitFrame("miles_weekly_page",20_000,Lost.COVERED){SimpleCheckinPolicy.milesPage(it.text)}
            var button=SimpleCheckinPolicy.quizButton(page.lines,screenHeight);var scrolls=0
            while(button==null&&scrolls<4){
                if(SimpleCheckinPolicy.quizDone(page.text))seenDone=true
                ui.swipe((screenHeight*.80).toInt(),(screenHeight*.35).toInt(),600);page=frame()
                button=SimpleCheckinPolicy.quizButton(page.lines,screenHeight);scrolls++
            }
            if(SimpleCheckinPolicy.quizDone(page.text))seenDone=true
            if(button==null)break
            check(ui.click(page,button)){"miles_quiz_button_moved"}
            store.log(run,"MILES_QUIZ open n="+(answered+1))
            // 12/21 09:55: question 2 was read while its page was still loading (no options yet) and the run stopped there.
            val quiz=awaitFrame("miles_quiz_page",20_000){!SimpleCheckinPolicy.samePage(page.lines,it.lines)&&
                (SimpleCheckinPolicy.quizOptions(it.lines,screenHeight).isNotEmpty()||SimpleCheckinPolicy.quizResult(it.text))}
            capture("miles_quiz_question_"+(answered+1))
            var result=SimpleCheckinPolicy.quizResult(quiz.text)&&!SimpleCheckinPolicy.milesPage(quiz.text)
            for(option in SimpleCheckinPolicy.quizOptions(quiz.lines,screenHeight).take(4)){
                if(result)break
                val now=frame();val line=now.lines.firstOrNull{it.text==option.text&&kotlin.math.abs(it.y-option.y)<40}?:continue
                if(!ui.click(now,line))continue
                store.log(run,"MILES_QUIZ answer_tapped")
                var f=frame()
                repeat(8){
                    if(result)return@repeat
                    SimpleCheckinPolicy.quizSubmit(f.lines)?.let{ui.click(f,it)}
                    delay(1000);f=frame()
                    result=SimpleCheckinPolicy.quizResult(f.text)
                }
            }
            if(!result){
                set(task,if(answered>0)CheckinState.SUCCESS else CheckinState.UNCONFIRMED,if(answered>0)"weekly_quiz_answered_$answered,next_not_recognised" else "miles_quiz_answer_not_recognised",capture("miles_quiz_unrecognised"),"抽選券",if(answered>0)(answered*10).toString() else null)
                milesReturn();return
            }
            answered++;proof=capture("miles_quiz_result_$answered")
            if(!milesReturn()){set(task,CheckinState.SUCCESS,"weekly_quiz_answered_$answered,return_not_recognised",proof,"抽選券",(answered*10).toString());return}
        }
        when{
            answered>0->set(task,CheckinState.SUCCESS,"weekly_quiz_answered_$answered",proof,"抽選券",(answered*10).toString())
            seenDone->set(task,CheckinState.ALREADY_DONE,"weekly_quiz_already_challenged",capture("miles_weekly_done"))
            else->set(task,CheckinState.BLOCKED,"weekly_quiz_none_open",capture("miles_weekly_none"))
        }
    }
    /** Back to the Miles Challenge page after a quiz: a close/back label first, then the system Back. */
    private suspend fun milesReturn():Boolean {
        repeat(4){
            delay(1200);val f=frame()
            if(SimpleCheckinPolicy.milesPage(f.text)&&!SimpleCheckinPolicy.quizResult(f.text))return true
            val close=SimpleCheckinPolicy.quizClose(f.lines)
            if(close!=null)ui.click(f,close) else runCatching{ui.back()}.onFailure{if(it is CancellationException)throw it;return false}
        }
        return SimpleCheckinPolicy.milesPage(frame().text)
    }
    /** [lost]: what may be tried when the wanted page does not come (nothing, only uncover it, or any way back to it). */
    private suspend fun awaitFrame(label:String,timeout:Long=45_000,lost:Lost=Lost.NO,predicate:suspend(CheckinFrame)->Boolean):CheckinFrame {
        val began=SystemClock.elapsedRealtime();var until=began+timeout
        var since=began;var still=began;var last:CheckinFrame?=null
        while(SystemClock.elapsedRealtime()<until){
            val f=frame();if(predicate(f)){used.clear();return f}
            if(lost!=Lost.NO){
                val now=SystemClock.elapsedRealtime()
                if(last?.let{CheckinAdapt.same(it.lines,f.lines)}!=true)still=now
                last=f
                // An empty page is probably still loading and gets longer.
                val wait=now-since
                if(if(f.lines.size<4)wait>=20_000 else wait>=8_000&&now-still>=5_000||wait>=14_000){
                    if(jumpBack(label,f,lost))until=minOf(began+timeout+60_000,maxOf(until,SystemClock.elapsedRealtime()+15_000))
                    since=SystemClock.elapsedRealtime();still=since;last=null
                }
            }
            delay(650)
        }
        capture(label+"_load_timeout");error(label+"_load_timeout")
    }
    private suspend fun task(task:String,block:suspend()->Unit){
        if(store.hold().isNotBlank())return
        if(done(task)&&!(task=="lottery1"&&!done("lottery2")))return
        try{withTimeout(180_000){block()}}
        catch(e:CheckinPerceptionUnavailable){throw e}
        catch(e:TimeoutCancellationException){currentCoroutineContext().ensureActive();check(ui.owns()){"UI_lease_expired_or_preempted"};set(task,if(reserved(task))CheckinState.UNCONFIRMED else CheckinState.BLOCKED,"task_timeout",captureFailure(task+"_timeout"))}
        catch(e:CancellationException){throw e}
        catch(e:Exception){
            currentCoroutineContext().ensureActive();check(ui.owns()){"UI_lease_expired_or_preempted"}
            val why=e.message?.take(160).orEmpty()
            if(why in setOf("login_required","member_login_required")){
                val proof=captureFailure("login_required")
                mutate {
                    store.hold("login_required")
                    store.tasks().forEach{t->if(!done(t))store.update(t,run,CheckinState.NEEDS_USER_ACTION,"login_required",evidence=proof,date=date)}
                }
                return
            }
            val r=store.read(task,date)
            if(r?.optString("state") !in setOf("SUCCESS","ALREADY_DONE","NEEDS_USER_ACTION"))set(task,if(reserved(task))CheckinState.UNCONFIRMED else CheckinState.BLOCKED,why,captureFailure(task+"_blocked"))
        }
    }
    private suspend fun reviewSubmittedLottery(task:String){
        val until=SystemClock.elapsedRealtime()+45_000
        var pageSeen=0
        while(SystemClock.elapsedRealtime()<until){
            val f=frame()
            if(ui.nativeLabel(CheckinLotteryReview.TITLE)==null)break
            if(CheckinLotteryReview.resultPage(ui.webView().first)){
                if(++pageSeen>=CheckinLotteryReview.RESULT_PAGE_POLLS){
                    val proof=capture("lottery_late_result_page_"+task)
                    set(task,CheckinState.SUCCESS,"draw_completed_official_result_page_amount_not_read",proof,"楽天ポイント",null,false)
                    return
                }
            }else pageSeen=0
            val result=CheckinLotteryReview.explicitResult(f.lines,ui.nativeLabel("start")!=null)
            if(result!=null){
                val proof=capture("lottery_late_result_"+task)
                val lost=result=="LOST"
                val amount=if(lost)"0" else CheckinReceiptPolicy.rewardAmount(f.lines,"ポイント")
                set(task,CheckinState.SUCCESS,if(lost)"draw_completed_no_prize" else "draw_completed_credit_due_later",proof,"楽天ポイント",amount,false)
                return
            }
            delay(900)
        }
        set(task,CheckinState.UNCONFIRMED,"submitted_lottery_result_not_proved_no_replay",capture("lottery_submitted_readonly_review"))
    }
    private suspend fun earn():CheckinFrame {
        var until=SystemClock.elapsedRealtime()+45_000;val latest=until+60_000
        var lostSince=SystemClock.elapsedRealtime()
        while(SystemClock.elapsedRealtime()<until){
            if(ui.node("iv_view_later")){delay(500);continue}
            // A selected bottom-navigation item need not be clickable. Read the current
            // official cards first instead of sending Back from the already-open earn tab.
            if(ui.hasNativeNode("nav_home")){
                val current=frame()
                if(CheckinReceiptPolicy.pointsEntry(current.lines)!=null&&CheckinReceiptPolicy.lotteryEntry(current.lines)!=null)return current
                if(ui.node("nav_earn"))return awaitFrame("earn",45_000,Lost.ANY){CheckinReceiptPolicy.pointsEntry(it.lines)!=null&&CheckinReceiptPolicy.lotteryEntry(it.lines)!=null}
                delay(500);continue
            }
            if(ui.node("close_button")||ui.node("reward_sps_header_close")||ui.node("reward_sps_portal_header_close")||ui.node("btn_web_close")){
                store.log(run,"EARN_RETURN observed_close_control=true");delay(900);continue
            }
            // A missing node can be a timed-out query, not proof that Back is safe.
            // 12/20: 「情報を取得できませんでした・再読み込みする」 stood here for all four tasks. After ten seconds without any known
            // control the page is left step by step; never while a started draw is still open (jumpBack refuses that).
            if(SystemClock.elapsedRealtime()-lostSince>10_000){
                if(jumpBack("earn",frame(),Lost.ANY))until=minOf(latest,maxOf(until,SystemClock.elapsedRealtime()+20_000))
                lostSince=SystemClock.elapsedRealtime()
            }
            delay(600)
        }
        val f=frame();if(f.text.contains("ログイン")||f.text.contains("サインイン"))error("login_required")
        error("earn_entry_unavailable")
    }
    private suspend fun rakutenPoints(){
        if(done("points"))return
        set("points",CheckinState.RUNNING)
        earn()
        val home=awaitFrame("daily_points_status",45_000,Lost.COVERED){CheckinReceiptPolicy.pointsStatusReady(it.lines)}
        if(CheckinReceiptPolicy.pointsDone(home.lines)){set("points",CheckinState.ALREADY_DONE,evidence=capture("points_official_already_done"));return}
        if(reserved("points")){set("points",CheckinState.UNCONFIRMED,"prior_points_submission_home_review_no_replay",capture("points_home_review"));return}
        val entry=CheckinReceiptPolicy.pointsEntry(home.lines)?:error("real_daily_points_card_not_found")
        check(ui.click(home,entry)){"daily_points_card_changed"}
        var f=awaitFrame("points_offer",45_000,Lost.COVERED){it.text.contains("楽天SPS")&&Regex("[+＋]\\s*1\\s*ポイント").containsMatchIn(ui.nativeText())};val initial=capture("points_offer")
        if(already(f.text)){set("points",CheckinState.ALREADY_DONE,evidence=initial);return}
        if(reserved("points")){set("points",CheckinState.UNCONFIRMED,"previous_submission_needs_official_reconciliation",initial);return}
        check(!f.text.contains("ご利用ガイド")&&!f.text.contains("STEP")){"guide_is_not_reward"}
        check(Regex("[+＋]\\s*1\\s*ポイント").containsMatchIn(ui.nativeText())){"current_sps_free_offer_missing"}
        check(mutate {store.reserve("points",run,date)}){"already_reserved"}
        check(ui.node("sps_osusume_card_view"){mutate {store.submitted("points",run,date,preflightVerified=true)}}){"sps_offer_node_changed"}
        val until=SystemClock.elapsedRealtime()+90_000
        while(SystemClock.elapsedRealtime()<until){
            delay(1200);f=frame()
            if(ui.hasNativeNode("engage_done_view")&&ui.nativeLabel("済")!=null){
                val engaged=capture("points_native_engagement_done")
                check(ui.node("close_button")){"completed_sps_close_control_missing"}
                earn()
                val daily=awaitFrame("engagement_daily_status"){CheckinReceiptPolicy.pointsStatusReady(it.lines)}
                val proof=capture("engagement_daily_status")
                set("points",if(CheckinReceiptPolicy.pointsDone(daily.lines))CheckinState.SUCCESS else CheckinState.UNCONFIRMED,
                    "official_engagement_done_daily_card_review_credit_not_confirmed",engaged+";"+proof)
                return
            }
            val guide=f.text.contains("ご利用ガイド")||f.text.contains("STEP")
            if(CheckinReceiptPolicy.realReceipt(true,guide,true,f.text)&&Regex("(?<![0-9])1\\s*ポイント(?:を)?(?:ゲット|獲得)").containsMatchIn(f.text)){
                val e=capture("points_receipt")
                val planned=f.text.contains("獲得予定")
                val backHome=earn()
                val dailyDone=CheckinReceiptPolicy.pointsDone(backHome.lines)
                val official=capture("points_daily_status")
                set("points",if(dailyDone)CheckinState.SUCCESS else CheckinState.UNCONFIRMED,if(!dailyDone)"point_receipt_seen_daily_mission_not_confirmed" else if(planned)"official_earned_pending_credit" else "official_point_receipt",e+";"+official,"楽天ポイント","1",false)
                return
            }
            if(already(f.text)){set("points",CheckinState.ALREADY_DONE,evidence=capture("points_done"));return}
        }
        set("points",CheckinState.UNCONFIRMED,"no_fresh_official_point_receipt",capture("points_unconfirmed"))
    }
    private suspend fun rakutenLottery(resumeLive:Boolean=false){
        val task=RakutenLotteryPolicy.next(done("lottery1"),reserved("lottery1"),store.read("lottery1",date)?.optString("phase").orEmpty(),done("lottery2"))?:return
        val old=store.read(task,date)
        val legacy=old?.optString("failureReason")=="official_remaining_chances_not_readable"&&old.optString("phase").isBlank()
        if(!resumeLive){
            val home=earn()
            if(CheckinReceiptPolicy.cardDone(home.lines,CheckinReceiptPolicy.lotteryEntry(home.lines)))set("garagara_daily",CheckinState.ALREADY_DONE,"official_daily_card_done_draw_count_not_inferred",capture("garagara_daily_done"))
            val sameUnsubmittedEntry=reserved(task)&&old?.optString("phase")=="ENTRY_RESERVED"
            if(reserved(task)&&!sameUnsubmittedEntry){set(task,CheckinState.UNCONFIRMED,"reserved_lottery_readonly_home_review_no_reopen",capture("lottery_review_home"));return}
            val entry=CheckinReceiptPolicy.lotteryEntry(home.lines)?:error("current_lottery_card_not_found")
            if(!sameUnsubmittedEntry)check(mutate {store.reserve(task,run,date)}){"lottery_already_reserved"}
            else store.log(run,"LOTTERY_REVIEW sameEntry=true startHadNotBeenSubmitted=true")
            check(ui.click(home,entry)){"lottery_card_changed"}
        }else check(reserved(task)&&(old?.optString("phase")=="ENTRY_RESERVED"||legacy)){"live_reserved_entry_not_safe_to_submit"}
        var f=awaitFrame("lottery",45_000,Lost.COVERED){next->already(next.text)||Regex("(?:残り|あと)\\s*0\\s*回").containsMatchIn(next.text)||ui.nativeLabel("start")!=null}
        f=frame() // Native readiness can appear after the OCR snapshot; use a fresh actual image.
        check(f.text.replace(Regex("\\s"),"").contains("楽天PointClubアプリラッキーくじ")){"visible_lottery_header_not_confirmed"}
        val rules=ui.nativeText()
        val evidence=capture("lottery_ready")
        if(already(f.text)||Regex("(?:残り|あと)\\s*0\\s*回").containsMatchIn(f.text)){
            listOf("lottery1","lottery2").forEach{if(!done(it))set(it,CheckinState.ALREADY_DONE,"official_no_chance",evidence)};return
        }
        check(rules.contains("楽天PointClubアプリラッキーくじ")&&rules.contains("1日に2回のみ")){"current_official_lottery_rules_missing"}
        check(!paid(f.text)){"free_lottery_eligibility_not_confirmed"}
        // Current official page exposes an available Start control, but no numeric remaining count.
        // Do not invent a remaining value from the campaign maximum. Process this bound opportunity only.
        store.log(run,"LOTTERY availableStart=true officialRemaining=NOT_DISPLAYED officialMax=2 resumeSameEntry="+resumeLive)
        // 11/02 and 11/12: Start was tapped while the page's loading panda (panda_load) was still shown; the tap was
        // dropped (Start stayed on screen, no result for 45 s) and the draw could not be repeated. Wait for it to go.
        val loadUntil=SystemClock.elapsedRealtime()+12_000
        while(ui.nativeLabel("panda_load")!=null&&SystemClock.elapsedRealtime()<loadUntil)delay(500)
        store.log(run,"LOTTERY loadingGone="+(ui.nativeLabel("panda_load")==null))
        ui.nativeLabel("start")?:error("official_start_control_missing")
        set(task,CheckinState.RUNNING,"same_reserved_opportunity")
        check(submitNative(task,"start",legacy)){"lottery_start_changed_before_dispatch"}
        val before=f.text
        var result:CheckinFrame?=null
        var until=SystemClock.elapsedRealtime()+45_000
        var reviewCloses=0
        var pageSeen=0
        while(result==null&&pageSeen<CheckinLotteryReview.RESULT_PAGE_POLLS&&SystemClock.elapsedRealtime()<until){
            delay(900)
            val (ids,labels)=ui.webView()
            if(RakutenReviewModalPolicy.mayClose(ids,labels,reviewCloses)){
                reviewCloses++;pageSeen=0;capture("lottery_review_modal")
                if(ui.webNode(RakutenReviewModalPolicy.CLOSE_ID)){store.log(run,"LOTTERY review_modal_closed=$reviewCloses");until=maxOf(until,SystemClock.elapsedRealtime()+15_000)}
                continue
            }
            val next=frame()
            if(already(next.text)){set(task,CheckinState.ALREADY_DONE,"official_already_participated",capture("lottery_no_chance"));return}
            val fresh=next.lines.any{Regex("当選|当たり|あたり|はずれ|ハズレ|残念|参加賞").containsMatchIn(it.text)&&!before.contains(it.text)}
            if(fresh&&CheckinReceiptPolicy.realReceipt(true,false,true,next.text))result=next
            else if(CheckinLotteryReview.resultPage(ids))pageSeen++ else pageSeen=0
        }
        if(result==null&&pageSeen>=CheckinLotteryReview.RESULT_PAGE_POLLS){
            val proof=capture("lottery_result_page_"+task)
            store.log(run,"LOTTERY official_result_page=winpage amount=NOT_READ")
            set(task,CheckinState.SUCCESS,"draw_completed_official_result_page_amount_not_read",proof,"楽天ポイント",null,false)
            if(task=="lottery1"&&!done("lottery2"))set("lottery2",CheckinState.UNCONFIRMED,"second_chance_needs_official_current_control",proof)
            return
        }
        val receipt=result?:run{set(task,CheckinState.UNCONFIRMED,"lottery_result_missing",capture("lottery_unknown"));return}
        val proof=capture("lottery_result_"+task)
        val lost=Regex("はずれ|ハズレ|残念").containsMatchIn(receipt.text)
        val amount=CheckinReceiptPolicy.rewardAmount(receipt.lines,"ポイント")
        set(task,CheckinState.SUCCESS,if(lost)"draw_completed_no_prize" else "draw_completed_credit_due_later",proof,"楽天ポイント",if(lost)"0" else amount,false)
        if(task=="lottery1"&&!done("lottery2"))set("lottery2",CheckinState.UNCONFIRMED,"second_chance_needs_official_current_control",proof)
    }
    private suspend fun rakutenPickup(resumeLive:Boolean=false){
        if(done("pickup"))return
        if(!resumeLive){
            val home=earn()
            val anchor=CheckinReceiptPolicy.pickupEntry(home.lines)?:error("pickup_card_not_found")
            if(CheckinReceiptPolicy.cardDone(home.lines,anchor)){set("pickup",CheckinState.ALREADY_DONE,"official_pickup_card_done",capture("pickup_already_done"));return}
            // The browsing page may be reopened to reconcile its official remaining count.
            // The durable per-progress fences below prohibit replaying an uncertain choice.
            if(!reserved("pickup"))check(mutate {store.reserve("pickup",run,date)}){"pickup_already_reserved"}
            check(ui.click(home,anchor)){"pickup_card_changed"}
        }else if(!reserved("pickup"))check(mutate {store.reserve("pickup",run,date)}){"pickup_live_reservation_failed"}
        var f=awaitFrame("pickup"){it.text.contains("今日のピックアップ")}
        // Browse only. Never open the offer, install an app, register or buy its advertised service.
        if(f.text.replace(Regex("\\s"),"").contains("さっそく探す")){
            check(target(f,Regex("さっそく\\s*探す"))){"pickup_intro_changed"};delay(700)
        }
        val until=SystemClock.elapsedRealtime()+110_000
        while(SystemClock.elapsedRealtime()<until){
            f=awaitFrame("pickup_current_progress",20_000){it.text.contains("今日のピックアップ")&&(CheckinReceiptPolicy.pickupRemaining(it.text)!=null||CheckinReceiptPolicy.pickupEnd(it.text))}
            check(f.text.contains("今日のピックアップ")){"pickup_foreground_header_changed"}
            val remaining=CheckinReceiptPolicy.pickupRemaining(ui.nativeText())?:CheckinReceiptPolicy.pickupRemaining(f.text)
            if(remaining==null||remaining==0){
                val proof=capture("pickup_last_page")
                // The end of the browsing stack is not itself a credited reward or official completion.
                if(CheckinReceiptPolicy.pickupEnd(f.text)){
                    if(!ui.node("btn_web_close"))ui.back()
                    earn()
                    awaitFrame("pickup_daily_status"){CheckinReceiptPolicy.cardDone(it.lines,CheckinReceiptPolicy.pickupEntry(it.lines))}
                    set("pickup",CheckinState.SUCCESS,"official_pickup_card_done_no_points_inferred",proof+";"+capture("pickup_daily_done"));return
                }
                set("pickup",CheckinState.UNCONFIRMED,"pickup_progress_or_result_not_recognized",proof);return
            }
            // Review R3: the PR 次へ and the neutral skip are pressed only when exactly one is on screen.
            val nexts=f.lines.filter{it.text.replace(Regex("\\s"),"")=="次へ"}
            check(nexts.size<=1){"pickup_next_ambiguous"}
            val next=nexts.singleOrNull()
            if(next!=null&&f.text.contains("おトクな情報をチェック")&&f.text.contains("PR")){
                check(mutate {store.pickupNext(run,date,remaining)}){"pickup_pr_next_uncertain_no_replay"}
                check(ui.click(f,next)){"pickup_pr_next_changed"}
                awaitFrame("pickup_pr_departure",20_000){!it.text.contains("おトクな情報をチェック")}
                continue
            }
            f=awaitFrame("pickup_neutral_control",12_000){it.lines.any{l->l.text.replace(Regex("\\s"),"").contains("そこまで")}}
            val skip=CheckinTargetPolicy.line(f.lines){it.text.replace(Regex("\\s"),"").contains("そこまで")}?:error("pickup_neutral_control_ambiguous")
            check(mutate {store.pickupStep(run,date,remaining)}){"pickup_same_progress_must_be_reconciled_not_reclicked"}
            check(ui.click(f,skip)){"pickup_skip_changed_after_reservation"}
            awaitFrame("pickup_progress",15_000){next->val n=CheckinReceiptPolicy.pickupRemaining(ui.nativeText())?:CheckinReceiptPolicy.pickupRemaining(next.text);n==null||n<remaining}
        }
        set("pickup",CheckinState.UNCONFIRMED,"pickup_bounded_timeout",capture("pickup_timeout"))
    }
    private suspend fun rakutenBonus(resumeLive:Boolean=false){
        if(done("bonus"))return
        val initial=store.read("bonus",date)
        if(resumeLive&&initial?.optString("phase")=="ENTRY_RESERVED"&&initial.optString("entryRunId")!=run){
            capture("unsubmitted_bonus_entry_refresh_after_controller_restart")
            check(ui.node("btn_web_close")){"stale_unsubmitted_bonus_close_unavailable"}
            // Refresh only an entry for which Start has never been submitted. An old
            // WebView can retain an expired session; a submitted draw is never restarted.
            rakutenBonus(false);return
        }
        if(!resumeLive){
        var home=earn()
        fun cards(f:CheckinFrame)=Triple(CheckinReceiptPolicy.pointsDone(f.lines),
            CheckinReceiptPolicy.cardDone(f.lines,CheckinReceiptPolicy.lotteryEntry(f.lines)),
            CheckinReceiptPolicy.cardDone(f.lines,CheckinReceiptPolicy.pickupEntry(f.lines)))
        // The card art appears before the 達成 labels under it; a freshly opened app needs a moment.
        val statusUntil=SystemClock.elapsedRealtime()+15_000
        while(cards(home).toList().any{!it}&&SystemClock.elapsedRealtime()<statusUntil){delay(1000);home=frame()}
        val (points,lottery,pickup)=cards(home)
        if(lottery)set("garagara_daily",CheckinState.ALREADY_DONE,"official_daily_card_done_draw_count_not_inferred",capture("bonus_daily_prerequisites"))
        // 11/10-11/12: the 1ポイントミッション card read 達成 after the visit although the local task was BLOCKED
        // (no +1 offer loaded), and the bonus then stopped on bonus_official_prerequisite_records_missing.
        // Rakuten's own 達成 mark is the record; it is copied, nothing is tapped and no point is inferred.
        if(points&&!done("points"))set("points",CheckinState.ALREADY_DONE,"official_daily_card_done_points_not_inferred",capture("bonus_points_card_done"))
        if(pickup&&!done("pickup"))set("pickup",CheckinState.ALREADY_DONE,"official_pickup_card_done",capture("bonus_pickup_card_done"))
        val old=store.read("bonus",date)
        if(CheckinBonusPolicy.drawnToday(home.lines)){
            when(CheckinBonusPolicy.drawnState(reserved("bonus"),old?.optString("phase").orEmpty())){
                CheckinState.SUCCESS->{set("bonus",CheckinState.SUCCESS,"bonus_official_drawn_marker_after_submitted_draw",capture("bonus_official_drawn_marker"),"楽天ポイント",null,false);return}
                CheckinState.ALREADY_DONE->{set("bonus",CheckinState.ALREADY_DONE,"bonus_official_drawn_marker",capture("bonus_official_drawn_marker"));return}
                else->{}
            }
        }
        val decision=CheckinBonusPolicy.entry(points&&lottery&&pickup,reserved("bonus"),old?.optString("phase").orEmpty())
        if(decision==CheckinBonusPolicy.Entry.BLOCKED){set("bonus",CheckinState.BLOCKED,"three_official_daily_cards_not_all_done",capture("bonus_not_yet_eligible"));return}
        if(decision==CheckinBonusPolicy.Entry.KEEP_UNCONFIRMED){set("bonus",CheckinState.UNCONFIRMED,"prior_bonus_submission_review_no_replay",capture("bonus_review"));return}
        val entry=CheckinReceiptPolicy.bonusEntry(home.lines)?:error("bonus_current_entry_missing")
        if(decision==CheckinBonusPolicy.Entry.REVIEW_SUBMITTED)store.log(run,"BONUS_REVIEW reopen_submitted_draw_read_only no_start")
        else if(!reserved("bonus"))check(mutate {store.reserve("bonus",run,date)}){"bonus_already_reserved"}
        check(ui.click(home,entry)){"bonus_entry_changed"}
        }
        awaitFrame("bonus_page",45_000,Lost.COVERED){ui.nativeLabel("今日のボーナスくじ")!=null}
        check(listOf("points","pickup","garagara_daily").all{done(it)}){"bonus_official_prerequisite_records_missing"}
        if(store.read("bonus",date)?.optString("phase")=="ENTRY_RESERVED"){
            val f=frame();val text=ui.nativeText().replace(Regex("\\s"),"")
            check(text.contains("下記3つを達成することで")&&text.contains("抽選を毎日楽しめます")&&!paid(f.text)){"bonus_current_free_daily_rules_not_verified"}
            if(already(f.text)){set("bonus",CheckinState.ALREADY_DONE,evidence=capture("bonus_official_already_done"));return}
            capture("bonus_verified_free_start")
            check(submitNative("bonus","スタート")){"bonus_start_changed_before_dispatch"}
        }
        check(store.read("bonus",date)?.optString("phase")=="START_SUBMITTED"){"bonus_not_bound_to_submitted_opportunity"}
        val until=SystemClock.elapsedRealtime()+45_000
        while(SystemClock.elapsedRealtime()<until){
            val f=frame();check(ui.nativeLabel("今日のボーナスくじ")!=null){"bonus_result_header_changed"}
            if(CheckinBonusPolicy.loadingError(f.text)){
                set("bonus",CheckinState.UNCONFIRMED,"bonus_official_loading_error_after_submission",capture("bonus_official_loading_error_no_replay"));return
            }
            // Review R3: presence is read as before; only a single ストップ control may be pressed.
            val stopSeen=ui.nativeLabel("ストップ")
            val stop=if(stopSeen!=null)ui.nativeControl("ストップ") else null
            val row=store.read("bonus",date)
            if(CheckinBonusPolicy.stopReady(f.text,row?.optString("phase")=="START_SUBMITTED",stop!=null,row?.optBoolean("stopSubmitted")==true)){
                if(ui.click(f,stop!!){mutate{store.submitBonusStop(run,date)}}){delay(900);continue}
            }
            val result=CheckinBonusPolicy.outcome(f.lines,ui.nativeLabel("スタート")!=null||stopSeen!=null)
            if(result!=null){
                val lost=result=="LOST"
                set("bonus",CheckinState.SUCCESS,if(lost)"bonus_draw_completed_no_prize" else "bonus_draw_completed_credit_due_next_day",
                    capture("bonus_official_result"),"楽天ポイント",if(lost)"0" else CheckinReceiptPolicy.rewardAmount(CheckinBonusPolicy.aboveFooter(f.lines),"ポイント"),false)
                return
            }
            if(already(f.text)){set("bonus",CheckinState.ALREADY_DONE,evidence=capture("bonus_official_already_done"));return}
            delay(900)
        }
        set("bonus",CheckinState.UNCONFIRMED,"bonus_submitted_result_not_yet_proved_no_replay",capture("bonus_submitted_current_scene"))
    }
    private suspend fun steak(){
        if(done("darts"))return
        val previouslyReserved=reserved("darts")
        var prior=store.read("darts",date)
        val locateUnissued=store.mayLocateUnissuedDartsStart(date)
        if(!previouslyReserved){
            var home=frame();val height=ui.svc.resources.displayMetrics.heightPixels
            if(home.lines.none{it.text.trim()=="ホーム"&&it.top>height*.85}&&store.olderTaskExists("darts",date)&&
                Regex("ダーツ|肉マネー|クーポン").containsMatchIn(home.text)){
                capture("prior_date_game_navigation_only_today_not_submitted")
                ui.back() // Leave the old page; every previous-date record remains intact.
                home=awaitFrame("steak_home_after_prior_date"){it.lines.any{l->l.text.trim()=="ホーム"&&l.top>height*.85}||it.text.contains("ログイン")}
            }
            target(home,Regex("^ホーム$")){it.top>height*.85}
        }
        if(previouslyReserved&&prior?.optString("phase")=="START_SUBMITTED"){
            val startReady=ui.nativeLabel("スタート")!=null&&CheckinReceiptPolicy.boundDartsStartPage(ui.nativeText(),true)
            if(mutate {store.reconcileUnissuedDartsStart(run,date,startReady)})prior=store.read("darts",date)
        }
        if(previouslyReserved&&prior?.optString("phase")=="START_SUBMITTED"&&!locateUnissued){
            val current=awaitFrame("darts_existing_scene",35_000){CheckinOcr.dartPull(it.png,it.lines)!=null||CheckinReceiptPolicy.realReceipt(true,false,true,it.text)||already(it.text)||it.text.contains("ホーム")||it.text.contains("ログイン")}
            val arrowReady=current.text.contains("ダーツ")&&CheckinOcr.dartPull(current.png,current.lines)!=null
            mutate {store.reconcileUnissuedDartsPull(run,date,arrowReady)}
            if(arrowReady||CheckinReceiptPolicy.realReceipt(true,false,true,current.text)){set("darts",CheckinState.RUNNING);dartsResult(current);return}
        }
        set("darts",CheckinState.RUNNING)
        val liveEntry=previouslyReserved&&prior?.optString("phase")=="ENTRY_RESERVED"&&CheckinReceiptPolicy.boundDartsStartPage(ui.nativeText(),true)
        if(previouslyReserved&&!liveEntry&&!locateUnissued){
            val f=frame();val e=capture("darts_readonly_review")
            if(already(f.text)&&f.text.contains("ダーツ"))set("darts",CheckinState.ALREADY_DONE,evidence=e)
            else set("darts",CheckinState.UNCONFIRMED,"prior_darts_submission_no_reopen",e)
            return
        }
        // Stays well inside the task's 180 s: entry, start page and result together.
        val deadline=SystemClock.elapsedRealtime()+75_000
        // The carousel is watched first (its banner may come back); then the page is scrolled to the fixed banner.
        val carouselUntil=SystemClock.elapsedRealtime()+6_000
        var scrolls=0
        var selected=liveEntry
        while(SystemClock.elapsedRealtime()<deadline&&!selected){
            val f=frame()
            if(Regex("ログインしてください|会員登録・ログイン|ログインする").containsMatchIn(f.text))error("member_login_required")
            val height=ui.svc.resources.displayMetrics.heightPixels
            val banner=f.lines.filter{it.top<height*.33&&it.top>height*.07}
            val carousel=if(CheckinReceiptPolicy.dartsEntryCandidate(banner.joinToString(" "){it.text}))
                banner.firstOrNull{it.text.contains("毎日")||it.text.contains("ダーツ")} else null
            val line=carousel?:CheckinReceiptPolicy.homeDartsEntry(f.lines,height)
            if(line!=null){
                val e=capture(if(carousel!=null)"darts_banner" else "darts_home_banner")
                // Pixel revalidation may reject an animating carousel or a page still scrolling. That is safe to retry before entry.
                val fresh=ui.png()
                if(CheckinOcr.stable(f.png,fresh,line)){
                    val reviewing=reserved("darts")
                    // Review H14-N1: the entry is reserved inside the click's own pre-dispatch step, after its fresh
                    // stability check, so a target that moved leaves no reservation behind for a tap that was never sent.
                    // Review R2: the same gate as the TikTok presses; a stale frame reserves nothing. The entry is navigation
                    // only (START has its own START_SUBMITTED guard), so a review run marks nothing submitted here.
                    // Review R3: wired through CheckinPressPolicy.press, the same code the JVM tests run.
                    val p=CheckinPressPolicy.press("darts_entry",{g->ui.click(f,line,beforeDispatch=g)},{SystemClock.elapsedRealtime()-f.capturedAt},
                        {reviewing||mutate {store.reserve("darts",run,date)}},{true},{reserved("darts")},{store.log(run,it)})
                    check(p.gate!=CheckinPressGate.ALREADY_RESERVED){"darts_already_reserved"}
                    if(p.sent){selected=true;store.log(run,"DARTS_ENTRY evidence=$e review=$reviewing scrolls=$scrolls")}
                }
            }
            if(selected)break
            if(line==null&&SystemClock.elapsedRealtime()>carouselUntil&&scrolls<CheckinReceiptPolicy.DARTS_HOME_SCROLLS){
                ui.swipe((height*.62).toInt(),(height*.40).toInt(),450);scrolls++
            }else delay(600)
        }
        check(selected){"free_darts_carousel_entry_not_stable"}
        dartsStartPage()
    }
    /** After a darts entry was tapped: its own free start page, START once, then the result. */
    private suspend fun dartsStartPage(){
        var f=awaitFrame("darts_start"){already(it.text)||CheckinReceiptPolicy.boundDartsStartPage(ui.nativeText(),true)};val e=capture("darts_page")
        if(already(f.text)){set("darts",CheckinState.ALREADY_DONE,evidence=e);return}
        if(store.mayLocateUnissuedDartsStart(date)){
            check(ui.nativeLabel("スタート")!=null&&mutate {store.reconcileUnissuedDartsStart(run,date,true)}){"unissued_darts_start_page_not_verified"}
        }
        if(paid(f.text))error("paid_or_ineligible_game")
        check(CheckinReceiptPolicy.boundDartsStartPage(ui.nativeText(),true)){"current_free_darts_rules_not_confirmed"}
        // Prior UNCONFIRMED runs can inspect official results, but may never submit again.
        check(ui.nativeLabel("スタート")!=null){"darts_start_control_not_recognized"}
        check(submitNative("darts","スタート")){"darts_start_changed_before_dispatch"}
        dartsResult()
    }
    // ---- いきなり！ステーキ 12月 いきなりスロット (free, 1日1回); the darts flow above stays for when the game switches back ----
    private fun slotStopSamples(f:CheckinFrame,stops:List<CheckinLine>):List<List<Int>> {
        val bmp=android.graphics.BitmapFactory.decodeByteArray(f.png,0,f.png.size)?:return stops.map{emptyList()}
        try{
            val w=bmp.width;val h=bmp.height
            fun px(x:Int,y:Int)=if(x<0||y<0||x>=w||y>=h)0 else bmp.getPixel(x,y)
            // Button face beside the label (the face is wider than the text), never the label pixels themselves.
            return stops.map{s->listOf(px(s.left-12,s.y),px(s.right+12,s.y),px(s.left-12,s.y-8),px(s.right+12,s.y+8))}
        }finally{bmp.recycle()}
    }
    private fun slotFallbackStops(f:CheckinFrame,y:Int):List<CheckinLine> {
        val w=ui.svc.resources.displayMetrics.widthPixels
        return SteakSlotPolicy.STOP_X.map{fx->val x=Math.round(w*fx).toInt();CheckinLine("STOP",x-40,y-18,x+40,y+18)}
    }
    private suspend fun steakSlot(auto:Boolean=false){
        if(done("darts"))return
        val prior=store.read("darts",date)
        val height=ui.svc.resources.displayMetrics.heightPixels
        if(reserved("darts")&&prior?.optString("phase")=="START_SUBMITTED"){
            set("darts",CheckinState.RUNNING)
            val f=frame()
            // A started slot is never started again; only a live reel row or result of that same game is finished here.
            if(SteakSlotPolicy.result(f.text)!=null||SteakSlotPolicy.stopButtons(f.lines).isNotEmpty()){slotStops(f,null);return}
            set("darts",CheckinState.UNCONFIRMED,"prior_slot_start_no_replay",capture("slot_readonly_review"));return
        }
        var home=frame()
        // 12/23: a notice over the home page, or any other page of the app, is left before the banner is looked for.
        for(i in 0 until 7){
            if(home.lines.any{it.text.trim()=="ホーム"&&it.top>height*.85}||SteakSlotPolicy.startPage(home.text)||SteakSlotPolicy.alreadyUsed(home.text)||
                SteakSlotPolicy.result(home.text)!=null||home.text.contains("ログイン")||i>=3&&!jumpBack("steak_home",home,Lost.ANY))break // three plain re-reads first
            delay(1500);home=frame()
        }
        if(home.lines.none{it.text.trim()=="ホーム"&&it.top>height*.85}){
            if(SteakSlotPolicy.startPage(home.text)||SteakSlotPolicy.alreadyUsed(home.text)||SteakSlotPolicy.result(home.text)!=null){
                capture("slot_unsubmitted_page_left");ui.back()
                home=awaitFrame("steak_home_after_slot_page"){it.lines.any{l->l.text.trim()=="ホーム"&&l.top>height*.85}||it.text.contains("ログイン")}
            }
        }
        target(home,Regex("^ホーム$")){it.top>height*.85}
        set("darts",CheckinState.RUNNING)
        delay(1500)
        // The page behind the banner; the banner itself is only navigation, so it may be pressed again (START never is).
        var pressed=false
        suspend fun opened(f:CheckinFrame)=pressed&&auto&&SteakSlotPolicy.freeGamePage(f.lines)||SteakSlotPolicy.alreadyUsed(f.text)||SteakSlotPolicy.startButton(f.lines)!=null||SteakSlotPolicy.result(f.text)!=null||
            (auto&&(already(f.text)||CheckinReceiptPolicy.boundDartsStartPage(ui.nativeText(),true)))
        var page:CheckinFrame?=null
        for(pass in 0 until SteakSlotPolicy.ENTRY_PASSES){
            if(pass>0){store.log(run,"SLOT_ENTRY_AGAIN pass=$pass pressed=$pressed");jumpBack("steak_entry",frame(),Lost.COVERED);repeat(6){ui.swipe((height*.30).toInt(),(height*.66).toInt(),300)}}
            var scrolls=0;var tries=0
            var sent=false
            while(!sent&&page==null){
                val f=frame()
                if(opened(f)){page=f;break}
                if(Regex("ログインしてください|会員登録・ログイン|ログインする").containsMatchIn(f.text))error("member_login_required")
                val entry=if(auto)SteakSlotPolicy.autoEntry(f.lines,height)?:(if(pass==SteakSlotPolicy.ENTRY_PASSES-1)SteakSlotPolicy.anyGameEntry(f.lines,height)?.let{SteakEntry(SteakGame.SLOT,it)} else null) else SteakSlotPolicy.homeEntry(f.lines,height)?.let{SteakEntry(SteakGame.SLOT,it)}
                // The carousel at the top changes slides by itself; the fixed slot banner further down is taken first.
                val line=entry?.line?.takeIf{entry.game!=SteakGame.SLOT||it.y>height*.33||scrolls>0||pass==SteakSlotPolicy.ENTRY_PASSES-1}
                if(line!=null&&tries<5){
                    tries++
                    val e=capture("slot_home_banner")
                    val reviewing=reserved("darts")
                    // Entry is navigation only (START carries its own START_SUBMITTED mark); a moved banner reserves nothing.
                    val p=CheckinPressPolicy.press("slot_entry",{g->ui.click(f,line,beforeDispatch=g)},{SystemClock.elapsedRealtime()-f.capturedAt},
                        {reviewing||mutate {store.reserve("darts",run,date)}},{true},{reserved("darts")},{store.log(run,it)})
                    check(p.gate!=CheckinPressGate.ALREADY_RESERVED){"slot_already_reserved"}
                    if(p.sent){sent=true;pressed=true;store.log(run,"SLOT_ENTRY evidence=$e review=$reviewing scrolls=$scrolls y=${line.y} auto=$auto banner=${entry.game}")}
                    else delay(600)
                    continue
                }
                if(scrolls>=CheckinReceiptPolicy.DARTS_HOME_SCROLLS)break
                ui.swipe((height*.62).toInt(),(height*.40).toInt(),450);scrolls++
            }
            val until=SystemClock.elapsedRealtime()+15_000
            while(sent&&page==null&&SystemClock.elapsedRealtime()<until){val f=frame();if(opened(f))page=f else delay(650)}
            if(page!=null)break
        }
        val f=page?:error(if(pressed)"slot_start_load_timeout" else if(auto)"free_steak_game_entry_not_found" else "free_slot_home_entry_not_found")
        val dartsPage=auto&&CheckinReceiptPolicy.boundDartsStartPage(ui.nativeText(),true)
        // 12/23: neither the slot nor the darts, but a free game page with one start button (the slot ends with December).
        val unknownGame=auto&&!dartsPage&&!SteakSlotPolicy.alreadyUsed(f.text)&&!already(f.text)&&SteakSlotPolicy.result(f.text)==null&&!SteakSlotPolicy.startPage(f.text)&&SteakSlotPolicy.freeGamePage(f.lines)
        if(auto&&!unknownGame&&!SteakSlotPolicy.alreadyUsed(f.text)&&SteakSlotPolicy.startButton(f.lines)==null&&SteakSlotPolicy.result(f.text)==null){
            // The page behind the banner is the darts game: its own flow, unchanged.
            if(CheckinReceiptPolicy.boundDartsStartPage(ui.nativeText(),true))mutate {store.setSteakGameSeen(SteakGame.DARTS)}
            store.log(run,"STEAK_AUTO page=darts")
            dartsStartPage();return
        }
        if(auto){mutate {store.setSteakGameSeen(SteakGame.SLOT)};store.log(run,"STEAK_AUTO page="+if(unknownGame)"unknown_free_game" else "slot")}
        val e=capture("slot_page")
        if(SteakSlotPolicy.alreadyUsed(f.text)){
            set("darts",CheckinState.ALREADY_DONE,"official_slot_already_used_today",e)
            f.lines.firstOrNull{it.text.trim()=="閉じる"}?.let{ui.click(f,it)}
            return
        }
        if(paid(f.text))error("paid_or_ineligible_game")
        check(unknownGame||SteakSlotPolicy.startPage(f.text)){"current_free_slot_page_not_confirmed"}
        val start=(if(unknownGame)SteakSlotPolicy.anyStart(f.lines) else SteakSlotPolicy.startButton(f.lines))?:error("slot_start_control_not_recognized")
        check(ui.click(f,start){mutate {store.submitted("darts",run,date,preflightVerified=true)}}){"slot_start_changed_before_dispatch"}
        store.log(run,"SLOT_START x=${start.x} y=${start.y}")
        if(unknownGame)unknownGameResult(f) else slotStops(null,start.y)
    }
    /** After the one start press of a game not seen before: press the single control it asks for, read the official result. */
    private suspend fun unknownGameResult(before:CheckinFrame){
        val until=SystemClock.elapsedRealtime()+60_000;var presses=0
        while(SystemClock.elapsedRealtime()<until){
            delay(1200);val f=frame()
            if(SteakSlotPolicy.alreadyUsed(f.text)||already(f.text)&&!already(before.text)){set("darts",CheckinState.ALREADY_DONE,"official_game_already_used_today",capture("game_done"));return}
            if(CheckinReceiptPolicy.realReceipt(true,false,!CheckinReceiptPolicy.realReceipt(true,false,true,before.text),f.text)||SteakSlotPolicy.result(f.text)!=null){
                val lost=Regex("はずれ|ハズレ|残念").containsMatchIn(f.text)
                set("darts",CheckinState.SUCCESS,if(lost)"official_game_result_no_prize" else "official_game_result",capture("game_result"),"肉マネークーポン（円）",if(lost)"0" else CheckinReceiptPolicy.rewardAmount(f.lines,"円"),false);return
            }
            if(presses<4)SteakSlotPolicy.goOn(f.lines)?.let{if(ui.click(f,it)){presses++;store.log(run,"GAME_GO_ON "+it.text+" x=${it.x} y=${it.y}")}}
        }
        store.log(run,"GAME_UNKNOWN_RESULT "+TikTokCheckinPolicy.missDigest(ui.lastLines))
        set("darts",CheckinState.UNCONFIRMED,"game_result_not_confirmed",capture("game_unknown"))
    }
    /** Presses whichever STOP is red (left→right as the page enables them) until the official result shows. */
    private suspend fun slotStops(initial:CheckinFrame?,startY:Int?){
        val until=SystemClock.elapsedRealtime()+60_000
        var pending=initial
        var presses=0
        var rowY=startY
        while(SystemClock.elapsedRealtime()<until){
            delay(900);val f=pending?:frame();pending=null
            val outcome=SteakSlotPolicy.result(f.text)
            if(outcome!=null){
                val proof=capture("slot_result")
                val win=outcome==SteakSlotOutcome.WIN
                set("darts",CheckinState.SUCCESS,if(win)"official_slot_result" else "official_slot_result_no_prize",proof,"肉マネークーポン（円）",
                    if(win)CheckinReceiptPolicy.rewardAmount(f.lines,"円") else "0",false)
                f.lines.firstOrNull{it.text.replace(" ","").contains("アプリトップに戻る")}?.let{ui.click(f,it)}
                return
            }
            if(SteakSlotPolicy.alreadyUsed(f.text)){set("darts",CheckinState.ALREADY_DONE,"official_slot_already_used_today",capture("slot_done"));return}
            val ocr=SteakSlotPolicy.stopButtons(f.lines)
            if(ocr.isNotEmpty())rowY=ocr.first().y
            val stops=if(ocr.size==3)ocr else rowY?.let{slotFallbackStops(f,it)}?:continue
            val i=SteakSlotPolicy.activeStop(slotStopSamples(f,stops))?:continue
            if(presses>=6)break
            if(ui.click(f,stops[i])){presses++;store.log(run,"SLOT_STOP index=$i ocr=${ocr.size} x=${stops[i].x} y=${stops[i].y}")}
        }
        set("darts",CheckinState.UNCONFIRMED,"slot_result_not_confirmed",capture("slot_unknown"))
    }
    private suspend fun dartsResult(initial:CheckinFrame?=null){
        val until=SystemClock.elapsedRealtime()+45_000
        var pending=initial
        while(SystemClock.elapsedRealtime()<until){
            delay(1000);val f=pending?:frame();pending=null
            val pull=if(f.text.contains("ダーツ"))CheckinOcr.dartPull(f.png,f.lines)else null
            if(pull!=null&&!store.read("darts",date)!!.optBoolean("pullSubmitted")){
                capture("darts_pull_ready")
                check(ui.pullDart(f,pull)){"darts_pull_changed_or_rejected_no_replay"}
                continue
            }
            val receipt=Regex("肉マネー|クーポン").containsMatchIn(f.text)&&CheckinReceiptPolicy.realReceipt(true,false,true,f.text)
            if(receipt){
                val amount=CheckinReceiptPolicy.rewardAmount(f.lines,"円")
                val proof=capture("darts_reward")
                set("darts",CheckinState.SUCCESS,"official_darts_result",proof,"肉マネークーポン（円）",amount,false);return
            }
            if(already(f.text)){set("darts",CheckinState.ALREADY_DONE,evidence=capture("darts_done"));return}
        }
        set("darts",CheckinState.UNCONFIRMED,"darts_reward_not_confirmed",capture("darts_unknown"))
    }

    // ---- TikTok Lite: 14-day check-in, yesterday's unlocked reward, today's unlock ----
    private val screenHeight get()=ui.svc.resources.displayMetrics.heightPixels
    /** Taps stay in the upper part of the page, clear of the floating bottom campaign banner. */
    // Only called with what a card's own button finder returned, so a 受け取る here is that card's (11/25 感謝祭 layout).
    private fun reachable(l:CheckinLine?)=l!=null&&l.bottom<screenHeight*.78&&l.top>screenHeight*.1&&
        (TikTokCheckinPolicy.safeTarget(l)||TikTokCheckinPolicy.cardReceive(l))
    private fun closeX(f:CheckinFrame,fromY:Int):Pair<Int,Int>? {
        val bmp=android.graphics.BitmapFactory.decodeByteArray(f.png,0,f.png.size)?:return null
        try{
            val w=bmp.width;val h=bmp.height
            return TikTokCheckinPolicy.closeButton({x,y->if(x<0||y<0||x>=w||y>=h)0 else {val c=bmp.getPixel(x,y);((c shr 16 and 255)*299+(c shr 8 and 255)*587+(c and 255)*114)/1000}},
                w,h,fromY,h-120,f.lines.filter{!TikTokCheckinPolicy.safeTarget(it)})
        }finally{bmp.recycle()}
    }
    /** OK when the popup has one, otherwise the round ✕ under it. Never a popup's own action button. */
    private suspend fun tiktokClosePopup(f:CheckinFrame,fromY:Int):Boolean {
        val ok=TikTokCheckinPolicy.okButton(f.lines)
        if(ok!=null&&ui.click(f,ok)){delay(900);return true}
        // 12/23: any other close cross (the ふたり駅伝 cover has its own at the top right) when there is no round one below.
        val (x,y)=closeX(f,fromY)?:crosses(f).firstOrNull{it.y>fromY/2}?.let{it.x to it.y}?:return false
        if(!ui.click(f,CheckinLine("close",x-20,y-20,x+20,y+20)))return false
        delay(900);return true
    }
    private suspend fun tiktokSettle(start:CheckinFrame,allowBack:Boolean=false):CheckinFrame {
        var f=start
        var backTried=false
        repeat(4){
            val top=(screenHeight*.2).toInt()
            if(!TikTokCheckinPolicy.popup(f.lines))return f
            if(TikTokCheckinPolicy.okButton(f.lines)==null&&closeX(f,top)==null){
                // 11/13 07:30: the 14日連続 popup over the feed had no ✕ the pixel finder could see and hid the ギフト tab for
                // 90 s. One system Back is tried (no popup button is ever pressed); if it stays, the old path goes on.
                if(!allowBack||backTried||!TikTokCheckinPolicy.backDismissible(f.lines))return f
                backTried=true;capture("tiktok_popup_back");ui.back();f=frame();return@repeat
            }
            capture("tiktok_popup_close")
            store.log(run,"TIKTOK_POPUP "+TikTokCheckinPolicy.missDigest(f.lines).take(400))
            if(!tiktokClosePopup(f,top))delay(800)
            f=frame()
        }
        return f
    }
    private suspend fun tiktokTop(){repeat(6){ui.swipe((screenHeight*.21).toInt(),(screenHeight*.88).toInt(),300)}}
    private suspend fun tiktokGift():CheckinFrame {
        var until=SystemClock.elapsedRealtime()+90_000;val latest=until+70_000
        var strange=0;var tabs=0
        while(SystemClock.elapsedRealtime()<until){
            val raw=frame()
            val f=if(TikTokCheckinPolicy.giftPage(raw.lines))raw else tiktokSettle(raw,allowBack=true)
            if(TikTokCheckinPolicy.giftPage(f.lines)){tiktokTop();return tiktokSettle(frame())}
            val tab=TikTokCheckinPolicy.giftTab(f.lines,screenHeight)
            // Three presses that opened nothing: something invisible to the popup rules swallows them.
            if(tab!=null&&tabs<3){if(ui.click(f,tab)){tabs++;delay(4000)} else delay(1500);continue}
            strange++
            // 12/23 (user: whatever the screen looks like): a streak popup that cannot be closed carries the check-in itself.
            if(strange>=3&&!done("checkin")&&!reserved("checkin"))TikTokCheckinPolicy.popupCheckinButton(f.lines)?.let{b->
                task("checkin"){tiktokPopupCheckin(f,b)};tabs=0;return@let}
            if(strange>=3&&moves>=2&&TikTokCheckinPolicy.giftLike(f.lines)){
                store.log(run,"TIKTOK_GIFT_BY_CONTENT "+TikTokCheckinPolicy.missDigest(f.lines));tiktokTop();return tiktokSettle(frame())}
            // 12/23 10:22: a new campaign popup (ふたり駅伝) covered the gift page for 90 s. Any unknown cover seen three times
            // in a row gets one system Back (popup buttons are never pressed); the ギフト tab then opens the page again.
            // 12/23 evening: the same for every page, by its close cross first, then Back, then a fresh start (jumpBack).
            // A nearly empty page is still loading and gets about three times as long.
            if(strange>=(if(f.lines.size<6)9 else 3)&&strange%2==1&&jumpBack("tiktok_gift",f,Lost.ANY)){
                tabs=0;until=minOf(latest,maxOf(until,SystemClock.elapsedRealtime()+30_000));delay(1500)
            }else delay(1500)
        }
        capture("tiktok_gift_page_load_timeout");error("tiktok_gift_page_load_timeout")
    }
    /** Scrolls down the gift page until a card is in reach; one second pass from the top. */
    /** 11/29 13:42: the page kept from 12:37 had frozen; each of the four seeks spent 100 s on one unchanged frame. */
    private var tiktokFrozen=false
    private var tiktokReopened=false
    /** Second pass of a seek: the known card was not on the whole page, so its looser descriptions count too. */
    private var tiktokLoose=false
    private suspend fun tiktokPopupCheckin(f:CheckinFrame,button:CheckinLine){
        set("checkin",CheckinState.RUNNING);capture("tiktok_popup_checkin")
        reserveAndClick("checkin",f,button,"popup_checkin_button_changed")
        val until=SystemClock.elapsedRealtime()+20_000
        while(SystemClock.elapsedRealtime()<until){
            delay(1200);val r=frame()
            if(TikTokCheckinPolicy.checkinReceipt(r.lines)&&!TikTokCheckinPolicy.checkinReceipt(f.lines)||TikTokCheckinPolicy.streakAdvanced(f.lines,r.lines)){
                val amount=TikTokCheckinPolicy.receiptAmount(r.lines)
                set("checkin",CheckinState.SUCCESS,"official_popup_checkin_receipt",capture("tiktok_checkin_receipt"),"TikTokポイント",amount,amount!=null);tiktokSettle(r);return
            }
        }
        decision("popup_checkin_after_tap",frame())
        set("checkin",CheckinState.UNCONFIRMED,"checkin_receipt_not_seen",capture("tiktok_checkin_unconfirmed"))
    }
    /** Whatever the last task left on screen: back on the points page before the next one starts. */
    private suspend fun tiktokEnsure(){
        val f=tiktokSettle(frame())
        if(!TikTokCheckinPolicy.loaded(f.lines)||TikTokCheckinPolicy.reservePage(f.lines)||TikTokCheckinPolicy.giftTab(f.lines,screenHeight)!=null)tiktokGift()
    }
    /** Points added by the one press since [before], read from the page's own balance: a receipt that needs no wording. */
    private suspend fun tiktokGain(before:Long?):Long? {
        if(before==null)return null
        tiktokTop();val now=TikTokCheckinPolicy.balance(tiktokSettle(frame()).lines,screenHeight)?:return null
        store.log(run,"TIKTOK_GAIN before=$before now=$now")
        return (now-before).takeIf{it in 1..50_000}
    }
    private suspend fun tiktokSeek(label:String,found:(List<CheckinLine>)->Boolean):CheckinFrame? {
        var last:CheckinFrame?=null;var first:String?=null;var moved=false;tiktokLoose=false
        if(!tiktokFrozen)run seek@{repeat(2){pass->
            if(pass==1){
                if(!moved){
                    store.log(run,"TIKTOK_PAGE_NOT_SCROLLING "+label)
                    // 12/23: an unknown cover also stops the page from moving; it is left once a run before giving up.
                    if(tiktokReopened){tiktokFrozen=true;return@seek}
                    tiktokReopened=true;last?.let{jumpBack("tiktok_seek_"+label,it,Lost.ANY)};tiktokGift()
                }
                tiktokLoose=true;tiktokTop()
            }
            repeat(TikTokCheckinPolicy.SEEK_SWIPES){
                val f=tiktokSettle(frame());last=f
                if(found(f.lines))return f
                // The status bar clock changes by itself; only the page below it counts as movement.
                val page=f.lines.filter{it.top>screenHeight*.05}.joinToString("|"){it.text}
                if(first==null)first=page else if(page!=first)moved=true
                ui.swipe((screenHeight*.72).toInt(),(screenHeight*.42).toInt(),900)
            }
        }}
        // 11/29: the export keeps no screenshots, so the card texts of a missed page are kept in the run's own log.
        // Review G1: one line per missed seek, redacted, digit runs of 6+ masked (no account or long ids in the log).
        last?.let{f->store.log(run,"TIKTOK_SEEK_MISS "+label+" "+TikTokCheckinPolicy.missDigest(f.lines))}
        capture("tiktok_"+label+"_not_found");return null
    }
    private suspend fun tiktok(){
        if(TikTokCheckinPolicy.TASKS.all{done(it)})return
        val gift=try{tiktokGift()}catch(e:CancellationException){throw e}catch(e:CheckinPerceptionUnavailable){throw e}catch(e:Exception){
            val why=e.message?.take(160).orEmpty()
            TikTokCheckinPolicy.TASKS.forEach{t->if(!done(t))set(t,if(reserved(t))CheckinState.UNCONFIRMED else CheckinState.BLOCKED,why)};return
        }
        store.log(run,"TIKTOK_BALANCE before="+TikTokCheckinPolicy.balance(gift.lines,screenHeight))
        task("checkin"){tiktokCheckin()}
        task("claim"){tiktokEnsure();tiktokClaim()}
        task("unlock"){tiktokEnsure();tiktokUnlock()}
        task("bonus_reward"){tiktokEnsure();tiktokBonusReward()}
        try{tiktokTop();val f=tiktokSettle(frame());store.log(run,"TIKTOK_BALANCE after="+TikTokCheckinPolicy.balance(f.lines,screenHeight));capture("tiktok_balance_after")}
        catch(e:CancellationException){throw e}catch(e:CheckinPerceptionUnavailable){throw e}catch(_:Exception){}
    }
    /**
     * Review H14-N1: reserve and mark submitted inside the click's own pre-dispatch step, after its fresh stability check.
     * A target that moved returns before that step, so no reservation is left for a tap that was never sent; once the
     * reservation exists the tap follows at once, and anything that fails after it stays reserved (UNCONFIRMED, no replay).
     */
    private suspend fun reserveAndClick(task:String,f:CheckinFrame,button:CheckinLine,changed:String){
        // Review R2: the gate also refuses a stale frame and tells every refusal apart in the run log.
        // Review R3: the wiring itself is CheckinPressPolicy.press (JVM-tested with a simulated click port).
        val p=CheckinPressPolicy.press(task,{g->ui.click(f,button,beforeDispatch=g)},{SystemClock.elapsedRealtime()-f.capturedAt},
            {mutate {store.reserve(task,run,date)}},{mutate {store.submitted(task,run,date,preflightVerified=true)}},{reserved(task)},{store.log(run,it)})
        p.stop(changed)?.let{error(it)}
    }
    /** Review G1/R2: the page texts a refusal was decided on, redacted (the export keeps no screenshots). */
    private fun decision(label:String,f:CheckinFrame)=store.log(run,"TIKTOK_DECISION "+label+" "+TikTokCheckinPolicy.missDigest(f.lines))
    private suspend fun tiktokCheckin(){
        set("checkin",CheckinState.RUNNING)
        fun find(l:List<CheckinLine>)=TikTokCheckinPolicy.checkinButton(l)?:if(tiktokLoose)TikTokCheckinPolicy.looseCheckinButton(l) else null
        fun doneNow(l:List<CheckinLine>)=TikTokCheckinPolicy.checkinDone(l)||tiktokLoose&&find(l)==null&&TikTokCheckinPolicy.looseCheckinDone(l)
        val f=tiktokSeek("checkin"){doneNow(it)||reachable(find(it))}?:error("checkin_card_not_found")
        if(doneNow(f.lines)){set("checkin",CheckinState.ALREADY_DONE,"official_checkin_done_today",capture("tiktok_checkin_done"));return}
        if(reserved("checkin")){set("checkin",CheckinState.UNCONFIRMED,"prior_checkin_submission_no_replay",capture("tiktok_checkin_review"));return}
        val button=find(f.lines)!!
        if(tiktokLoose)decision("checkin_loose",f)
        val balance=TikTokCheckinPolicy.balance(f.lines,screenHeight)
        reserveAndClick("checkin",f,button,"checkin_button_changed")
        val until=SystemClock.elapsedRealtime()+20_000
        while(SystemClock.elapsedRealtime()<until){
            delay(1200);val r=frame()
            // Review R3 (I4): a receipt counts only when it is new since the frame the tap was decided on and its title and
            // 獲得しました are one popup; the card's own done state counts only on a page with a single check-in card.
            val o=TikTokCheckinPolicy.checkinAfterTap(f.lines,r.lines)?:continue
            if(o.reason==TikTokCheckinPolicy.CHECKIN_RECEIPT){
                val amount=TikTokCheckinPolicy.receiptAmount(r.lines)
                set("checkin",CheckinState.SUCCESS,o.reason,capture("tiktok_checkin_receipt"),"TikTokポイント",amount,amount!=null)
                tiktokSettle(r);return
            }
            set("checkin",CheckinState.SUCCESS,o.reason,capture("tiktok_checkin_card_done"),"TikTokポイント");return
        }
        // 11/12 07:31: the receipt popup was not recognised, yet the card already read 明日チェックインして…; read the card itself
        // (popups closed, no tap on it) before calling the check-in unconfirmed. The button is never pressed again.
        val card=tiktokSeek("checkin_verify"){TikTokCheckinPolicy.checkinDone(it)||TikTokCheckinPolicy.checkinButton(it)!=null}
        if(card!=null&&TikTokCheckinPolicy.checkinAfterTap(f.lines,card.lines)?.reason==TikTokCheckinPolicy.CHECKIN_CARD_DONE){
            set("checkin",CheckinState.SUCCESS,TikTokCheckinPolicy.CHECKIN_CARD_DONE,capture("tiktok_checkin_card_done"),"TikTokポイント");return
        }
        tiktokGain(balance)?.let{set("checkin",CheckinState.SUCCESS,"official_balance_increased_after_tap",capture("tiktok_checkin_balance"),"TikTokポイント",it.toString(),true);return}
        card?.let{decision("checkin_after_tap",it)}
        set("checkin",CheckinState.UNCONFIRMED,"checkin_receipt_not_seen",capture("tiktok_checkin_unconfirmed"))
    }
    private suspend fun tiktokClaim(){
        set("claim",CheckinState.RUNNING)
        val f=tiktokSeek("claim"){reachable(TikTokCheckinPolicy.claimButton(it))||TikTokCheckinPolicy.unlockTitle(it)!=null||TikTokCheckinPolicy.unlockDone(it)||
            TikTokCheckinPolicy.claimClaimed(it)}?:error("claim_area_not_found")
        val button=TikTokCheckinPolicy.claimButton(f.lines)
        if(TikTokCheckinPolicy.claimClaimed(f.lines)){set("claim",CheckinState.ALREADY_DONE,"official_claim_button_claimed",capture("tiktok_claim_claimed"));return}
        // Review R3 (I4): no card on the page is not an official completion; nothing is pressed and the day stays open (待核对).
        if(button==null&&!TikTokCheckinPolicy.claimPresent(f.lines)){decision("claim_absent",f);set("claim",CheckinState.UNCONFIRMED,TikTokCheckinPolicy.CLAIM_ABSENT,capture("tiktok_claim_absent"));return}
        if(button==null||!reachable(button))decision("claim_button_not_in_reach",f)
        check(button!=null&&reachable(button)){"claim_button_not_in_reach"}
        val opensPage=TikTokCheckinPolicy.claimOpensPage(f.lines)
        if(reserved("claim")&&!opensPage){set("claim",CheckinState.UNCONFIRMED,"prior_claim_submission_no_replay",capture("tiktok_claim_review"));return}
        val amount=TikTokCheckinPolicy.claimAmount(f.lines);val balance=TikTokCheckinPolicy.balance(f.lines,screenHeight);capture("tiktok_claim_card")
        // 12/24: the card only opens the page; the claim is the page's own 今すぐ受け取る. While that was not pressed the card
        // may be opened once more in this run (store: never again after the press, a few times a day at most).
        var pageTapped=false
        if(!reserved("claim"))reserveAndClick("claim",f,button!!,"claim_button_changed")
        else if(!ui.click(f,button!!){mutate {store.reopenClaimPage(run,date)}}){set("claim",CheckinState.UNCONFIRMED,"prior_claim_submission_no_replay",capture("tiktok_claim_review"));return}
        for(open in 0..1){
            if(open==1){
                if(!opensPage||pageTapped)break
                tiktokLeaveReservePage();tiktokEnsure()
                val again=tiktokSeek("claim"){TikTokCheckinPolicy.claimOpensPage(it)&&reachable(TikTokCheckinPolicy.claimButton(it))||TikTokCheckinPolicy.claimClaimed(it)}?:break
                if(!TikTokCheckinPolicy.claimOpensPage(again.lines)||!ui.click(again,TikTokCheckinPolicy.claimButton(again.lines)!!){mutate {store.reopenClaimPage(run,date)}})break
            }
            var until=SystemClock.elapsedRealtime()+20_000
            var notReady=0;var covered=0
            while(SystemClock.elapsedRealtime()<until){
                delay(1500);val raw=frame()
                // The page's own 今すぐ受け取る, pressed once; only official words after it count as the claim.
                val cb=if(pageTapped)null else TikTokCheckinPolicy.collectButton(raw.lines)
                if(cb!=null){capture("tiktok_collect_page")
                    if(ui.click(raw,cb){mutate {store.submitCollect(run,date)}}){pageTapped=true;until=SystemClock.elapsedRealtime()+20_000};continue}
                if(pageTapped&&TikTokCheckinPolicy.collected(raw.lines)){
                    decision("claim_collected",raw)
                    set("claim",CheckinState.SUCCESS,"official_collect_page_receipt",capture("tiktok_claim_done"),"TikTokポイント",amount,amount!=null)
                    tiktokSettle(raw);tiktokLeaveReservePage();return
                }
                if(!pageTapped&&opensPage&&TikTokCheckinPolicy.reservePage(raw.lines)){
                    // 12/24 10:03:05: something read as a popup was closed one second after the page opened. It is read twice first.
                    if(TikTokCheckinPolicy.popup(raw.lines)&&++covered<2)continue
                    if(!TikTokCheckinPolicy.popup(raw.lines)&&TikTokCheckinPolicy.claimPageNotReady(raw.lines)&&++notReady>=4)break
                }
                val r=tiktokSettle(raw)
                // Review R2: a card that is simply gone is not a receipt of this tap; it stays UNCONFIRMED (never pressed again).
                // Review R3: the claimed state must be new since the frame the tap was decided on, on a page with one claim card.
                val o=TikTokCheckinPolicy.claimAfterTap(f.lines,r.lines)?:continue
                if(o.confirmed){set("claim",CheckinState.SUCCESS,o.reason,capture("tiktok_claim_done"),"TikTokポイント",amount,amount!=null);return}
                decision("claim_after_tap",r)
                set("claim",CheckinState.UNCONFIRMED,o.reason,capture("tiktok_claim_unconfirmed"),"TikTokポイント",amount);return
            }
            if(!pageTapped)decision("claim_page_not_ready",frame())
        }
        decision("claim_result_not_seen",frame());val seen=capture("tiktok_claim_after")
        tiktokLeaveReservePage();tiktokEnsure()
        tiktokGain(balance)?.let{set("claim",CheckinState.SUCCESS,"official_balance_increased_after_tap",capture("tiktok_claim_balance"),"TikTokポイント",it.toString(),true);return}
        set("claim",CheckinState.UNCONFIRMED,if(pageTapped)TikTokCheckinPolicy.COLLECT_NOT_SEEN else if(opensPage)TikTokCheckinPolicy.COLLECT_NOT_PRESSED else "claim_card_still_present",seen)
    }
    private suspend fun tiktokUnlock(){
        set("unlock",CheckinState.RUNNING)
        // 11/29 14:28: アンロック was read while the claimed card above it was still collapsing; the reserved tap then
        // found the button moved (unlock_button_changed) and the day's unlock was lost. Read it again until it holds still.
        var f:CheckinFrame=tiktokSeek("unlock"){TikTokCheckinPolicy.unlockDone(it)||reachable(TikTokCheckinPolicy.unlockButton(it))||TikTokCheckinPolicy.unlockNotOffered(it)}
            ?:error("unlock_card_not_found")
        for(attempt in 0 until 3){
            val b=TikTokCheckinPolicy.unlockButton(f.lines)
            if(b==null||CheckinOcr.stable(f.png,ui.png(),b))break
            delay(1200)
            f=tiktokSeek("unlock"){TikTokCheckinPolicy.unlockDone(it)||reachable(TikTokCheckinPolicy.unlockButton(it))||TikTokCheckinPolicy.unlockNotOffered(it)}
                ?:error("unlock_card_not_found")
        }
        val button=TikTokCheckinPolicy.unlockButton(f.lines)
        // Review R3 (I4): "not offered" is inferred from an absent card, not stated by TikTok: kept open (待核对), nothing pressed.
        if(button==null&&TikTokCheckinPolicy.unlockNotOffered(f.lines)){
            decision("unlock_not_offered",f)
            set("unlock",CheckinState.UNCONFIRMED,TikTokCheckinPolicy.UNLOCK_NOT_OFFERED,capture("tiktok_unlock_not_offered"));return}
        if(TikTokCheckinPolicy.unlockDone(f.lines)&&button==null){set("unlock",CheckinState.ALREADY_DONE,"official_unlock_done_today",capture("tiktok_unlock_done"));return}
        if(reserved("unlock")){set("unlock",CheckinState.UNCONFIRMED,"prior_unlock_submission_no_replay",capture("tiktok_unlock_review"));return}
        check(button!=null&&reachable(button)){"unlock_button_not_in_reach"}
        reserveAndClick("unlock",f,button!!,"unlock_button_changed")
        val until=SystemClock.elapsedRealtime()+30_000
        var pageTapped=false
        while(SystemClock.elapsedRealtime()<until){
            delay(1200);val r=frame()
            if(TikTokCheckinPolicy.expiredNotice(r.lines)){tiktokSettle(r);continue}
            // 12/21: 予約 opens the 食堂にゃん亭 page; its 今すぐ予約 (pressed once) is what reserves tomorrow's points.
            val pb=if(pageTapped||TikTokCheckinPolicy.reserveDone(r.lines))null else TikTokCheckinPolicy.reservePageButton(r.lines)
            if(pb!=null){capture("tiktok_reserve_page");if(ui.click(r,pb)){pageTapped=true;store.log(run,"TIKTOK_RESERVE_PAGE_TAP")};continue}
            // Review R3: the unlock texts must be new since the frame the tap was decided on; a bare リマインドする is not enough.
            val o=TikTokCheckinPolicy.unlockAfterTap(f.lines,r.lines)?:continue
            if(o.confirmed){
                set("unlock",CheckinState.SUCCESS,o.reason,capture(if(TikTokCheckinPolicy.unlockPopup(r.lines))"tiktok_unlock_popup" else "tiktok_unlock_card_done"))
                if(TikTokCheckinPolicy.unlockPopup(r.lines))tiktokSettle(r)
                if(TikTokCheckinPolicy.reservePage(r.lines))tiktokLeaveReservePage()
                return
            }
            // Review R2: the button merely gone (no official text) is kept UNCONFIRMED, never pressed again.
            decision("unlock_after_tap",r)
            set("unlock",CheckinState.UNCONFIRMED,o.reason,capture("tiktok_unlock_unconfirmed"));return
        }
        val last=capture("tiktok_unlock_unconfirmed")
        set("unlock",CheckinState.UNCONFIRMED,"unlock_result_not_seen",last)
        tiktokLeaveReservePage()
    }
    /** Back from the 食堂にゃん亭 page to the gift page, so the next card can be sought. */
    private suspend fun tiktokLeaveReservePage(){
        repeat(2){
            if(!TikTokCheckinPolicy.reservePage(tiktokSettle(frame()).lines))return
            ui.back();delay(2000)
        }
    }
    /** 「ボーナス報酬をGET！」: one 受け取る a day (user, 11/15). Its own counter decides; never a second press. */
    private suspend fun tiktokBonusReward(){
        set("bonus_reward",CheckinState.RUNNING)
        val w=ui.svc.resources.displayMetrics.widthPixels
        // Title and counter both in view (the button sits beside the title); 受け取る itself is outside safeTarget on purpose.
        val f=tiktokSeek("bonus_reward"){TikTokCheckinPolicy.bonusCount(it)!=null&&TikTokCheckinPolicy.bonusTitle(it)!!.top>screenHeight*.1&&
            TikTokCheckinPolicy.bonusTitle(it)!!.bottom<screenHeight*.7}?:error("bonus_card_not_found")
        val before=TikTokCheckinPolicy.bonusCount(f.lines)!!
        if(before>0){set("bonus_reward",CheckinState.ALREADY_DONE,"official_bonus_count_${before}_today",capture("tiktok_bonus_done"));return}
        if(reserved("bonus_reward")){set("bonus_reward",CheckinState.UNCONFIRMED,"prior_bonus_submission_no_replay",capture("tiktok_bonus_review"));return}
        val button=TikTokCheckinPolicy.bonusButton(f.lines,w)?:run{decision("bonus_button_missing",f);error("bonus_button_missing")}
        check(button.bottom<screenHeight*.78&&button.top>screenHeight*.1){"bonus_button_not_in_reach"}
        capture("tiktok_bonus_card")
        reserveAndClick("bonus_reward",f,button,"bonus_button_changed")
        val until=SystemClock.elapsedRealtime()+15_000
        while(SystemClock.elapsedRealtime()<until){
            delay(1200);val r=frame()
            val after=TikTokCheckinPolicy.bonusCount(r.lines)
            if(after!=null&&after>before){set("bonus_reward",CheckinState.SUCCESS,"official_bonus_count_${after}_after_tap",capture("tiktok_bonus_received"),"TikTokポイント");return}
        }
        set("bonus_reward",CheckinState.UNCONFIRMED,"bonus_count_not_advanced",capture("tiktok_bonus_unconfirmed"))
    }
}
