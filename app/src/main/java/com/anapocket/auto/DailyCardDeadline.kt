package com.anapocket.auto

/** ANA renders calendar components without zero padding on single digit days/months. */
object AnaCalendarDate {
    fun same(native: String?, iso: String): Boolean {
        val actual = Regex("^(\\d{4})/(\\d{1,2})/(\\d{1,2})$").matchEntire(native?.trim().orEmpty()) ?: return false
        val expected = iso.split('-').map { it.toIntOrNull() }
        return expected.size == 3 && actual.groupValues.drop(1).map { it.toIntOrNull() } == expected
    }
}
/** Only the exact native deadline of the same card qualifies, never weekly/sponsored titles. */
object DailyCardDeadline {
    fun matches(deadline: String?, date: String): Boolean = deadline?.trim()?.takeIf { it.endsWith("まで") }
        ?.removeSuffix("まで")?.let { AnaCalendarDate.same(it, date) } == true
    /**
     * Codex review 12/06 round 3 (B-A): the deadline names a calendar day (「yyyy/m/dまで」). Non-blank text that does not
     * parse is not a read deadline: it is neither today nor another day, so its card stays 待核实.
     */
    fun readable(deadline: String?): Boolean = Regex("^(\\d{4})/(\\d{1,2})/(\\d{1,2})まで$").matchEntire(deadline?.trim().orEmpty())
        ?.groupValues?.drop(1)?.map { it.toInt() }?.let { (y, m, d) -> runCatching { java.time.LocalDate.of(y, m, d) }.isSuccess } == true
}
/**
 * H14 R4d (missed-item record): why a visible card that looks like a distance task is not taken. Null means it is a
 * recognized same-day card (handled as before) or not a distance card at all. It never selects or joins anything.
 */
object SkippedCardPolicy {
    fun reason(title: String, deadline: String?, date: String): String? {
        if (Dist.parse(title) == null) return null
        if (Cards.fromTodayTitle(title) == null) return when {
            Cards.NON_DAILY.containsMatchIn(title) -> "weekly"
            Regex("アンケート|LIVE|ライブ").containsMatchIn(title) -> "needs_survey_or_live"
            title.contains("徒歩や自転車") || title.contains("合計") || Cards.fromTitle(title) != null -> "compound"
            else -> "title_not_recognized"
        }
        if (deadline.isNullOrBlank()) return "deadline_unreadable"
        return if (DailyCardDeadline.matches(deadline, date)) null else "not_same_day_deadline"
    }
}
object UnknownDailyCardPolicy {
    fun mustReview(title: String, hasDistance: Boolean, modeIcons: Int): Boolean =
        hasDistance && modeIcons == 1 && !Cards.NON_DAILY.containsMatchIn(title) &&
            !title.contains("徒歩や自転車") && Cards.fromTodayTitle(title) == null
}
