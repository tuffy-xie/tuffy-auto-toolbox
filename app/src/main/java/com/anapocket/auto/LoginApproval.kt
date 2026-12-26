package com.anapocket.auto

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/**
 * ANA signed out: ask in Telegram, wait for the user's own OK, sign in with what the phone has saved, then go on with the task
 * that was stopped. Every step is saved first and driven by one alarm, so a restart in between loses nothing and repeats no press.
 */
object LoginApproval {
    private data class Row(val day: String, val state: LoginApprovalPolicy.State, val nonce: String, val source: String, val asks: Int,
        val askedAt: Long, val messageId: Long = 0, val sends: Int = 0)
    private val ticking = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var pollCode = 200
    private fun sp(c: Context) = c.getSharedPreferences("ana_login_approval_v1", Context.MODE_PRIVATE)
    private fun minute() = Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }

    @Synchronized private fun read(c: Context): Row? = sp(c).getString("row", null)?.let { JSONObject(it) }?.let {
        Row(it.getString("day"), LoginApprovalPolicy.State.valueOf(it.getString("state")), it.getString("nonce"), it.getString("source"), it.getInt("asks"),
            it.getLong("askedAt"), it.getLong("messageId"), it.getInt("sends"))
    }
    @Synchronized private fun save(c: Context, r: Row) = check(sp(c).edit().putString("row", JSONObject().put("day", r.day).put("state", r.state.name)
        .put("nonce", r.nonce).put("source", r.source).put("asks", r.asks).put("askedAt", r.askedAt).put("messageId", r.messageId).put("sends", r.sends).toString()).commit()) { "login_approval_write_failed" }
    /** Only from the state the caller saw: an answer that arrives after the question was settled changes nothing. */
    @Synchronized private fun move(c: Context, from: Row, to: LoginApprovalPolicy.State): Boolean {
        val now = read(c)
        if (now == null || now.nonce != from.nonce || now.state != from.state) return false
        save(c, now.copy(state = to)); Logger.i("LOGINASK", "state=${from.state}->$to source=${now.source}")
        return true
    }
    private fun arm(c: Context, seconds: Int) = Scheduler.scheduleLoginApproval(c, System.currentTimeMillis() + seconds * 1000L)
    private fun telegram(c: Context) = runCatching { TelegramSettingsStore(c).load() }.getOrNull()
        ?.takeIf { it.enabled && TelegramPolicy.tokenValid(it.token) && LoginApprovalPolicy.privateChat(it.chatId) }

    /** Start-up found ANA signed out. Asks at most once while a question is open; never presses anything. */
    @Synchronized fun request(c: Context, run: String) {
        try {
            val day = TokyoDate.of(); val old = read(c); val asks = if (old?.day == day) old.asks else 0
            if (!LoginApprovalPolicy.mayAsk(day, old?.day, old?.state, asks) || !LoginApprovalPolicy.open(day, day, minute())) return
            if (telegram(c) == null) { Logger.i("LOGINASK", "signed_out run=$run telegram_not_ready"); return }
            save(c, Row(day, LoginApprovalPolicy.State.ASKING, java.util.UUID.randomUUID().toString().take(8), run.take(2), asks + 1, System.currentTimeMillis()))
            Logger.i("LOGINASK", "signed_out run=$run ask=${asks + 1}")
            arm(c, 5)
        } catch (e: Exception) { Logger.w("LOGINASK", "request failed: " + e.javaClass.simpleName) }
    }

    /** ANA works again (the user signed in on the phone): an open question is over, a late button does nothing. */
    fun signedIn(c: Context) {
        val r = runCatching { read(c) }.getOrNull() ?: return
        if (r.state in setOf(LoginApprovalPolicy.State.ASKING, LoginApprovalPolicy.State.WAITING, LoginApprovalPolicy.State.APPROVED)) move(c, r, LoginApprovalPolicy.State.DONE)
    }
    fun rearm(c: Context) { val r = read(c) ?: return; if (r.state in LoginApprovalPolicy.ACTIVE) arm(c, 20) }

    /** The alarm. One step per call; the next look is set again only while something is left to do. */
    suspend fun tick(c: Context) {
        if (!ticking.compareAndSet(false, true)) return
        try { step(c) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Logger.w("LOGINASK", "step failed: " + e.javaClass.simpleName); arm(c, 300) }
        finally { ticking.set(false) }
    }
    private suspend fun step(c: Context) {
        val r = read(c) ?: return
        if (r.state !in LoginApprovalPolicy.ACTIVE) return
        if (!LoginApprovalPolicy.open(TokyoDate.of(), r.day, minute())) { move(c, r, LoginApprovalPolicy.State.EXPIRED); return }
        when (r.state) {
            LoginApprovalPolicy.State.ASKING -> ask(c, r)
            LoginApprovalPolicy.State.WAITING -> poll(c, r)
            LoginApprovalPolicy.State.APPROVED -> start(c, r)
            LoginApprovalPolicy.State.RUNNING -> if (AutoAccessibilityService.isRunning && AutoAccessibilityService.currentRunId.startsWith("LG")) arm(c, 60)
                else if (move(c, r, LoginApprovalPolicy.State.FAILED)) failed(c, r, "interrupted")
            else -> resume(c, r)
        }
    }

    private suspend fun ask(c: Context, r: Row) {
        val t = telegram(c)
        if (t == null || r.sends >= LoginApprovalPolicy.MAX_SENDS) { move(c, r, LoginApprovalPolicy.State.EXPIRED); return }
        save(c, r.copy(sends = r.sends + 1))
        val reply = TelegramClient().ask(t, "🔑 ANA Pocket 退出登录了，今天的任务停在登录页。\n要用手机里保存的账号登录吗？点下面的按钮，或直接回复 OK。\n登录后，其他手机上的 ANA 可能会被退出。",
            "登录" to LoginApprovalPolicy.button(r.nonce, true), "今天不登" to LoginApprovalPolicy.button(r.nonce, false))
        val id = if (reply.ok) reply.body?.optJSONObject("result")?.optLong("message_id") ?: 0 else 0
        synchronized(this) {
            val now = read(c)
            if (now == null || now.nonce != r.nonce || now.state != r.state) return
            if (id > 0) save(c, now.copy(state = LoginApprovalPolicy.State.WAITING, messageId = id))
        }
        Logger.i("LOGINASK", "sent=${id > 0} http=${reply.code} try=${r.sends + 1}")
        arm(c, 60)
    }

    private suspend fun poll(c: Context, r: Row) {
        val t = telegram(c)
        if (t == null) { move(c, r, LoginApprovalPolicy.State.EXPIRED); return }
        // The read position belongs to one bot; a changed bot starts over.
        val key = "offset_" + TelegramPolicy.fingerprint(t).take(16)
        val (reply, updates) = TelegramClient().updates(t, sp(c).getLong(key, 0))
        if (reply.code != pollCode) { pollCode = reply.code; Logger.i("LOGINASK", "poll http=${reply.code}") }
        // 409: another program reads this bot's messages, or a webhook is set; the user can still sign in on the phone.
        if (reply.code == 409) TelegramSettingsStore(c).status("机器人的消息被别的程序读取，收不到你的回复")
        val got = LoginApprovalPolicy.read(updates, t.chatId, r.nonce, r.messageId, sp(c).getLong(key, 0))
        // The answer is saved before the messages are acknowledged.
        val taken = when (got.answer) {
            true -> move(c, r, LoginApprovalPolicy.State.APPROVED)
            false -> move(c, r, LoginApprovalPolicy.State.DECLINED)
            null -> false
        }
        check(sp(c).edit().putLong(key, got.offset).commit()) { "login_offset_write_failed" }
        got.callbackId?.let { TelegramClient().answer(t, it, if (!taken) "这次已经处理过了" else if (got.answer == true) "好，现在去登录" else "好，今天不登录") }
        when {
            taken && got.answer == true -> read(c)?.let { start(c, it) }
            taken -> say(c, r, "NO", "好，今天不自动登录。你在手机上自己登录后，打开 Tuffy 点开始就能继续。")
            else -> arm(c, LoginApprovalPolicy.pollSeconds(System.currentTimeMillis() - r.askedAt))
        }
    }

    private fun start(c: Context, r: Row) {
        val svc = AutoAccessibilityService.instance
        if (svc == null || AutoAccessibilityService.isRunning || CheckinRuntime.activeApp != null || AccountSafetyStore.pending(c) != null) { arm(c, 60); return }
        if (!move(c, r, LoginApprovalPolicy.State.RUNNING)) return
        if (!svc.startAnaLogin()) move(c, r.copy(state = LoginApprovalPolicy.State.RUNNING), LoginApprovalPolicy.State.APPROVED)
        arm(c, 60)
    }

    /** The sign-in itself, inside the service's own run "LG…". */
    suspend fun run(svc: AutoAccessibilityService, run: String) {
        val r = read(svc)?.takeIf { it.state == LoginApprovalPolicy.State.RUNNING } ?: return
        val result = try { LoginFlow(svc).run(run) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { Logger.w("LOGINASK", "run=$run " + e.javaClass.simpleName); LoginOutcome(false, "error") }
        Logger.i("LOGINASK", "run=$run ok=${result.ok} reason=${result.reason}")
        if (result.ok) {
            if (move(svc, r, LoginApprovalPolicy.State.LOGGED_IN)) {
                arm(svc, 5)
                // Only ANA's own home proves the sign-in; after a hand-over the next start-up finds out, and asks again if not.
                say(svc, r, "OK", if (result.reason.isEmpty()) "✅ ANA 已登录，接着做刚才停下的任务。"
                    else "ANA 已离开登录页，但还没看到首页。现在接着做刚才停下的任务，没登上会再问你。")
            }
            return
        }
        if (move(svc, r, LoginApprovalPolicy.State.FAILED)) failed(svc, r, result.reason)
        TaskExit.finish(svc, run, false)
    }

    /** The task that met the welcome page goes on; tomorrow's pass and today's routine each keep their own gates. */
    private fun resume(c: Context, r: Row) {
        if (r.source == "TM") {
            if (AutoAccessibilityService.isRunning) { arm(c, 60); return }
            if (move(c, r, LoginApprovalPolicy.State.DONE)) Scheduler.dispatchTomorrow(c, "login_restored")
        } else if (RoutineStore.read(c, r.day)?.optString("state") == "DONE") move(c, r, LoginApprovalPolicy.State.DONE)
        else {
            if (AutoAccessibilityService.instance?.startDailyRoutine("login_restored", runDay = r.day) != true) { arm(c, 60); return }
            move(c, r, LoginApprovalPolicy.State.DONE)
        }
    }
    private fun failed(c: Context, r: Row, reason: String) =
        say(c, r, "FAILED", "⚠️ ANA 没有登录成功：" + LoginScreenPolicy.failure(reason) + "。\n今天不再自动尝试，请在手机上登录，再打开 Tuffy 点开始。")
    private fun say(c: Context, r: Row, what: String, text: String) = TelegramNotifier.enqueue(c, "LOGIN_${what}_" + r.nonce, text)
}

