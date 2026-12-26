package com.officepanel.kiosk

import java.net.URI

enum class DashboardPhase(val wire:String){IDLE("idle"),LOADING("loading"),READY("ready"),LOGIN_REQUIRED("login_required"),RETRY("retrying")}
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
    /** Only classify a finished, allowed top-level document; never inspect auth parameters or tokens. */
    fun ready(url:String,origin:Origin){
        require(origin.allows(url))
        phase=settledPhase(url,origin);navigation=null;generation++;backoff.reset()
    }
    /** Same-document navigation, unlike main-frame completion, cannot override loading/error state. */
    fun historyUpdated(url:String,origin:Origin){
        if(phase !in listOf(DashboardPhase.READY,DashboardPhase.LOGIN_REQUIRED) || !origin.allows(url))return
        phase=settledPhase(url,origin)
    }
    private fun settledPhase(url:String,origin:Origin)=
        if(HaLoginRoute.matches(url,origin))DashboardPhase.LOGIN_REQUIRED else DashboardPhase.READY
    fun fail():Long?{
        if(phase==DashboardPhase.RETRY)return null
        phase=DashboardPhase.RETRY;navigation=null;generation++
        return backoff.take()
    }
    fun invalidate(){phase=DashboardPhase.IDLE;navigation=null;generation++}
    fun resetBackoff(){backoff.reset()}
    fun current(id:Int)=generation==id
}

/** HA's documented, same-origin OAuth authorization page. No DOM scraping or credential access. */
object HaLoginRoute {
    fun matches(url:String,origin:Origin):Boolean =
        origin.allows(url) && runCatching{URI(url).rawPath in setOf("/auth/authorize","/auth/authorize/")}.getOrDefault(false)
}
