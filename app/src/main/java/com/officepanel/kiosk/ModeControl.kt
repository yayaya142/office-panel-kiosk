package com.officepanel.kiosk

import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import kotlin.math.roundToInt

data class ModeObservation(val mode:String,val reason:String="none")

/** Only query launchable apps, never arbitrary intents or unrestricted package visibility. */
object PhotoApps{
    @Suppress("DEPRECATION")
    fun available(context:Context):List<Pair<String,String>> =
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
            .filter{it.activityInfo.packageName!=context.packageName && it.activityInfo.exported && it.activityInfo.enabled}
            .map{it.activityInfo.packageName to it.loadLabel(context.packageManager).toString()}
            .distinctBy{it.first}.sortedBy{it.second.lowercase()}
    fun launch(context:Context,pkg:String):Intent?{
        if(pkg.isEmpty() || pkg==context.packageName)return null
        return context.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
class ModeObserver(private val context:Context){
    private val usage=context.getSystemService(UsageStatsManager::class.java)
    private var cursor=0L
    private var resumed:String?=null
    private var eventTime=0L
    private var lastPoll=0L
    fun allowed():Boolean{
        val ops=context.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        return runCatching{ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,Process.myUid(),context.packageName)==AppOpsManager.MODE_ALLOWED}.getOrDefault(false)
    }
    fun observe(screenOn:Boolean,photo:String):ModeObservation{
        if(!screenOn)return ModeObservation("unknown","screen_off")
        val locked=context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val a=MainActivity.current
        if(a?.isInForeground==true && a.hasWindowFocus() && !a.settingsOpen && (!locked || a.lockedDisplayAllowed)){
            if(a.localSlideshowVisible)return ModeObservation("Photos")
            if(a.config.desiredMode==DisplayMode.PANEL && a.config.dashboardConfigured)return ModeObservation("Panel")
        }
        if(locked)return ModeObservation("unknown","keyguard_locked")
        if(!allowed()){cursor=0;resumed=null;return ModeObservation("unknown","usage_access_required")}
        val now=System.currentTimeMillis()
        val mono=SystemClock.elapsedRealtime()
        if(cursor==0L || now<cursor || mono-lastPoll>=500){
            if(now<cursor){cursor=0;resumed=null;eventTime=0}
            try{
                val events=usage.queryEvents(if(cursor==0L)now-86_400_000 else (cursor-1000).coerceAtLeast(0),now)
                    ?:return ModeObservation("unknown","usage_events_unavailable")
                val e=UsageEvents.Event()
                while(events.hasNextEvent()){
                    events.getNextEvent(e)
                    if(e.timeStamp<eventTime)continue
                    when(e.eventType){
                        UsageEvents.Event.ACTIVITY_RESUMED->{resumed=e.packageName;eventTime=e.timeStamp}
                        UsageEvents.Event.ACTIVITY_PAUSED,UsageEvents.Event.ACTIVITY_STOPPED->if(resumed==e.packageName){resumed=null;eventTime=e.timeStamp}
                    }
                }
                cursor=now;lastPoll=mono
            }catch(_:Exception){cursor=0;resumed=null;return ModeObservation("unknown","usage_events_unavailable")}
        }
        return if(photo.isNotEmpty() && resumed==photo)ModeObservation("Photos")
        else ModeObservation("unknown",if(resumed==null)"foreground_unverified" else "other_app_or_settings")
    }
}
/** Global system brightness is a setting, not a physical backlight measurement. */
object DeviceBrightness{
    fun isAuto(context:Context)=runCatching{
        Settings.System.getInt(context.contentResolver,Settings.System.SCREEN_BRIGHTNESS_MODE,0)==Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    }.getOrDefault(false)
    fun applyMode(context:Context,automatic:Boolean,level:Int):String?{
        if(!Settings.System.canWrite(context))return "write_settings_required"
        return try{
            val mode=if(automatic)Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            if(!Settings.System.putInt(context.contentResolver,Settings.System.SCREEN_BRIGHTNESS_MODE,mode) ||
                Settings.System.getInt(context.contentResolver,Settings.System.SCREEN_BRIGHTNESS_MODE,-1)!=mode)"brightness_mode_not_confirmed"
            else if(automatic)null else apply(context,level)
        }catch(_:Exception){"brightness_write_failed"}
    }

    fun apply(context:Context,level:Int):String?{
        if(!Settings.System.canWrite(context))return "write_settings_required"
        val r=context.contentResolver
        return try{
            if(Settings.System.getInt(r,Settings.System.SCREEN_BRIGHTNESS_MODE,0)!=Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                return "adaptive_brightness_enabled"
            val raw=(level.coerceAtLeast(1)*255/100f).roundToInt()
            if(!Settings.System.putInt(r,Settings.System.SCREEN_BRIGHTNESS,raw) ||
                Settings.System.getInt(r,Settings.System.SCREEN_BRIGHTNESS,-1)!=raw)"brightness_not_confirmed" else null
        }catch(_:Exception){"brightness_write_failed"}
    }
    fun read(context:Context):String=runCatching{
        val r=context.contentResolver
        if(Settings.System.getInt(r,Settings.System.SCREEN_BRIGHTNESS_MODE,0)!=Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)"None"
        else Settings.System.getInt(r,Settings.System.SCREEN_BRIGHTNESS,-1).let{if(it in 0..255)(it*100/255f).roundToInt().toString() else "None"}
    }.getOrDefault("None")
}