/** Reads the front window and presses only what [LoginScreenPolicy] names. No text is ever typed, and this flow itself takes no screenshot. */
class LoginFlow(private val svc: AutoAccessibilityService) {
    private val ui = Ui(svc)
    private var nodes: List<AccessibilityNodeInfo> = emptyList()
    private fun bounds(n: AccessibilityNodeInfo) = Rect().also { n.getBoundsInScreen(it) }
    private fun shortIds() = nodes.mapNotNull { it.viewIdResourceName?.substringAfter(":id/", "")?.takeIf(String::isNotEmpty) }.toSet()

    private fun look(): LoginFrame {
        ui.refreshCache(); nodes = ui.foregroundNodes().filter { it.isVisibleToUser }
        val pkg = ui.currentPackage(); val password = nodes.firstOrNull { it.isPassword && it.isEditable }
        return LoginFrame(pkg, shortIds(), nodes.filter { !it.isEditable }.map { ui.label(it) },
            nodes.mapIndexedNotNull { i, n -> if (n.isEnabled && n.isClickable && !n.isEditable) LoginButton(text(n), bounds(n).top, i) else null },
            if (password == null) LoginPassword.NONE else if (password.text.isNullOrEmpty() || password.isShowingHintText) LoginPassword.EMPTY else LoginPassword.FILLED,
            password?.let { bounds(it).bottom } ?: 0,
            nodes.firstOrNull { it.viewIdResourceName == "com.android.chrome:id/url_bar" }?.let { ui.label(it) }?.takeIf { it.isNotBlank() })
    }
    /** A sheet's button often keeps its words in a child. */
    private fun text(n: AccessibilityNodeInfo): String = ui.label(n).ifEmpty {
        (0 until n.childCount).mapNotNull { n.getChild(it) }.map { ui.label(it) }.filter { it.isNotEmpty() }.singleOrNull().orEmpty()
    }
    /** The same control must still be there, under the lock a stop takes. */
    private fun send(n: AccessibilityNodeInfo, label: String) = ui.clickSemanticSent(n) {
        !AutoAccessibilityService.stopRequested && n.refresh() && n.isVisibleToUser && n.isEnabled && text(n) == label
    }

