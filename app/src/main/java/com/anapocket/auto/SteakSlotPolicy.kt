package com.anapocket.auto

import kotlin.math.abs

/** Which free daily game いきなり！ステーキ currently offers; chosen in the app's check-in settings. */
enum class SteakGame(val label:String) { AUTO("自动识别"), SLOT("老虎机"), DARTS("飞镖");
    companion object { fun of(name:String?)=entries.firstOrNull{it.name==name}?:AUTO }
}
data class SteakEntry(val game:SteakGame,val line:CheckinLine)

enum class SteakSlotOutcome { WIN, LOSE }

/**
 * 12/03 (user): the free daily darts became 「いきなりスロット」 (12月限定, 1日1回 毎日チャレンジ). Observed live on this phone, 720x1650:
 * - entry: a fixed home banner (and one carousel slide) 「いきなりスロット IKINARI SLOT … 1日1回 毎日チャレンジ! 肉マネークーポンがいつもの2倍」;
 * - start page: 「スロットの絵柄をそろえて 肉マネーをGETしよう！」 with one START button (360,1055);
 * - after START three STOP buttons on the same row (165/360/553,1055); only the next one to press is red, the others grey;
 * - result: 「当たり おめでとうございます 2円分の肉マネーを獲得しました！」 with 会員証へ / アプリトップに戻る;
 * - a second entry the same day: 「エラー 本日は既に利用されています。 閉じる」.
 * Pure rules only; CheckinController does the taps.
 */
object SteakSlotPolicy {
    private val slotWord=Regex("スロ[ッツ][ト卜]|SLOT",RegexOption.IGNORE_CASE)
    /** The banner's plain lines; OCR also reads them 「日チャレンジ」 and 「クーボンがつもの2倍」. */
    private val bannerText=Regex("日チャレンジ|つもの2倍")
    /** 12/08-12/17: a tap that opened nothing or an unread banner ended the day at once; the entry is now looked for again. */
    const val ENTRY_PASSES=3
    private val excluded=Regex("スクラッチ|注文|購入|おせち|求人|500円以上")
    private fun plain(t:String)=t.replace(Regex("\\s"),"")
    /** STOP row as a fraction of the width when OCR misses the labels (observed 165/360/553 of 720). */
    val STOP_X=listOf(.229,.5,.768)

