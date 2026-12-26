package com.anapocket.auto

import com.anapocket.auto.LoginApprovalPolicy.State
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LoginApprovalTest {
    private val me = "123456"
    private fun press(id: Long, data: String, from: String = me, chat: String = me) = TelegramUpdate(id, from, chat, 50, "", "cb$id", data)
    private fun text(id: Long, words: String, message: Long, from: String = me, chat: String = me) = TelegramUpdate(id, from, chat, message, words)
    private fun read(vararg u: TelegramUpdate) = LoginApprovalPolicy.read(u.toList(), me, "n1", 50, 7)

    @Test fun onlyThisQuestionsButtonsFromTheUsersOwnChatCount() {
        assertEquals(LoginApprovalPolicy.Read(true, "cb10", 11), read(press(10, "login:n1:yes")))
        assertEquals(false, read(press(10, "login:n1:no")).answer)
        for (u in listOf(press(10, "login:old:yes"), press(10, "login:n1:yes", from = "999"), press(10, "login:n1:yes", chat = "-100123"), press(10, "yes"))) {
            assertNull(read(u).answer); assertEquals(11L, read(u).offset)
        }
        assertEquals(LoginApprovalPolicy.Read(null, null, 7), read())
    }
    @Test fun aTextCountsOnlyWhenNewerThanTheQuestionAndTheLastAnswerWins() {
        assertEquals(true, read(text(10, "OK", 51)).answer)
        assertNull(read(text(10, "OK", 49)).answer)
        assertNull(read(text(10, "OK", 51, from = "999")).answer)
        assertEquals(false, read(text(10, "OK", 51), text(11, "不登", 52)).answer)
    }
    @Test fun dictatedWordsWorkAndUnclearOnesAreNotAnAnswer() {
        for (w in listOf("OK", "ok。", "O K", "好的，登录", "登录吧！", "はい")) assertEquals(w, true, LoginApprovalPolicy.words(w))
        for (w in listOf("今天不登录。", "不要", "No")) assertEquals(w, false, LoginApprovalPolicy.words(w))
        for (w in listOf("", "/start", "现在不可以登录吗", "ok吗", "昨天登录了")) assertNull(w, LoginApprovalPolicy.words(w))
    }
    @Test fun oneOpenQuestionAndNoneAfterANoOrAFailure() {
        val d = "2026-12-27"
        assertTrue(LoginApprovalPolicy.mayAsk(d, null, null, 0))
        assertTrue(LoginApprovalPolicy.mayAsk(d, "2026-12-26", State.DECLINED, 0))
        for (s in LoginApprovalPolicy.ACTIVE + setOf(State.DECLINED, State.FAILED, State.EXPIRED)) assertFalse(s.name, LoginApprovalPolicy.mayAsk(d, d, s, 1))
        assertTrue(LoginApprovalPolicy.mayAsk(d, d, State.DONE, 1)); assertFalse(LoginApprovalPolicy.mayAsk(d, d, State.DONE, LoginApprovalPolicy.MAX_ASKS))
    }
    @Test fun anAnswerExpiresWithTheDayAndAtTheLastStart() {
        assertTrue(LoginApprovalPolicy.open("2026-12-27", "2026-12-27", 23 * 60)); assertFalse(LoginApprovalPolicy.open("2026-12-27", "2026-12-27", 23 * 60 + 1))
        assertFalse(LoginApprovalPolicy.open("2026-12-28", "2026-12-27", 5))
        assertFalse(LoginApprovalPolicy.privateChat("-1001234567890")); assertFalse(LoginApprovalPolicy.privateChat("@channel")); assertTrue(LoginApprovalPolicy.privateChat(me))
    }

    // The welcome page as saved on 12/25 00:12.
    private val welcome = LoginFrame(StartupPolicy.ANA, setOf("sensorRequiredError", "showDetailTextView", "slogan", "register", "login"),
        listOf("詳しく見る", "通勤も、冒険も\n毎日の移動をもっと楽しく", "新規登録", "ログイン"), listOf(LoginButton("新規登録", 1061, 1), LoginButton("ログイン", 1209, 2)))
    private val home = LoginFrame(StartupPolicy.ANA, setOf("content"), listOf("ホーム", "ためる"), emptyList())
    private fun web(password: LoginPassword, vararg b: LoginButton, labels: List<String> = emptyList(), host: String? = "cam.ana.co.jp") =
        LoginFrame("com.android.chrome", setOf("url_bar"), labels, b.toList(), password, 600, host)
    private val sheet = LoginFrame("com.google.android.gms", emptySet(), listOf("保存されているパスワード"), listOf(LoginButton("続行", 1400, 3)))
    private val submit = LoginButton("ログイン", 700, 5)

    @Test fun theWelcomePageIsRecognisedAndNothingElseIs() {
        assertTrue(StartupPolicy.signedOut(welcome.pkg, welcome.labels, welcome.ids))
        assertFalse(StartupPolicy.signedOut(home.pkg, home.labels, home.ids))
        assertFalse(StartupPolicy.signedOut("com.android.chrome", welcome.labels, welcome.ids))
        assertFalse(StartupPolicy.signedOut(StartupPolicy.ANA, listOf("ログイン"), welcome.ids))
        assertTrue(TaskFailureText.short("启动（" + StartupPolicy.SIGNED_OUT_TAG + "）").contains("Telegram"))
    }

    /** Pages in order; a press moves to the next one. */
    private class Fake(val pages: List<LoginFrame?>) : LoginPort {
        var at = 0; var clock = 0L; val did = mutableListOf<String>(); var stop = false; var sent = true
        override fun now() = clock
        override fun stopped() = stop
        override suspend fun frame() = pages[at]
        private fun act(what: String): Boolean { did.add(what); if (sent && at < pages.lastIndex) at++; return sent }
        override suspend fun openLogin() = act("welcome")
        override suspend fun press(b: LoginButton) = act(b.label)
        override suspend fun focusPassword() = act("focus")
        override suspend fun pause(ms: Long) { clock += ms }
    }
    private fun run(vararg pages: LoginFrame?) = Fake(pages.toList()).let { it to runBlocking { LoginSequence(it).run() } }

    @Test fun signsInWithWhatThePhoneSaved() {
        run(welcome, web(LoginPassword.FILLED, LoginButton("ログイン", 100, 1), submit), home).let { (f, r) -> assertTrue(r.ok); assertEquals(listOf("welcome", "ログイン"), f.did) }
        run(welcome, web(LoginPassword.EMPTY, submit), sheet, web(LoginPassword.FILLED, submit), home).let { (f, r) ->
            assertTrue(r.ok); assertEquals(listOf("welcome", "focus", "続行", "ログイン"), f.did) }
        run(home).let { (f, r) -> assertTrue(r.ok); assertTrue(f.did.isEmpty()) }
    }
    @Test fun aPasswordIsNeverSentTwice() {
        val form = web(LoginPassword.FILLED, submit)
        run(welcome, form, form).let { (f, r) -> assertFalse(r.ok); assertEquals(listOf("welcome", "ログイン"), f.did) }
        run(welcome, form, web(LoginPassword.FILLED, submit, labels = listOf("パスワードが正しくありません"))).let { (f, r) ->
            assertEquals(LoginOutcome(false, "refused"), r); assertEquals(1, f.did.count { it == "ログイン" }) }
        run(welcome, welcome).let { (f, r) -> assertEquals("back_to_welcome", r.reason); assertEquals(listOf("welcome"), f.did) }
    }
    @Test fun stopsAtACodeAForeignSiteAnUnfilledPasswordAndTheAccountProtection() {
        assertEquals("code", run(welcome, web(LoginPassword.NONE, LoginButton("次へ", 700, 1), labels = listOf("ワンタイムパスワードを入力"))).second.reason)
        assertEquals("host", run(welcome, web(LoginPassword.FILLED, submit, host = "ana.co.jp.example.com")).second.reason)
        run(welcome, web(LoginPassword.EMPTY, submit), web(LoginPassword.EMPTY, submit)).let { (f, r) -> assertEquals("password_empty", r.reason); assertEquals(listOf("welcome", "focus"), f.did) }
        assertEquals("safety", run(welcome, null).second.reason)
    }
    @Test fun anUnknownPageIsLeftAloneAndAnUnknownAnaPageGoesToTheNormalStart() {
        val unknown = web(LoginPassword.NONE, LoginButton("同意する", 700, 1), LoginButton("保存", 800, 2))
        run(welcome, unknown).let { (f, r) -> assertEquals("unknown_page", r.reason); assertEquals(listOf("welcome"), f.did) }
        val notice = LoginFrame(StartupPolicy.ANA, setOf("image_close", "content"), listOf("お知らせ"), emptyList())
        assertEquals(LoginOutcome(true, "handed_over"), run(welcome, web(LoginPassword.FILLED, submit), notice).second)
        // Another app's own button is never pressed, and nothing is pressed before the welcome page.
        assertEquals(LoginStep.WAIT, LoginScreenPolicy.decide(LoginFrame("com.android.settings", emptySet(), emptyList(), listOf(LoginButton("OK", 1, 0))), setOf("welcome")).step)
        assertEquals(LoginStep.WAIT, LoginScreenPolicy.decide(sheet, emptySet()).step)
    }
    @Test fun stoppingAndUnsentPressesAreBounded() {
        val f = Fake(listOf(welcome)).apply { stop = true }; assertEquals("stopped", runBlocking { LoginSequence(f).run() }.reason); assertTrue(f.did.isEmpty())
        val g = Fake(listOf(welcome)).apply { sent = false }; assertFalse(runBlocking { LoginSequence(g).run() }.ok); assertTrue(g.clock < LoginSequence.TOTAL_MS)
    }
    @Test fun aSavedPageCarriesNoAccount() {
        assertEquals("[MAIL] さん 会員番号 [NUMBER]", LoginScreenPolicy.mask("a.b@example.com さん 会員番号 1234 567 890"))
        assertEquals("残り3回", LoginScreenPolicy.mask("残り3回"))
    }
}
