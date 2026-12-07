package com.anapocket.auto

import org.json.JSONObject
import java.util.Locale

/**
 * H14 R5b UI (user 12/05: 「明日任务和今日任务的 UI 怎么摆放」; Codex UI research a1): the home 「明日预约」 card and the
 * records page section. Display only: reads nothing but a file-level snapshot of [TomorrowReserveLog] (the summary each
 * evening pass already writes). Never reads or opens the business ledger (Codex UI review 4), never writes, never
 * schedules, never changes the user's settings.
 */
object TomorrowHome {
    private fun hm(m: Int) = String.format(Locale.US, "%02d:%02d", m / 60, m % 60)

    /** Pure: the evening slots for the user's start time, e.g. 「19:00 / 22:30（23:30 截止）」. */
    fun slots(hour: Int, minute: Int) =
        TomorrowWindowPolicy.slots(TomorrowWindowPolicy.start(hour, minute)).joinToString(" / ") { hm(it) } + "（" + hm(TomorrowWindowPolicy.STOP_MINUTE) + " 截止）"

    /** Pure: the next planned slot from [now] (JST minutes): 「今天 22:30」 or 「明天 19:00」. A plan, not a promise (today's work wins). */
    fun next(now: Int, hour: Int, minute: Int): String {
        val start = TomorrowWindowPolicy.start(hour, minute)
        return TomorrowWindowPolicy.nextSlot(now, start)?.let { "今天 " + hm(it) } ?: ("明天 " + hm(start))
    }

    private val ISO = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    /** Pure: a real calendar day in ISO form (「2026-99-99」 is not). */
    fun validDay(day: String?): Boolean = day != null && ISO.matches(day) && runCatching { java.time.LocalDate.parse(day) }.isSuccess
    /** Pure: 「2026-12-06」 → 「12/06」; anything else → 「—」. */
    fun shortDay(day: String?): String = if (validDay(day)) day!!.substring(5, 7) + "/" + day.substring(8, 10) else "—"

    /**
     * One run day's [TomorrowReserveLog] entry as read for display, in three states: [failed] (could not be read; never shown
     * as 「none」), no entry ([line] null), or an entry with the pass's own [complete] flag.
     */
    data class Pass(val failed: Boolean, val line: String?, val target: String?, val complete: Boolean = false) {
        companion object { val FAILED = Pass(true, null, null); val NONE = Pass(false, null, null) }
    }
    /** Pure: the stored JSON of one day ([raw] null = no entry). Unparseable, or no non-blank string line → [Pass.FAILED]. */
    fun pass(raw: String?): Pass = if (raw == null) Pass.NONE else runCatching {
        val o = JSONObject(raw); val line = (o.opt("line") as? String)?.ifBlank { null }
        if (line == null) Pass.FAILED else Pass(false, line, (o.opt("target") as? String)?.ifBlank { null }, o.opt("complete") == true)
    }.getOrDefault(Pass.FAILED)

    /** Pure: one run day from a [TomorrowReserveLog.displaySnapshot] (null = unreadable; a non-string value maps to null). */
    fun passOf(snapshot: Map<String, String?>?, day: String?): Pass = when {
        snapshot == null || day == null -> Pass.FAILED
        !snapshot.containsKey(day) -> Pass.NONE
        else -> snapshot[day]?.let { pass(it) } ?: Pass.FAILED
    }

    /**
     * Pure: an Android preferences XML file → key to string value; a key of any other type (int, boolean, set, null) maps to
     * null so it is shown as a read failure. Null when the text is not such a file. A document type declaration (the only
     * way to bring in entities or external resources) is refused before parsing.
     */
    fun parsePrefsXml(text: String): Map<String, String?>? = if (text.contains("<!")) null else runCatching {
        val f = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false; isExpandEntityReferences = false }
        val root = f.newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(text))).documentElement
        if (root.tagName != "map") null else {
            val out = LinkedHashMap<String, String?>(); val nodes = root.childNodes
            for (i in 0 until nodes.length) {
                val n = nodes.item(i) as? org.w3c.dom.Element ?: continue
                val key = n.getAttribute("name"); if (key.isEmpty()) continue
                out[key] = if (n.tagName == "string") n.textContent else null
            }
            out
        }
    }.getOrNull()

    /**
     * Pure: the card's right-hand value, from tonight's pass for [target] only. A pass for another day is not this target's;
     * an unreadable log is 「—」, never 「none」.
     */
    fun value(mode: AnaMode, enabled: Boolean, target: String?, today: Pass): String = when {
        // H14 X2 (Codex UI comparison): the mode is named first, so 「仅今日」 never reads as an active reservation; a pass that
        // already ran tonight for this target stays visible behind it (its result is real and may be unfinished).
        !mode.tomorrow -> "未开启" + (if (!today.failed && today.line != null && target != null && today.target == target)
            " · " + (if (today.complete) "今天已完成" else "今天未全部完成") else "")
        today.failed -> "—"
        today.line != null && target != null && today.target == target -> if (today.complete) "今天已完成" else "今天未全部完成"
        !enabled -> "自动预约已关闭"
        else -> "今天尚未运行"
    }

    /** Pure: the card's detail lines: the plan (both switches named when both are off), then the latest pass. */
    fun detail(mode: AnaMode, enabled: Boolean, now: Int, hour: Int, minute: Int, today: Pass, yesterday: Pass): String {
        val plan = when {
            !mode.tomorrow && !enabled -> "未开启：需打开「每日自动运行」，并在「ANA 任务」选「今日+明日」或「只做明日」"
            !mode.tomorrow -> "未开启：在「ANA 任务」选「今日+明日」或「只做明日」后，按设定时段自动预约"
            !enabled -> "自动预约已关闭（「每日自动运行」未开）　时段 " + slots(hour, minute)
            else -> "下次计划：" + next(now, hour, minute) + "　时段 " + slots(hour, minute)
        }
        val last = when {
            today.failed -> "今天记录读取失败"
            today.line != null -> "今天：" + today.line
            yesterday.failed -> "昨天记录读取失败"
            yesterday.line != null -> "昨天：" + yesterday.line
            else -> "暂无预约记录"
        }
        return plan + "\n" + last
    }

    /**
     * H14 X2 (Codex UI comparison 12/06): the home card shows only tonight's pass for [target] (run day = today, its target =
     * tomorrow); last evening's pass is another target day and stays on the records page, never under tomorrow's date.
     */
    fun homeDetail(mode: AnaMode, enabled: Boolean, now: Int, hour: Int, minute: Int, target: String?, today: Pass): String {
        val plan = detail(mode, enabled, now, hour, minute, Pass.NONE, Pass.NONE).substringBefore("\n")
        val last = when {
            today.failed -> "今天记录读取失败"
            today.line != null && target != null && today.target == target -> "今天：" + today.line
            else -> "今天尚无目标 " + shortDay(target) + " 的预约记录（往日记录见「记录」页）"
        }
        return plan + "\n" + last
    }

    /** Pure: the records page section: run day → target day, then that pass's line (or a read failure); newest first. */
    fun record(entries: List<Pair<String?, Pass>>): String =
        entries.filter { it.second.failed || it.second.line != null }.joinToString("\n\n") { (day, p) ->
            if (p.failed) shortDay(day) + " 晚\n记录读取失败" else shortDay(day) + " 晚 → 目标 " + shortDay(p.target) + "\n" + p.line
        }.ifBlank { "暂无明日预约记录" }
}
