package com.anapocket.auto

/**
 * 12/25 00:12: ANA had signed out and the whole night waited on its welcome page. The user asked for a sign-in that only runs
 * after they say OK in Telegram: signing in here can sign their own phone out, so nothing is pressed without that answer.
 */
object LoginApprovalPolicy {
    enum class State { ASKING, WAITING, APPROVED, RUNNING, LOGGED_IN, DONE, DECLINED, FAILED, EXPIRED }
    /** Still has something to do; every other state is final for its question. */
    val ACTIVE = setOf(State.ASKING, State.WAITING, State.APPROVED, State.RUNNING, State.LOGGED_IN)
    const val MAX_ASKS = 3
    const val MAX_SENDS = 10

    /** One open question at a time. A "no" or a failed sign-in ends the day's questions; a success allows another, bounded. */
    fun mayAsk(today: String, day: String?, state: State?, asks: Int) =
        day != today || state == null || state == State.DONE && asks < MAX_ASKS

    /** An answer counts only on its own day and while a run may still start. */
    fun open(today: String, day: String, nowMinute: Int) = today == day && nowMinute <= RoutineRetryPolicy.LAST_START_MINUTE

    fun pollSeconds(waitedMs: Long) = if (waitedMs < 30 * 60_000L) 60 else 300

    /** Buttons and answers work only in the user's own private chat; a group or channel would let others answer. */
    fun privateChat(chat: String) = Regex("^[1-9][0-9]{0,19}$").matches(chat)

    fun button(nonce: String, yes: Boolean) = "login:$nonce:" + if (yes) "yes" else "no"

    private val yes = setOf("ok", "okay", "yes", "好", "好的", "好登录", "好的登录", "行", "可以", "可以登录", "确认", "登录", "登陆", "登录吧", "帮我登录", "はい", "ログイン")
    private val no = setOf("no", "不", "不要", "不用", "不登", "不登录", "今天不登", "今天不登录", "先不登", "先不登录", "取消", "いいえ")
    /** Exact words only (dictation adds punctuation and spaces); anything else is not an answer. */
    fun words(raw: String): Boolean? {
        val t = raw.lowercase(java.util.Locale.ROOT).replace(Regex("[\\p{P}\\p{S}\\s]"), "")
        return when (t) { in yes -> true; in no -> false; else -> null }
    }

    /** [answer] null: no answer yet. [offset] acknowledges everything read. */
    data class Read(val answer: Boolean?, val callbackId: String?, val offset: Long)
    /** Only the configured private chat; a button must carry this question's own [nonce], a text must be newer than [messageId]. */
    fun read(updates: List<TelegramUpdate>, chat: String, nonce: String, messageId: Long, offset: Long): Read {
        var answer: Boolean? = null; var callback: String? = null; var next = offset
        for (u in updates) {
            next = maxOf(next, u.id + 1)
            if (u.from != chat || u.chat != chat) continue
            if (u.callbackId != null) when (u.data) {
                button(nonce, true) -> { answer = true; callback = u.callbackId }
                button(nonce, false) -> { answer = false; callback = u.callbackId }
            } else if (u.messageId > messageId) words(u.text)?.let { answer = it; callback = null }
        }
        return Read(answer, callback, next)
    }
}
/** What this app needs of one Bot API update: a pressed button ([callbackId], [data]) or a text message. */
data class TelegramUpdate(val id: Long, val from: String, val chat: String, val messageId: Long = 0, val text: String = "",
    val callbackId: String? = null, val data: String = "")

data class LoginButton(val label: String, val top: Int, val index: Int)
enum class LoginPassword { NONE, EMPTY, FILLED }
/** One read of the front window. [ids] are short ids; [host] is the browser's own address bar, null when it shows none. */
data class LoginFrame(val pkg: String?, val ids: Set<String>, val labels: List<String>, val buttons: List<LoginButton>,
    val password: LoginPassword = LoginPassword.NONE, val passwordBottom: Int = 0, val host: String? = null)

enum class LoginStep { SIGNED_IN, OPEN_LOGIN, PRESS, FOCUS_PASSWORD, WAIT, STOP }
data class LoginDecision(val step: LoginStep, val button: LoginButton? = null, val key: String = "", val reason: String = "")

