package com.anapocket.auto

/** Classification alone is not permission to write a receipt or send the next viewing. */
internal object Cmd028ExactSettlement {
    enum class Route { HOLD, ORIGINAL_EXACT, QUOTA }
    fun classify(baseline:Int,native:Int):Route=when{
        baseline !in 0 until DAILY_AD_LIMIT->Route.HOLD
        native==DAILY_AD_LIMIT->Route.QUOTA
        native==baseline+1->Route.ORIGINAL_EXACT
        else->Route.HOLD
    }
}