    suspend fun run(run: String): LoginOutcome {
        if (!DeviceReady.ensure(svc, run).ready) return LoginOutcome(false, "device")
        if (ui.currentPackage() != StartupPolicy.ANA) { if (!ui.launchApp(StartupPolicy.ANA)) return LoginOutcome(false, "launch"); delay(1800) }
        val result = LoginSequence(object : LoginPort {
            override fun now() = SystemClock.elapsedRealtime()
            override fun stopped() = AutoAccessibilityService.stopRequested && AccountSafetyStore.pending(svc) == null
            override suspend fun frame() = if (AccountSafety.authorize(svc, "ana_login")) look() else null
            override suspend fun openLogin(): Boolean {
                val n = nodes.singleOrNull { it.viewIdResourceName == StartupPolicy.ANA + ":id/login" && it.isEnabled } ?: return false
                Logger.i("LOGINASK", "press welcome_login"); return send(n, "ログイン")
            }
            override suspend fun press(b: LoginButton): Boolean {
                Logger.i("LOGINASK", "press ${b.label} pkg=${ui.currentPackage()}"); return send(nodes[b.index], b.label)
            }
            override suspend fun focusPassword(): Boolean {
                val n = nodes.firstOrNull { it.isPassword && it.isEditable } ?: return false
                val r = bounds(n); Logger.i("LOGINASK", "focus password_field"); return ui.tap(r.centerX(), r.centerY())
            }
            override suspend fun pause(ms: Long) = delay(ms)
        }).run()
        if (!result.ok) record(run, result.reason)
        return result
    }
    /** Structure only, so an unknown page can be learnt: what is typed is left out, and so is any mail address or long number. */
    private fun record(run: String, reason: String) = Evidence.write(svc, "login_$run.txt", "reason=$reason pkg=${ui.currentPackage()} JST=${TokyoDate.time()}\n" +
        nodes.joinToString("\n") { n -> "${n.className} id=${n.viewIdResourceName} enabled=${n.isEnabled} clickable=${n.isClickable} editable=${n.isEditable} bounds=${bounds(n)} label=" +
            if (n.isEditable || n.isPassword) "[HIDDEN]" else LoginScreenPolicy.mask(ui.label(n)) })
}
