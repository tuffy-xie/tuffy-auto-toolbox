package com.anapocket.auto

import kotlin.math.abs

/**
 * 12/23 (user: 「不管怎么变都能签到」, every check-in app). What the check-ins share so that a changed screen is not a lost day:
 *  1. [repair]: OCR look-alikes (ェ/エ, ッ/ツ, 受/愛, 頁/貢 …) are put back into the words the finders know. Same idea as the
 *     "confusables skeleton" of Unicode UTS #39.
 *  2. [plan]: an unexpected page or popup is left step by step (reload, close word, any ✕, Back, fresh start), then the caller
 *     goes on looking for what it wanted. Same flow as MaaFramework's [JumpBack] / on_error nodes; the ✕ is found by its shape
 *     wherever it is, the idea of PopSweeper (arXiv 2412.02933).
 *  3. [CheckinRetryPolicy]: a check-in that was never sent is tried again the same day.
 * Nothing here presses an offer: only close, decline and reload controls. A sent check-in is never sent again.
 */
object CheckinAdapt {
    /** Characters the recognizer mixes up on this phone; the first of a group stands for all of them. */
    private val LOOKALIKES=listOf("エェ","ツッシ","ヨョ","ヤャ","ユュ","アァ","イィ","オォ","つっ","よょ","やゃ","ゆゅ","ホボポ","ハバパ","ヒビピ","フブプラ",
        "ンソ","カガ","クグ","タダ","テデ","ー一-—―‐−ｰ","頁页貢","受愛","獲穫","酬謝","済济","亭享","ロ口")
    private val skeleton:Map<Char,Char> = HashMap<Char,Char>().also{m->LOOKALIKES.forEach{g->g.forEach{c->m.putIfAbsent(c,g[0])}}}
    private fun bone(s:String)=buildString(s.length){s.forEach{append(skeleton[it]?:it)}}
    private val WORDS=listOf("ウィークリーミッション","今日のボーナスくじ","連続チェックイン","チェックイン","今すぐ受け取る","受け取り済み","受け取ろう","受け取る","獲得ポイント","ポイント獲得",
        "あなたのポイント","ボーナス報酬","ガラガラポン","ピックアップ","アンロック","獲得しました","獲得する","今すぐ予約","予約済み","食堂にゃん亭","ミッション","チャレンジ",
        "スロット","ダーツ","スタート","ストップ","クーポン","ポイント","ギフト","挑戦済み","挑戦する","抽選券","ほりほりする","再読み込み","閉じる","報酬","首頁")
        .distinct().sortedByDescending{it.length}.map{it to bone(it)}
    /** Same length and position as before; only look-alike characters inside a known word change. */
    fun repair(text:String):String {
        val b=bone(text);var out:StringBuilder?=null
        for((word,key) in WORDS){
            var i=b.indexOf(key)
            while(i>=0){
                if(!text.startsWith(word,i)){val o=out?:StringBuilder(text).also{out=it};for(k in word.indices)o.setCharAt(i+k,word[k])}
                i=b.indexOf(key,i+key.length)
            }
        }
        return out?.toString()?:text
    }
    private fun flat(s:String)=s.replace(Regex("\\s"),"")

