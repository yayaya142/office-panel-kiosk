package com.officepanel.kiosk

enum class DashboardPhase(val wire:String){IDLE("idle"),LOADING("loading"),READY("ready"),RETRY("retrying")}
/** Main-thread state; callbacks from destroyed WebViews must be discarded by their caller. */
class DashboardRecovery {
    var phase=DashboardPhase.IDLE;private set
    var generation=0;private set
    var navigation:String?=null;private set
    private val backoff=Backoff()
    fun begin():Int{phase=DashboardPhase.LOADING;navigation=null;return ++generation}
    fun started(url:String):Int{
        if(phase!=DashboardPhase.LOADING)begin()
        navigation=url
        return generation
    }
    fun canFinish(url:String)=phase==DashboardPhase.LOADING && navigation==url
    fun ready(){phase=DashboardPhase.READY;navigation=null;generation++;backoff.reset()}
    fun fail():Long?{
        if(phase==DashboardPhase.RETRY)return null
        phase=DashboardPhase.RETRY;navigation=null;generation++
        return backoff.take()
    }
    fun invalidate(){phase=DashboardPhase.IDLE;navigation=null;generation++}
    fun resetBackoff(){backoff.reset()}
    fun current(id:Int)=generation==id
}
