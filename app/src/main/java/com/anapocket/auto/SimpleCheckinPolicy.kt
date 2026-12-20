package com.anapocket.auto

/**
 * 12/20 (user): two one-step daily check-ins, seen on the phone that day.
 * - Pep Up: the home card 「昨日の歩数」 carries 「ポイント獲得する」. It is greyed out on a day without steps (12/20: 0 steps);
 *   with steps it can be pressed. Only that home button is used (user: no other page).
 * - ANA Mileage Club: opening 「Miles Challenge」 at the top of home is itself the check-in
 *   (page text: 「アクセスのみでも、1日1枚抽選券を獲得！」).
 */
object SimpleCheckinPolicy {
    const val PEPUP_TASK="steps_points"
    const val MILES_TASK="miles_challenge"
    const val PEPUP_NO_STEPS="pepup_no_steps_button_inactive"
    private fun flat(s:String)=s.replace(Regex("\\s"),"")
    fun pepupHome(text:String)=flat(text).let{it.contains("歩数")&&(it.contains("PepUp",true)||it.contains("目標")||it.contains("昨日"))}
    /** The one 「ポイント獲得する」 line inside the page body (not the header, not the bottom tabs). */
    fun pepupButton(lines:List<CheckinLine>,height:Int)=lines.filter{flat(it.text).contains("ポイント獲得")&&it.top>height*.15&&it.bottom<height*.80}.singleOrNull()
    /** Yesterday's steps as printed under 「昨日の歩数」, or null when not read. */
    fun yesterdaySteps(lines:List<CheckinLine>):Int? {
        val head=lines.firstOrNull{flat(it.text).contains("昨日の歩数")}?:return null
        flat(head.text).substringAfter("昨日の歩数").let{Regex("^([0-9][0-9,]*)歩").find(it)?.let{m->return m.groupValues[1].replace(",","").toIntOrNull()}}
        return lines.filter{it.top>=head.top&&it.top-head.bottom<160&&it.left<head.right+120}
            .firstNotNullOfOrNull{Regex("^([0-9][0-9,]*)歩$").find(flat(it.text))?.groupValues?.get(1)?.replace(",","")?.toIntOrNull()}
    }
    /** Nearly the same lines as before the press (OCR may differ in a line or two): nothing opened over the home page. */
    fun samePage(before:List<CheckinLine>,after:List<CheckinLine>):Boolean {
        if(after.isEmpty()||kotlin.math.abs(before.size-after.size)>3)return false
        val old=before.map{flat(it.text)}.toSet()
        return after.count{flat(it.text) in old}>=after.size*.9
    }
    fun pepupReceipt(text:String)=Regex("獲得しました|ポイントを獲得|ポイント獲得済|ポイントをゲット|付与しました|おめでとう|受け取りました|獲得済み").containsMatchIn(flat(text))
    /** The 「Miles Challenge」 pill in the top bar. */
    fun milesEntry(lines:List<CheckinLine>,height:Int)=lines.filter{Regex("Challenge",RegexOption.IGNORE_CASE).containsMatchIn(it.text)&&it.bottom<height*.15}.singleOrNull()
    fun milesHome(text:String)=flat(text).let{it.contains("Challenge",true)&&(it.contains("Miles",true)||it.contains("ANACARD",true)||it.contains("マイル"))}
    fun milesPage(text:String)=flat(text).let{it.contains("抽選券")&&(it.contains("アクセス")||it.contains("ウィークリー")||it.contains("スクラッチ"))}
}