/** ANA signs in on a web page in the browser (Cognito hosted UI); the phone's password manager fills it. Nothing is typed here. */
object LoginScreenPolicy {
    const val WELCOME = "welcome"
    /** Remembered once the browser showed one of ANA's own sign-in addresses. */
    const val VERIFIED = "verified"
    private const val SHEET = "sheet"
    private val browsers = setOf("com.android.chrome")
    /** Google's saved-password sheet; Chrome draws the same sheet in its own window, over its address bar. */
    private const val GOOGLE = "com.google.android.gms"
    private val savedPassword = Regex("保存(されて|され|済み|した).{0,6}パスワード|已保存的密码|saved password", RegexOption.IGNORE_CASE)
    private val consent = Regex("同意|規約|許可|许可|条款|\\bagree\\b|\\bterms\\b", RegexOption.IGNORE_CASE)
    private val confirm = setOf("ログイン", "ログインする", "OK", "続行", "続ける", "次へ", "登录", "继续", "确定", "下一步", "Continue", "Sign in", "Log in")
    /** The phone runs in Chinese: the sheet's words never collide with the Japanese form behind it. */
    private val sheetConfirm = confirm - setOf("ログイン", "ログインする", "次へ")
    private val refused = Regex("パスワードが(正しく|違|間違)|(会員番号|お客様番号|ログインID).{0,16}(正しく|違|間違)|一致しません|ログインできません|ロックされ(まし|てい)|密码(错误|不正确)")
    private val code = Regex("ワンタイム|認証コード|確認コード|認証番号|验证码|verification code", RegexOption.IGNORE_CASE)

    /** From the installed ANA package (12/27): its Cognito sign-in domain, and ANA's own account site it may hand over to. */
    private val hosts = setOf("auth.ana-pocket.ana.co.jp", "cam.ana.co.jp")
    fun hostAllowed(host: String) = host.trim().lowercase(java.util.Locale.ROOT).removePrefix("https://").substringBefore('/') in hosts

    /** [pressed] holds every press already made in this sign-in: none is made twice, so a password is never sent again. */
    fun decide(f: LoginFrame, pressed: Set<String>): LoginDecision {
        if (HomeNavigationPolicy.nativeHome(f.pkg, f.labels) || StartupPolicy.loginContext(f.pkg, f.labels)) return LoginDecision(LoginStep.SIGNED_IN)
        if (StartupPolicy.signedOut(f.pkg, f.labels, f.ids))
            return if (WELCOME in pressed) LoginDecision(LoginStep.WAIT) else LoginDecision(LoginStep.OPEN_LOGIN, key = WELCOME)
        // ANA's own other pages may ask for anything (terms, notices): never pressed here, the normal start-up knows them.
        if (f.pkg !in browsers && f.pkg != GOOGLE) return LoginDecision(LoginStep.WAIT)
        if (f.pkg in browsers && f.host != null && !hostAllowed(f.host)) return LoginDecision(LoginStep.STOP, reason = "host")
        // No address to check: only the saved-password sheet that came up over an address already checked.
        val sheet = if (VERIFIED in pressed && f.password != LoginPassword.FILLED && f.labels.any { savedPassword.containsMatchIn(it) })
            f.buttons.singleOrNull { it.label.trim() in sheetConfirm } else null
        if (sheet != null && SHEET !in pressed) return LoginDecision(LoginStep.PRESS, sheet, SHEET)
        if (f.pkg == GOOGLE || f.host == null) return LoginDecision(LoginStep.WAIT)
        if (f.labels.any { refused.containsMatchIn(it) }) return LoginDecision(LoginStep.STOP, reason = "refused")
        // The words may also stand in a password page's help text; without a password field they are the page's own question.
        if (f.password == LoginPassword.NONE && f.labels.any { code.containsMatchIn(it) }) return LoginDecision(LoginStep.STOP, reason = "code")
        // A sign-in form may mention its terms in a footer; a page without a password, or any button that agrees, is a question for the user.
        if (f.buttons.any { consent.containsMatchIn(it.label) && !it.label.contains("規約") || it.label.contains("規約に同意") } ||
            f.password == LoginPassword.NONE && f.labels.any { consent.containsMatchIn(it) }) return LoginDecision(LoginStep.STOP, reason = "consent")
        if (f.password == LoginPassword.EMPTY)
            return if ("focus" in pressed) LoginDecision(LoginStep.WAIT) else LoginDecision(LoginStep.FOCUS_PASSWORD, key = "focus")
        val known = f.buttons.filter { it.label.trim() in confirm }
        val b = if (f.password == LoginPassword.FILLED) known.filter { it.top >= f.passwordBottom }.minByOrNull { it.top } else known.singleOrNull()
        val key = "${f.pkg}|${b?.label?.trim()}|${f.password}"
        return if (b == null || key in pressed) LoginDecision(LoginStep.WAIT) else LoginDecision(LoginStep.PRESS, b, key)
    }

