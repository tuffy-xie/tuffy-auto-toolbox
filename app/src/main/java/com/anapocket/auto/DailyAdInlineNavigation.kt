package com.anapocket.auto

internal object DailyAdInlineNavigation {
    enum class Page { HOME, EARN, ADS }
    enum class Control { EARN_TAB, ADS_TAB, STEPS_TAB, WATCH }
    data class Frame(val page:Page,val window:Int,val count:Int?=null)
    interface Port {
        fun read():Frame?
        // Native adapter re-reads and binds exactly the expected source and unique visible target before sending.
        fun send(expected:Frame,control:Control):Boolean
        suspend fun waitForPage()
    }
    private suspend fun move(p:Port,from:Frame,control:Control,to:Page):Frame?{
        if(!p.send(from,control))return null
        repeat(10){
            p.waitForPage()
            val now=p.read()?:return null
            if(now.window!=from.window)return null
            if(now.page==to)return now
            if(now.page!=from.page)return null
        }
        return null
    }
    suspend fun open(p:Port):Boolean{
        val first=p.read()?:return false
        val earn=when(first.page){
            Page.ADS->return true
            Page.EARN->first
            Page.HOME->move(p,first,Control.EARN_TAB,Page.EARN)?:return false
        }
        return move(p,earn,Control.ADS_TAB,Page.ADS)!=null
    }
    suspend fun refresh(p:Port):Boolean{
        val f=p.read()?.takeIf {it.page==Page.ADS&&it.count!=null}?:return false
        val earn=move(p,f,Control.STEPS_TAB,Page.EARN)?:return false
        return move(p,earn,Control.ADS_TAB,Page.ADS)!=null
    }
}