    /** The banner line naming the slot, clear of the header and of the fixed mileage card at the bottom. */
    fun homeEntry(lines:List<CheckinLine>,height:Int):CheckinLine? {
        // The stylised スロット logo may not OCR; the banner's 「毎日チャレンジ!」 strip is plain text (年末クーポン祭 says 1日1回 楽しめる, not this).
        val matches=lines.filter{(slotWord.containsMatchIn(it.text)||bannerText.containsMatchIn(plain(it.text)))&&!excluded.containsMatchIn(plain(it.text))&&it.top>height*.08&&it.bottom<height*.72}
        if(matches.isEmpty())return null
        // Two slot banners far apart on one screen (carousel slide + fixed banner): take the lower, fixed one.
        return matches.maxByOrNull{it.y}
    }
    /**
     * User 12/03: recognise which free game the home page offers today. The home banner only picks the entry (its stylised
     * logo OCRs poorly); the page opened behind it decides the flow ([startPage]). Darts and an explicit slot word on one
     * screen name nothing (the carousel may still move); 毎日チャレンジ alone, with no darts banner, is the slot.
     */
    fun autoEntry(lines:List<CheckinLine>,height:Int):SteakEntry? {
        val band=lines.filter{it.top<height*.33&&it.top>height*.07}
        val carousel=if(CheckinReceiptPolicy.dartsEntryCandidate(band.joinToString(" "){it.text}))
            band.firstOrNull{it.text.contains("毎日")||it.text.contains("ダーツ")} else null
        val darts=carousel?:CheckinReceiptPolicy.homeDartsEntry(lines,height)
        val slot=homeEntry(lines,height)
        val explicitSlot=lines.any{slotWord.containsMatchIn(it.text)&&!excluded.containsMatchIn(plain(it.text))&&it.top>height*.08&&it.bottom<height*.72}
        return when{
            darts!=null&&explicitSlot->null
            darts!=null->SteakEntry(SteakGame.DARTS,darts)
            slot!=null->SteakEntry(SteakGame.SLOT,slot)
            else->null
        }
    }
    // ---- 12/23: a game nobody has seen yet (the slot is 「12月限定」). Same rules: free, one press of its one start button. ----
    private val gameWord=Regex("ゲーム|ルーレット|くじ|ガチャ|ビンゴ|サイコロ|みくじ|チャレンジ|抽選|当たる")
    private val dailyWord=Regex("1日1回|毎日|日チャレンジ")
    private val startWord=Regex("^(START|スタート(する)?|ゲーム(を)?スタート|チャレンジ(する)?|挑戦する|あそぶ|遊ぶ|プレイ(する)?|引く|くじを引く|回す|まわす)$",RegexOption.IGNORE_CASE)
    private val goOnWord=Regex("^(STOP|ストップ|止める|とめる|タップ|TAP|引く|めくる|OPEN|開ける|あける|投げる)$",RegexOption.IGNORE_CASE)
    private val notFree=Regex("有料|購入|支払|決済|注文|会員登録|課金")
    /** A home banner naming some daily game. Navigation only: the page behind it must still be [freeGamePage]. */
    fun anyGameEntry(lines:List<CheckinLine>,height:Int):CheckinLine? =lines.filter{it.top>height*.08&&it.bottom<height*.72&&gameWord.containsMatchIn(plain(it.text))}
        .filter{a->val near=lines.filter{abs(it.y-a.y)<height*.06}.joinToString(""){plain(it.text)};dailyWord.containsMatchIn(near)&&!excluded.containsMatchIn(near)}
        .maxByOrNull{it.y}
    fun anyStart(lines:List<CheckinLine>)=lines.filter{startWord.matches(plain(it.text))}.singleOrNull()
    fun freeGamePage(lines:List<CheckinLine>):Boolean {
        val t=lines.joinToString(""){plain(it.text)}
        return anyStart(lines)!=null&&Regex("肉マネー|クーポン").containsMatchIn(t)&&Regex("GET|ゲット|当た|獲得|チャレンジ",RegexOption.IGNORE_CASE).containsMatchIn(t)&&!notFree.containsMatchIn(t)
    }
    /** The one control a started unknown game waits for. */
    fun goOn(lines:List<CheckinLine>)=lines.filter{goOnWord.matches(plain(it.text))}.singleOrNull()
    fun startPage(text:String):Boolean {
        val t=plain(text)
        return (t.contains("スロットの絵柄") ||(t.contains("絵柄")&&t.contains("そろえて"))) && !Regex("有料|購入が必要|支払い|決済").containsMatchIn(t)
    }
    fun startButton(lines:List<CheckinLine>)=lines.filter{plain(it.text).equals("START",true)}.singleOrNull()
    fun stopButtons(lines:List<CheckinLine>)=lines.filter{plain(it.text).equals("STOP",true)}.sortedBy{it.x}
    fun alreadyUsed(text:String):Boolean {
        val t=plain(text)
        return t.contains("本日は既に利用されています")||Regex("本日.{0,6}(既に|すでに).{0,6}利用").containsMatchIn(t)
    }
    fun result(text:String):SteakSlotOutcome? {
        val t=plain(text)
        val resultPage=t.contains("アプリトップに戻る")||t.contains("会員証へ")||t.contains("おめでとう")
        if(!resultPage)return null
        if(Regex("はずれ|ハズレ|残念").containsMatchIn(t))return SteakSlotOutcome.LOSE
        if(t.contains("当たり")||Regex("肉マネーを獲得").containsMatchIn(t))return SteakSlotOutcome.WIN
        return null
    }
    /** The active STOP is red (observed #F26B6B); pressed or waiting ones are grey (#CCCCCC). */
    fun red(argb:Int):Boolean {val r=(argb shr 16) and 0xff;val g=(argb shr 8) and 0xff;val b=argb and 0xff;return r>200&&g<160&&b<160&&r-g>60}
    /** Index of the one red button from samples per button; none or several red names nothing. */
    fun activeStop(samples:List<List<Int>>):Int? {
        val red=samples.indices.filter{i->samples[i].isNotEmpty()&&samples[i].all{red(it)}}
        return red.singleOrNull()
    }
}
