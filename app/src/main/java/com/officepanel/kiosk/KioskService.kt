package com.officepanel.kiosk

import android.app.*
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.*
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.net.wifi.WifiManager
import android.os.*
import android.view.Display
import org.json.JSONObject
import java.time.LocalDateTime
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class KioskAdmin:DeviceAdminReceiver()
class BootReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action !in listOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val c=Config(context)
        if(c.configured && c.enabled) {
            runCatching { context.startForegroundService(Intent(context,KioskService::class.java)) }
            val d=context.getSystemService(DevicePolicyManager::class.java)
            if(d.isDeviceOwnerApp(context.packageName) && c.managed) runCatching {
                context.startActivity(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}

class KioskService:Service(),ApiActions {
    private lateinit var config:Config
    private lateinit var pm:PowerManager
    private lateinit var dpm:DevicePolicyManager
    private lateinit var policy:ScreenPolicy
    private lateinit var cpu:PowerManager.WakeLock
    private lateinit var wifi:WifiManager.WifiLock
    private val main=Handler(Looper.getMainLooper())
    private var server:LocalServer?=null
    private var port=0
    private var started=SystemClock.elapsedRealtime()
    private var lastPower=Long.MIN_VALUE/2
    private var lastWake=0L
    private var lastTouch=Long.MIN_VALUE/2
    private var lastActual=false
    private var pendingDaily=false
    private var wakePendingUntil=0L
    fun consumeWake():Boolean { val p=SystemClock.elapsedRealtime()<wakePendingUntil; wakePendingUntil=0; return p }
    @Volatile private var listening=false
    val isListening get()=listening
    private val screenCommandLock=Any()
    val admin by lazy { ComponentName(this,KioskAdmin::class.java) }
    val owner get()=dpm.isDeviceOwnerApp(packageName)
    val locked get()=getSystemService(ActivityManager::class.java).lockTaskModeState==ActivityManager.LOCK_TASK_MODE_LOCKED
    val actualOn get()=pm.isInteractive && getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.state==Display.STATE_ON
    private val screenReceiver=object:BroadcastReceiver(){
        override fun onReceive(c:Context,i:Intent){
            val now=SystemClock.elapsedRealtime()
            when(i.action) {
                Intent.ACTION_POWER_CONNECTED -> {
                    lastPower=now
                    if(!policy.desiredOn && actualOn && now-lastWake<5_000 && lastTouch<lastWake) {
                        policy.command(false); policy.observed(true,now)
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    lastWake=now
                    policy.observed(true,now,now-lastPower>5_000)
                    updateActivity(true)
                }
                Intent.ACTION_SCREEN_OFF -> { policy.observed(false,now); updateActivity(false) }
            }
        }
    }
    private val tick=object:Runnable{
        override fun run() {
            val now=SystemClock.elapsedRealtime()
            val actual=actualOn
            if(actual!=lastActual) {
                if(actual) lastWake=now
                policy.observed(actual,now,actual && now-lastPower>5_000)
                lastActual=actual
                updateActivity(actual)
            }
            if(policy.shouldSleep(now,actual)) {
                if(!sleep()) { policy.command(false); policy.observed(true,now); SafeLog.add("Automatic screen-off failed") }
            }
            if(!actual && config.configured) {
                val local=LocalDateTime.now()
                if(local.toLocalTime()>=java.time.LocalTime.parse(config.refresh) && config.lastRefresh!=local.toLocalDate().toString()) {
                    val a=MainActivity.current
                    if(a!=null && !a.settingsOpen) { a.reloadDashboard(true); config.lastRefresh=local.toLocalDate().toString(); pendingDaily=false; SafeLog.add("Daily refresh requested") }
                    else pendingDaily=true
                }
            }
            main.postDelayed(this,1000)
        }
    }
    override fun onCreate(){
        super.onCreate()
        SafeLog.initialize(this)
        instance=this
        config=Config(this); pm=getSystemService(PowerManager::class.java); dpm=getSystemService(DevicePolicyManager::class.java)
        policy=ScreenPolicy(config.desired)
        started=SystemClock.elapsedRealtime()
        val nm=getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("receiver","Local screen control",NotificationManager.IMPORTANCE_LOW))
        val pi=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification=Notification.Builder(this,"receiver").setSmallIcon(R.drawable.ic_kiosk).setContentTitle("Office Panel Kiosk").setContentText("Local screen control is running").setContentIntent(pi).setOngoing(true).build()
        if(Build.VERSION.SDK_INT>=34) startForeground(1,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1,notification)
        cpu=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"OfficePanel:receiver").apply { setReferenceCounted(false); acquire() }
        wifi=(applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF,"OfficePanel:network").apply { setReferenceCounted(false); acquire() }
        val filter=IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_POWER_CONNECTED) }
        if(Build.VERSION.SDK_INT>=33) registerReceiver(screenReceiver,filter,Context.RECEIVER_EXPORTED) else registerReceiver(screenReceiver,filter)
        lastActual=actualOn
        policy.observed(lastActual,SystemClock.elapsedRealtime())
        if(config.configured && config.enabled) restartServer()
        main.post(tick)
        SafeLog.add("Control service started")
    }
    override fun onStartCommand(i:Intent?,flags:Int,id:Int):Int {
        if(!config.enabled || !config.configured){ stopSelf(); return START_NOT_STICKY }
        if(port!=config.port || server==null) restartServer()
        if(i==null && owner && config.managed) runCatching { startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return START_STICKY
    }
    override fun onBind(intent:Intent?)=null
    override fun onDestroy(){
        main.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(screenReceiver) }
        server?.close(); listening=false
        if(::wifi.isInitialized && wifi.isHeld) wifi.release()
        if(::cpu.isInitialized && cpu.isHeld) cpu.release()
        if(instance===this) instance=null
        SafeLog.add("Control service stopped")
        super.onDestroy()
    }
    fun restartServer():Boolean {
        if(port==config.port && server!=null) return true
        return try {
            val new=LocalServer(config.port,ApiRouter({config.token},this),SafeLog::add)
            server?.close(); server=new; port=config.port; listening=true
            SafeLog.add("Local HTTP listener ready"); true
        } catch(_:Exception){ SafeLog.add("HTTP port unavailable"); false }
    }
    fun touched() {
        lastTouch=SystemClock.elapsedRealtime()
        policy.touch(lastTouch,actualOn)
    }
    fun attach(a:MainActivity){
        a.applyScreenState(actualOn,policy.desiredOn)
        if(pendingDaily && !actualOn && !a.settingsOpen){ a.reloadDashboard(true); config.lastRefresh=LocalDateTime.now().toLocalDate().toString(); pendingDaily=false }
    }
    private fun updateActivity(on:Boolean){ MainActivity.current?.applyScreenState(on,policy.desiredOn) }
    private fun sleep():Boolean=try {
        if(!dpm.isAdminActive(admin)) false else { dpm.lockNow(); true }
    } catch(_:Exception){ false }
    @Suppress("DEPRECATION")
    private fun wake():Boolean=try {
        val a=MainActivity.current
        wakePendingUntil=SystemClock.elapsedRealtime()+5000
        // Device owner can start an activity from background. Screen wake lock is a fallback
        // for API 28–30; deprecated on newer releases, where activity setTurnScreenOn is preferred.
        if(Build.VERSION.SDK_INT<=32) pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,"OfficePanel:screen").acquire(3500L)
        a?.prepareWake()
        startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("wake",true))
        true
    } catch(_:Exception){ false }
    private fun <T> ui(block:()->T):T {
        if(Looper.myLooper()==Looper.getMainLooper()) return block()
        val f=FutureTask(block); main.post(f)
        return try { f.get(4,TimeUnit.SECONDS) } catch(e:Exception){ f.cancel(false); throw e }
    }
    private fun snapshot():JSONObject {
        val battery=registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level=battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
        val scale=battery?.getIntExtra(BatteryManager.EXTRA_SCALE,100) ?: 100
        val charging=(battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED,0) ?: 0)!=0
        return JSONObject().put("screen_on",actualOn).put("desired_on",config.desired)
            .put("dashboard_loaded",MainActivity.current?.dashboardLoaded==true).put("battery_percent",if(level>=0 && scale>0) level*100/scale else JSONObject.NULL)
            .put("charging",charging).put("device_owner",owner).put("lock_task_active",locked)
            .put("version","0.1.0").put("uptime_seconds",(SystemClock.elapsedRealtime()-started)/1000)
            .put("brightness",config.brightness).put("api_listening",listening)
            .put("battery_exempt",pm.isIgnoringBatteryOptimizations(packageName))
    }
    override fun status()=ui { ApiReply(200,snapshot().toString()) }
    override fun screen(on:Boolean):ApiReply=synchronized(screenCommandLock) {
        val result=ui {
            if(!on && !dpm.isAdminActive(admin)) return@ui "device_admin_required"
            config.desired=on; policy.command(on)
            updateActivity(actualOn)
            if(actualOn==on) {
                if(on && MainActivity.current?.isInForeground!=true) { if(!wake()) return@ui "wake_failed" }
                if(on && MainActivity.current?.settingsOpen==true) MainActivity.current?.prepareWake()
                return@ui ""
            }
            if(on) { if(wake()) "" else "wake_failed" } else { if(sleep()) "" else "lock_failed" }
        }
        if(result.isNotEmpty()) return@synchronized ui { ApiReply(409,snapshot().put("error",result).toString()) }
        val until=SystemClock.elapsedRealtime()+3000
        while(SystemClock.elapsedRealtime()<until && actualOn!=on) Thread.sleep(60)
        if(on) while(SystemClock.elapsedRealtime()<until && MainActivity.current?.isInForeground!=true) Thread.sleep(60)
        ui {
            val achieved=actualOn==on && (!on || (MainActivity.current?.isInForeground==true && !getSystemService(KeyguardManager::class.java).isKeyguardLocked))
            SafeLog.add(if(achieved) "Screen command completed" else "Screen command not confirmed")
            val body=snapshot()
            if(!achieved) body.put("error","screen_transition_not_confirmed")
            ApiReply(if(achieved) 200 else 503,body.toString())
        }
    }
    override fun reload():ApiReply=ui {
        val a=MainActivity.current ?: return@ui errorReply(503,"dashboard_unavailable")
        if(a.settingsOpen) return@ui errorReply(409,"settings_open")
        a.reloadDashboard(!actualOn); SafeLog.add("Dashboard reload requested")
        ApiReply(202,JSONObject().put("accepted",true).toString())
    }
    override fun brightness(level:Int):ApiReply=ui {
        config.brightness=level; MainActivity.current?.applyBrightness()
        ApiReply(200,JSONObject().put("brightness",level).toString())
    }
    companion object { @Volatile var instance:KioskService?=null; private set }
}
