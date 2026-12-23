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
    fun pepupButton(lines:List<CheckinLine>,height:Int):CheckinLine? {
        val body=lines.filter{it.top>height*.15&&it.bottom<height*.80}
        val known=body.filter{flat(it.text).contains("ポイント獲得")}
        if(known.isNotEmpty())return known.singleOrNull()
        // 12/23: the same button under another wording; a finished one (済み / しました) is never a button.
        return body.filter{Regex("^ポイントを?(獲得|受け取|もら|GET|ゲット).{0,3}$",RegexOption.IGNORE_CASE).matches(flat(it.text))&&!Regex("済|しました").containsMatchIn(it.text)}.singleOrNull()
    }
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
    /** 12/21 second step: 「ふれんどウォーク」 page, 「ごほうびをほりほりする」 under the step bar. */
    fun walkButton(lines:List<CheckinLine>,height:Int):CheckinLine? {
        val body=lines.filter{it.top>height*.3&&it.bottom<height*.92}
        val known=body.filter{flat(it.text).contains("ほりほりする")}
        if(known.isNotEmpty())return known.singleOrNull()
        return body.filter{Regex("^ごほうびを.{1,8}(する|もらう|受け取る|GET)$").matches(flat(it.text))}.singleOrNull()
    }
    /** Popup 「3pepポイントGET!!」 (an image; OCR may read only part of it). */
    fun walkReceipt(text:String)=flat(text).let{Regex("pep.{0,3}ポイント|ポイントGET|GET!",RegexOption.IGNORE_CASE).containsMatchIn(it)}
    fun walkAmount(text:String)=Regex("([0-9]{1,3})pep",RegexOption.IGNORE_CASE).find(flat(text))?.groupValues?.get(1)
    /**
     * The button face just left and right of its text: blue (0,100,140) while pressable, light grey once used today.
     * [px] returns ARGB, or null outside the screen.
     */
    fun colouredFace(px:(Int,Int)->Int?,b:CheckinLine):Boolean {
        var coloured=0;var seen=0
        val y0=b.top+(b.bottom-b.top)/4;val y1=b.bottom-(b.bottom-b.top)/4
        for(x in (b.left-26..b.left-8)+(b.right+8..b.right+26))for(y in y0..y1 step 3){
            val c=px(x,y)?:continue;seen++
            val r=c shr 16 and 255;val g=c shr 8 and 255;val bl=c and 255
            if(maxOf(r,g,bl)-minOf(r,g,bl)>60)coloured++
        }
        return seen>0&&coloured*2>seen
    }
    fun pepupReceipt(text:String)=Regex("獲得しました|ポイントを獲得|ポイント獲得済|ポイントをゲット|付与しました|おめでとう|受け取りました|獲得済み").containsMatchIn(flat(text))
    /** The 「Miles Challenge」 pill in the top bar. */
    fun milesEntry(lines:List<CheckinLine>,height:Int):CheckinLine? {
        val top=lines.filter{Regex("Challenge",RegexOption.IGNORE_CASE).containsMatchIn(it.text)&&it.bottom<height*.15}
        if(top.isNotEmpty())return top.singleOrNull()
        // 12/23: the entry moved out of the top bar or is written in kana.
        return lines.filter{Regex("Miles?Challenge|マイルズ?チャレンジ",RegexOption.IGNORE_CASE).containsMatchIn(flat(it.text))&&it.bottom<height*.92}.singleOrNull()
    }
    fun milesHome(text:String)=flat(text).let{(it.contains("Challenge",true)||it.contains("チャレンジ"))&&(it.contains("Miles",true)||it.contains("ANACARD",true)||it.contains("マイル"))}
    fun milesPage(text:String)=flat(text).let{it.contains("抽選券")&&(it.contains("アクセス")||it.contains("ウィークリー")||it.contains("スクラッチ"))}

    /*
     * Weekly missions (user 12/20): every Monday new quizzes appear under 「ウィークリーミッション」; pressing any answer,
     * right or wrong, gives the tickets. An open mission shows 「挑戦する」, an answered one 「挑戦済み」.
     * The quiz pages were not yet seen on 12/20, so the answer/result rules are broad and every step leaves evidence.
     */
    const val MILES_WEEKLY="miles_weekly_quiz"
    fun quizButton(lines:List<CheckinLine>,height:Int)=lines.filter{Regex("^挑戦(する)?[>＞›]?$").matches(flat(it.text))&&it.top>height*.12&&it.bottom<height*.95}.minByOrNull{it.top}
    fun quizDone(text:String)=flat(text).contains("挑戦済み")
    fun quizResult(text:String)=Regex("不正解|正解|残念|ハズレ|おめでとう|獲得しました|ゲットしました|付与しました|獲得済み|もらえました").containsMatchIn(flat(text))
    private val notAnswer=Regex("閉じる|とじる|戻る|キャンセル|利用方法|抽選券|獲得|残り|あと[0-9]|挑戦|ミッション|問題|^Q[0-9.．]*$|^第?[0-9]+問|[？?]$|回答する|決定|次へ|送信|スクラッチ|賞品|ヒント|^[0-9/:：]+$")
    /** Answer candidates: short body lines below the question, topmost first. */
    fun quizOptions(lines:List<CheckinLine>,height:Int)=lines.filter{val t=flat(it.text);t.length in 1..30&&it.top>height*.25&&it.bottom<height*.92&&!notAnswer.containsMatchIn(t)}.sortedBy{it.top}
    fun quizSubmit(lines:List<CheckinLine>)=lines.firstOrNull{Regex("^(回答する|回答|決定|決定する|答える|送信する|OK|次へ)$").matches(flat(it.text))}
    fun quizClose(lines:List<CheckinLine>)=lines.firstOrNull{Regex("^(閉じる|とじる|戻る|一覧に戻る|一覧へ戻る|ミッション一覧へ|ミッション一覧に戻る|OK|TOPへ戻る|トップへ戻る)$").matches(flat(it.text))}
}
