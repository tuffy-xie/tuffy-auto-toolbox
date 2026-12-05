package com.anapocket.auto

/**
 * H14 R5c: 12/05 20:38 real run — ANA's 明日 category strip has no 「すべて」 chip (it starts at ANA, one category is
 * already selected) and every page failed with category_all_reset_not_observed. Only on the 明日 date (dayOffset 1),
 * when no 「すべて」 is visible and the strip's own scrollable node offers no backward action (it is already at its
 * start), the pass may scan the strip without the 「すべて」 reset. Anything else keeps the old refusal.
 */
object TomorrowCategoryStart {
    /** [stripActions]: the action ids of each scrollable node that fills at least half of the observed strip. */
    fun withoutAllChip(dayOffset:Int, allVisible:Boolean, stripActions:List<List<Int>>, backward:Set<Int>):Boolean =
        dayOffset==1 && !allVisible && backward.isNotEmpty() && stripActions.isNotEmpty() &&
            stripActions.none { ids -> ids.any { it in backward } }
    /** A tile already showing [cat]'s selected background is accepted without a tap (a tap could toggle it off). */
    fun alreadySelected(selectedCount:Int):Boolean { check(selectedCount<=1){"category_selected_ambiguous"}; return selectedCount==1 }
}
