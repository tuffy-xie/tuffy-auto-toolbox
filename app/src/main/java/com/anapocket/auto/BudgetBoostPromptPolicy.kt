package com.anapocket.auto

/**
 * 11/11 00:44: BIKE 500m stopped at Boost 3/5 with its ad budget used (two official no-gains), and ANA's own
 * "4回目のブーストをしますか？" prompt stayed open. Every later category then failed with
 * startup_popup_blocks_category_navigation and the night's retries ran out.
 * Once the budget is reached, the only allowed action on that prompt is ANA's own "ブーストをやめる",
 * and only when the prompt is provably this task's: next Boost == saved boost + 1 and the same offered reward.
 */
object BudgetBoostPromptPolicy {
    private const val P="us.ana_pocket.ANAPocket:id/"
    /**
     * [reserveZero] (R5b review 4): a reservation stopped by 23:23 right after its video reserve, at 0/5, leaves ANA's
     * 「参加予約ができました！ 1回目のブーストをしますか？」 the same way; the caller binds it by ANA's own ids first.
     */
    fun matches(ids:Set<String>,labels:List<String>,state:String,boost:Int,offeredReward:Int,reserveZero:Boolean=false):Boolean =
        state=="AD_BUDGET_REACHED"&&(boost in 1..4||reserveZero&&boost==0)&&offeredReward>0&&
            listOf("title_count","current_point","button_no","button_no_text").all{P+it in ids}&&
            labels.any{it.trim()=="ブーストをやめる"}&&
            ChallengeSignals.nextBoost(labels)==boost+1&&
            (ChallengeSignals.offeredReward(labels)==offeredReward||labels.any{it.trim()==offeredReward.toString()+"pt"})
}
