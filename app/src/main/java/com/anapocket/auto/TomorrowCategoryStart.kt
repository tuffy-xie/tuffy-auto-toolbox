package com.anapocket.auto

/**
 * H14 R5c: 12/05 20:38 real run — ANA's 明日 category strip has no 「すべて」 chip (it starts at ANA, one category is
 * already selected) and every page failed with category_all_reset_not_observed. Only on the 明日 date (dayOffset 1),
 * when no 「すべて」 is visible and the strip's own scrollable node offers a forward action but no backward action (it is
 * at its start), the pass may scan the strip without the 「すべて」 reset. Anything else keeps the old refusal.
 *
 * Without the reset a category is already selected, so the tiles are classified strictly (Codex review R5c-1): every tile
 * must be clearly selected or clearly unselected; one unclear tile (partly covered, animating, dimmed) refuses any tap.
 * Thresholds come from the real ANA 2.3.4 samples in test resources: unselected icons are 77–82 % white with 4.6–9.1 %
 * own colour; selected tiles are 10–13 % white with 72–76 % own colour.
 */
object TomorrowCategoryStart {
    /** [stripActions]: the action ids of each scrollable node that fills at least half of the observed strip. */
    fun withoutAllChip(dayOffset:Int, allVisible:Boolean, stripActions:List<List<Int>>, backward:Set<Int>, forward:Set<Int>):Boolean =
        dayOffset==1 && !allVisible && backward.isNotEmpty() && forward.isNotEmpty() && stripActions.isNotEmpty() &&
            stripActions.none { ids -> ids.any { it in backward } } && stripActions.any { ids -> ids.any { it in forward } }

    /**
     * Indexes of the tiles to classify. ANA's chips all have one width; a narrower one is clipped by an end of the visible
     * strip, so it is neither counted nor tapped until the strip has moved it fully into view (Codex review R5c-2).
     */
    fun fullTiles(widths:List<Int>):List<Int> {
        val widest=widths.maxOrNull()?:return emptyList()
        return widths.indices.filter{widths[it]>=widest*.9}
    }
    enum class Kind { SELECTED, UNSELECTED, UNCLEAR }
    /** SELECTED: [cat] is the selected one. UNSELECTED: [cat] is the icon shown, null for a non-travel tile (train, …). */
    data class Tile(val kind:Kind, val cat:Cat?=null)
    val UNCLEAR=Tile(Kind.UNCLEAR)

    const val SELECTED_MIN=.65; const val SELECTED_WHITE_MAX=.20
    const val ICON_WHITE_MIN=.70; const val ICON_MIN=.02; const val ICON_MAX=.15

    /**
     * A real icon glyph is centred (samples: centre .46–.53) and spans .30–.52 of the tile; the coloured remainder of a
     * partly covered selected tile is an edge band spanning the whole tile, so it can never pass as an icon.
     */
    fun iconShape(box:DoubleArray?):Boolean = box!=null&&box.size==4&&box[0] in .35..0.65&&box[1] in .35..0.65&&
        box[2] in .20..0.70&&box[3] in .20..0.70
    fun tile(white:Double, fractions:Map<Cat,Double>, shapeOk:(Cat)->Boolean):Tile {
        val selected=fractions.filterValues{it>=SELECTED_MIN}.keys
        if(white<=SELECTED_WHITE_MAX&&selected.size==1)return Tile(Kind.SELECTED,selected.single())
        if(white>=ICON_WHITE_MIN&&fractions.values.all{it<=ICON_MAX}){
            val icons=fractions.filterValues{it>=ICON_MIN}.keys
            return when(icons.size){0->Tile(Kind.UNSELECTED,null);1->if(shapeOk(icons.single()))Tile(Kind.UNSELECTED,icons.single()) else UNCLEAR;else->UNCLEAR}
        }
        return UNCLEAR
    }
    fun tile(width:Int, height:Int, pixels:IntArray):Tile = if(width<=0||height<=0||pixels.size!=width*height)UNCLEAR else
        tile(CategoryChipVision.whiteFraction(pixels),Cat.values().associateWith{CategoryChipVision.fraction(it,pixels)})
            {c->iconShape(CategoryChipVision.glyphBox(c,width,height,pixels))}

    enum class Action { ACCEPT, TAP, SCAN_ON, REFUSE }
    data class Decision(val action:Action, val index:Int=-1, val reason:String="")
    fun decide(target:Cat, tiles:List<Tile>):Decision {
        if(tiles.isEmpty())return Decision(Action.REFUSE,reason="no_tiles")
        if(tiles.any{it.kind==Kind.UNCLEAR})return Decision(Action.REFUSE,reason="tile_unclear")
        val selected=tiles.indices.filter{tiles[it].kind==Kind.SELECTED}
        if(selected.size>1)return Decision(Action.REFUSE,reason="multiple_selected")
        if(selected.size==1&&tiles[selected.single()].cat==target)return Decision(Action.ACCEPT,selected.single())
        val icons=tiles.indices.filter{tiles[it].kind==Kind.UNSELECTED&&tiles[it].cat==target}
        return when(icons.size){0->Decision(Action.SCAN_ON);1->Decision(Action.TAP,icons.single());else->Decision(Action.REFUSE,reason="target_ambiguous")}
    }
    /** After the tap: every tile clear, exactly one selected, it is [target], and it is the tile that was tapped. */
    fun tappedSelected(target:Cat, tiles:List<Tile>, tapped:Int):Boolean =
        tiles.none{it.kind==Kind.UNCLEAR} && tiles.indices.filter{tiles[it].kind==Kind.SELECTED}==listOf(tapped) &&
            tiles.getOrNull(tapped)?.cat==target
    /**
     * 12/06 19:53 real run (B18d): after BIKE / CAR was tapped ANA scrolled the strip, so the tapped bounds no longer held
     * that tile and both pages failed with category_selection_not_verified although the next page saw SELECTED:BIKE.
     * Accepted with the same strict reading as [decide]'s ACCEPT: every tile clear, exactly one selected, and it is [target].
     */
    fun selectedAfterStripMoved(target:Cat, tiles:List<Tile>):Boolean = decide(target,tiles).action==Action.ACCEPT
    /** The visible regular cards must not all belong to another category (an empty or unparsable list says nothing). */
    fun listAgrees(target:Cat, parsed:List<Cat>):Boolean = parsed.isEmpty() || target in parsed
}