    // ---- leaving an unexpected page ----
    enum class Kind { RELOAD, DISMISS, CROSS, BACK, RELAUNCH }
    data class Move(val kind:Kind,val target:CheckinLine?=null){
        val key get()=kind.name+(target?.let{":"+it.x/24+":"+it.y/24}?:"")
    }
    private val reloadWord=Regex("^(再読み込み|再読込|リロード|再試行|リトライ|更新)(する)?$")
    private val declineWord=Regex("^(閉じる|とじる|あとで|後で|今はしない|今はスキップ|スキップ|いいえ|許可しない|また今度|次回|キャンセル|[×✕✖xX])$")
    private val okWord=Regex("^(OK|了解|わかりました|確認しました)$",RegexOption.IGNORE_CASE)
    /** An OK on a page with one of these may agree to something, so it is left alone. */
    private val commitWord=Regex("インストール|購入|同意|規約|登録|支払|決済|課金|有料|申し?込|送信|連絡先|招待|シェア|参加|許可|位置情報|削除|退会|ログアウト")
    fun controls(lines:List<CheckinLine>):List<Move> {
        val reload=lines.filter{reloadWord.matches(flat(it.text))}.map{Move(Kind.RELOAD,it)}
        val decline=lines.filter{declineWord.matches(flat(it.text))}.map{Move(Kind.DISMISS,it)}
        val ok=if(lines.any{commitWord.containsMatchIn(flat(it.text))})emptyList() else lines.filter{okWord.matches(flat(it.text))}.map{Move(Kind.DISMISS,it)}
        return reload+decline+ok
    }
    /**
     * The next step out of a page that is not the wanted one, or null when nothing is left. A control is pressed at most twice.
     * [soft]: the page itself is still wanted (only something lies over it), so neither Back nor a fresh start is used.
     */
    fun plan(lines:List<CheckinLine>,crosses:List<CheckinLine>,used:Map<String,Int>,soft:Boolean):Move? {
        (controls(lines)+crosses.map{Move(Kind.CROSS,it)}).firstOrNull{(used[it.key]?:0)<2}?.let{return it}
        if(soft)return null
        return LADDER.getOrNull((used[Kind.BACK.name]?:0)+(used[Kind.RELAUNCH.name]?:0))?.let{Move(it)}
    }
    private val LADDER=listOf(Kind.BACK,Kind.RELAUNCH,Kind.BACK,Kind.BACK,Kind.RELAUNCH)
    /** The page is unchanged apart from a clock, a timer or a small animation. */
    fun same(a:List<CheckinLine>,b:List<CheckinLine>):Boolean {
        if(a.isEmpty()||b.isEmpty())return a.size==b.size
        val old=a.map{flat(it.text)}.toSet()
        return b.count{flat(it.text) in old}>=b.size*.7&&abs(a.size-b.size)<=maxOf(3,a.size/4)
    }
    /**
     * Close crosses by shape: two diagonal strokes, light on dark or dark on light, alone on a plain round or square ground.
     * Checked on 150 saved screenshots of this phone (popups of TikTok, ANA and Pep Up); a × inside a sentence is refused
     * because its text line covers it. Best (largest) first. [lum] is width*height luminance.
     */
    fun crosses(lum:IntArray,w:Int,h:Int,lines:List<CheckinLine>):List<CheckinLine> {
        if(lum.size<w*h)return emptyList()
        val clusters=mutableListOf<MutableList<Pair<Int,Int>>>()
        for(y in 64 until h-90)for(x in 30 until w-30){
            if(!crossAt(lum,w,x,y))continue
            val c=clusters.firstOrNull{g->val p=g.last();abs(p.second-y)<=8&&abs(p.first-x)<=10}
            if(c!=null)c.add(x to y) else clusters.add(mutableListOf(x to y))
        }
        return clusters.filter{it.size>=4}.sortedByDescending{it.size}.map{c->c.sumOf{it.first}/c.size to c.sumOf{it.second}/c.size}
            .filter{(x,y)->lines.none{flat(it.text).length>=3&&x in it.left-6..it.right+6&&y in it.top-6..it.bottom+6}}
            .map{(x,y)->CheckinLine("close",x-18,y-18,x+18,y+18)}
    }
    private val RADII=intArrayOf(7,9,11,13)
    private val RINGS=RADII.map{r->val q=(r*1.9).toInt();IntArray(32){k->val a=(k/2)*Math.PI/8;Math.round(q*(if(k%2==0)Math.cos(a) else Math.sin(a))).toInt()}}
    private fun crossAt(l:IntArray,w:Int,x:Int,y:Int):Boolean {
        val i=y*w+x;val c=l[i]
        for(n in RADII.indices){
            val r=RADII[n]
            val e=l[i+r];if(abs(c-e)<=60)continue
            val o=l[i-r];val s=l[i+r*w];val t=l[i-r*w]
            val hi=maxOf(maxOf(e,o),maxOf(s,t));val lo=minOf(minOf(e,o),minOf(s,t));val bg=(hi+lo)/2
            if(hi-lo>=50||abs(c-bg)<=70)continue
            val d=maxOf(3,(r*.75).toInt());val m=d/2
            fun ink(dx:Int,dy:Int)=abs(l[i+dy*w+dx]-c)<55
            if(!(ink(-d,-d)&&ink(d,-d)&&ink(-d,d)&&ink(d,d)&&ink(-m,-m)&&ink(m,-m)&&ink(-m,m)&&ink(m,m)))continue
            val ring=RINGS[n];var plain=true;var k=0
            while(k<32){if(abs(l[i+ring[k+1]*w+ring[k]]-bg)>=45){plain=false;break};k+=2}
            if(plain)return true
        }
        return false
    }
}

/** Same-day second chances for check-ins that were never sent. */
object CheckinRetryPolicy {
    /** One at once from a fresh start, one 12 minutes later, one an hour later (12/20: Rakuten's own server was down). */
    val DELAY_MINUTES=listOf(0,12,60)
    data class Row(val task:String,val state:String,val reserved:Boolean,val phase:String,val reason:String)
    /** Official or inferred "nothing to do today": trying again cannot change it. */
    private val settled=setOf(SimpleCheckinPolicy.PEPUP_NO_STEPS,"weekly_quiz_none_open",TikTokCheckinPolicy.UNLOCK_NOT_OFFERED,
        TikTokCheckinPolicy.CLAIM_ABSENT,"paid_or_ineligible_game")
    private val open=setOf("BLOCKED","FAILED","UNCONFIRMED")
    fun unsent(r:Row)=r.state in open&&(!r.reserved||r.phase=="ENTRY_RESERVED"||r.reason==TikTokCheckinPolicy.COLLECT_NOT_PRESSED)&&r.reason !in settled
    /** Minutes until the next try, or null when there is none. [cut]: the run hit its time limit before every task had a turn. */
    fun next(rows:List<Row>,used:Int,hold:Boolean,cut:Boolean):Int? =
        if(hold||used !in DELAY_MINUTES.indices||!(cut||rows.any{unsent(it)}))null else DELAY_MINUTES[used]
    private val oneShot=setOf("lottery1","lottery2","bonus","darts")
    /** A started draw or game whose result is still open is never left by Back or a fresh start. */
    fun mayLeave(rows:List<Row>)=rows.none{it.task in oneShot&&it.phase=="START_SUBMITTED"&&it.state !in setOf("SUCCESS","ALREADY_DONE")}
}