    /** For a saved page: no mail address and no number long enough to be a member or phone number. */
    fun mask(label: String) = label.take(200).replace(Regex("\\S+@\\S+"), "[MAIL]").replace(Regex("[0-9０-９][0-9０-９ -]{2,}[0-9０-９]"), "[NUMBER]")
    fun failure(reason: String) = when (reason) {
        "refused" -> "ANA 不接受保存的账号密码"
        "code" -> "ANA 要求输入验证码"
        "host" -> "打开的不是 ANA 的登录网页"
        "consent" -> "ANA 要求同意条款或授权"
        "password_empty" -> "保存的密码没有自动填上"
        "unknown_page" -> "停在没见过的页面"
        "back_to_welcome" -> "点了登录后又回到登录页"
        "stopped" -> "登录中途被停止"
        "device" -> "手机没能亮屏解锁"
        "launch" -> "ANA 没能打开"
        "interrupted" -> "登录中途程序被系统关掉"
        "safety" -> "出现账号提示或人机验证"
        else -> "登录没有完成"
    }
}

interface LoginPort {
    fun now(): Long
    fun stopped(): Boolean
    /** Null when the account protection refused to look any further. */
    suspend fun frame(): LoginFrame?
    suspend fun openLogin(): Boolean
    suspend fun press(b: LoginButton): Boolean
    suspend fun focusPassword(): Boolean
    suspend fun pause(ms: Long)
}
data class LoginOutcome(val ok: Boolean, val reason: String = "")

class LoginSequence(private val port: LoginPort) {
    companion object { const val TOTAL_MS = 150_000L; const val STALL_MS = 40_000L; const val STEADY = 3 }
    suspend fun run(): LoginOutcome {
        val start = port.now(); var progress = start; val pressed = mutableSetOf<String>()
        var last: LoginDecision? = null; var seen = 0
        while (true) {
            if (port.stopped()) return LoginOutcome(false, "stopped")
            val f = port.frame() ?: return LoginOutcome(false, "safety")
            if (f.host != null && LoginScreenPolicy.hostAllowed(f.host)) pressed.add(LoginScreenPolicy.VERIFIED)
            val d = LoginScreenPolicy.decide(f, pressed)
            // The same decision on several reads in a row: a page still loading or filling itself is not acted on.
            val same = last?.let { it.step == d.step && it.key == d.key && it.reason == d.reason } == true
            seen = if (same) seen + 1 else 1; last = d
            val t = port.now()
            if (t - progress > STALL_MS || t - start > TOTAL_MS) {
                // An ANA page after the sign-in that this flow does not know (a notice, a popup): the normal start-up takes over
                // and recognises the welcome page by itself if the sign-in did not hold.
                val welcome = StartupPolicy.signedOut(f.pkg, f.labels, f.ids)
                return when {
                    f.password == LoginPassword.EMPTY -> LoginOutcome(false, "password_empty")
                    welcome && LoginScreenPolicy.WELCOME in pressed -> LoginOutcome(false, "back_to_welcome")
                    !welcome && f.pkg == StartupPolicy.ANA && f.password == LoginPassword.NONE && LoginScreenPolicy.WELCOME in pressed -> LoginOutcome(true, "handed_over")
                    else -> LoginOutcome(false, "unknown_page")
                }
            }
            if (seen >= STEADY) {
                val done = when (d.step) {
                    LoginStep.SIGNED_IN -> return LoginOutcome(true)
                    LoginStep.STOP -> return LoginOutcome(false, d.reason)
                    LoginStep.WAIT -> null
                    LoginStep.OPEN_LOGIN -> port.openLogin()
                    LoginStep.PRESS -> port.press(d.button!!)
                    LoginStep.FOCUS_PASSWORD -> port.focusPassword()
                }
                // A press that was not sent is tried again on the next steady read; the stall limit bounds it.
                if (done == true) { pressed.add(d.key); progress = port.now(); last = null; seen = 0; port.pause(1500) }
            }
            port.pause(700)
        }
    }
}
