package com.officepanel.kiosk

import android.app.*
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.*
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.*
import android.view.Display
import org.json.JSONObject
import android.provider.Settings
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class KioskAdmin:DeviceAdminReceiver()
class BootReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action !in listOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED))return
        val c=Config(context)
        if(c.receiverNeeded){
            SafeLog.initialize(context)
            SafeLog.add("Boot/package replacement: receiver start requested; paused=${c.paused}; uptime_ms=${SystemClock.elapsedRealtime()}")
            runCatching{context.startForegroundService(Intent(context,KioskService::class.java).setAction(KioskService.RESTORE_AFTER_BOOT))}
                .onFailure{SafeLog.add("Boot receiver start blocked by Android")}
            // The boot broadcast is post-first-unlock; never move credentials to Direct Boot storage.
            // Start only our own already-lit kiosk surface, independently of MQTT/receiver initialization.
            val keyguard=context.getSystemService(KeyguardManager::class.java)
            val pm=context.getSystemService(PowerManager::class.java)
            val display=context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            val maintenance=MainActivity.current?.maintenanceActive==true
            val canShow=modeMayLaunch(keyguard.isKeyguardLocked,
                allowLockedDisplay(c.showOverLock,c.controlActive,c.configured,c.managed,c.desiredMode,c.photoPackage,maintenance))
            if(intent.action==Intent.ACTION_BOOT_COMPLETED &&
                ownDisplay(c.desiredMode,c.photoPackage) && c.modeError(c.desiredMode)==null &&
                !(c.managed && c.desiredMode==DisplayMode.PHOTOS) &&
                MainActivity.current?.isInForeground!=true &&
                Settings.canDrawOverlays(context) &&
                bootMayShow(c.controlActive,c.configured,c.desired,pm.isInteractive && display?.state==Display.STATE_ON,canShow,maintenance,false)){
                runCatching{
                    context.startActivity(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    SafeLog.add("Boot fast foreground launch requested; uptime_ms=${SystemClock.elapsedRealtime()}")
                }.onFailure{SafeLog.add("Boot fast foreground launch blocked; receiver retries")}
            }
        }
    }
}

class KioskService:Service(),ApiActions {
    private lateinit var config:Config
    private lateinit var pm:PowerManager
    private lateinit var dpm:DevicePolicyManager
    private lateinit var policy:ScreenPolicy
    private lateinit var powerSync:PowerSync
    private var syncedGeneration=-1L
    private lateinit var modeObserver:ModeObserver
    private var modePending=false
    private var bootRestorePending=false
    private var bootUnlockAttempted=false
    private var bootRestoreStarted=0L
    private val wakeRestore=WakeRestore()
    private var modeError="none"
    private var modeVerifyUntil=0L
    private var lastMode=ModeObservation("unknown","not_started")
    private var brightnessError="none"
    private lateinit var connectivity:ConnectivityManager
    private var cpu:PowerManager.WakeLock?=null
    private var wifi:WifiManager.WifiLock?=null
    private var wakePulse:PowerManager.WakeLock?=null
    private var displayHold:PowerManager.WakeLock?=null
    private var nextHoldAttempt=0L
    private var wakeSurfaceUntil=0L
    val screenHoldActive get()=displayHold?.isHeld==true
    val wakeSurfaceAllowed get()=active && SystemClock.elapsedRealtime()<wakeSurfaceUntil &&
        (gate.testActive || (config.controlActive && config.desired))
    private var receiverRegistered=false
    private var networkRegistered=false
    private var mqttNetwork:Network?=null
    private val main=Handler(Looper.getMainLooper())
    @Volatile private var server:LocalServer?=null
    @Volatile private var port=0
    private var mqtt:MqttSupervisor?=null
    val mqttPhase get()=mqtt?.phase ?: "disabled"
    val restoreStatus get()=if(config.paused)"Paused; resume locally" else if(wakeRestore.pending || modePending)"Waiting to restore ${config.desiredMode.wire}" else if(modeError!="none")modeError else lastMode.mode
    fun reconnectMqtt():Boolean{
        if(!active || !config.receiverNeeded || !config.mqttSettings.enabled)return false
        val link=mqtt ?: return false
        SafeLog.add("MQTT reconnect requested")
        link.reconfigure();return true
    }
    private val serverBackoff=Backoff(2000,60_000)
    private var nextServerAttempt=0L
    private var nextLockAttempt=0L
    private var started=0L
    private var lastActual=false
    private var wakePendingUntil=0L
    @Volatile private var active=false
    private val gate=ControlGate()
    val localScreenTestActive get()=gate.testActive
    private val testWorker=Executors.newSingleThreadExecutor()
    private val version by lazy {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName,0).versionName ?: "unknown"
    }
    val isListening get()=config.httpEnabled && server?.healthy==true && port==config.port
    val admin by lazy { ComponentName(this,KioskAdmin::class.java) }
    val owner get()=dpm.isDeviceOwnerApp(packageName)
    val locked get()=getSystemService(ActivityManager::class.java).lockTaskModeState==ActivityManager.LOCK_TASK_MODE_LOCKED
    private val displayState get()=getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.state ?: Display.STATE_UNKNOWN
    val actualOn get()=pm.isInteractive && displayState==Display.STATE_ON
    private val actualOff get()=!pm.isInteractive && displayState==Display.STATE_OFF
    private fun displayName()=when(displayState){Display.STATE_ON->"on";Display.STATE_OFF->"off";Display.STATE_DOZE,Display.STATE_DOZE_SUSPEND->"doze";else->"other"}
    fun consumeWake():Boolean {val pending=SystemClock.elapsedRealtime()<wakePendingUntil;wakePendingUntil=0;return pending}

    private val screenReceiver=object:BroadcastReceiver(){
        override fun onReceive(c:Context,i:Intent){
            if(!active)return
            val now=SystemClock.elapsedRealtime()
            if(i.action==Intent.ACTION_POWER_CONNECTED){
                policy.powerConnected(now)
                mqtt?.stateChanged()
                if(config.mqttSettings.enabled){
                    powerSync.charger(now)
                    mqtt?.reconfigure()
                    SafeLog.add("Power connected; waiting for retained MQTT screen target")
                }
            }
            observeActual(now)
            if(i.action==Intent.ACTION_USER_PRESENT && config.controlActive){
                requestModeRestore()
                SafeLog.add("User unlocked; restoring kiosk; uptime_ms=$now")
            }else if(i.action==Intent.ACTION_SCREEN_ON && config.controlActive){
                // SCREEN_ON can arrive before DisplayManager reports STATE_ON.
                // Kick independently of the previous sampled display value.
                requestModeRestore()
            }
        }
    }
    private val networkCallback=object:ConnectivityManager.NetworkCallback(){
        override fun onAvailable(network:Network){
            if(!active)return
            // Only accelerate a failed dashboard; a healthy HA WebSocket handles reconnect itself.
            MainActivity.current?.networkAvailable()
            if(!isListening)nextServerAttempt=0L
            val previous=mqttNetwork
            mqttNetwork=network
            if(previous!=null && previous!=network)mqtt?.reconfigure()
            else mqtt?.networkAvailable()
        }
        override fun onLost(network:Network){
            if(mqttNetwork==network){
                mqttNetwork=null
                if(active)mqtt?.reconfigure()
            }
        }
    }
    private fun observeActual(now:Long){
        val actual=actualOn
        if(actual!=lastActual){
            policy.observed(actual,now,userWake=actual)
            lastActual=actual
            if(actual){releaseWakePulse();if(!config.desired)bootRestorePending=false}
            if(config.controlActive){
                requestModeRestore()
                SafeLog.add("Display ${if(actual)"ON" else "OFF"}; desired=${policy.desiredOn}; hold=$screenHoldActive; kiosk restore armed")
            }
            MainActivity.current?.applyScreenState(actual,policy.desiredOn)
            mqtt?.stateChanged()
        }
    }
    private val tick=object:Runnable{
        override fun run(){
            if(!active)return
            try {
                val now=SystemClock.elapsedRealtime()
                observeActual(now)
                if(config.mqttSettings.enabled)powerSync.tick(now)
                MainActivity.current?.syncDisplaySurface()
                updateMode(now)
                updateBootUnlock()
                updateDisplayHold(now)
                val a=MainActivity.current
                a?.expireWakeRequest()
                a?.expireSettings()
                if(config.receiverNeeded){
                    if(config.httpEnabled && !isListening && now>=nextServerAttempt)ensureServer()
                    if(now>=nextLockAttempt){ensureLocks();nextLockAttempt=now+30_000}
                    if(config.controlActive && !gate.commandActive && !gate.testActive && a?.maintenanceActive!=true && allowAutomaticOff(config.desiredMode,lastMode.mode,powerSync.blocked) && policy.shouldSleep(now,actualOn)){
                        policy.sleepAttempted(now)
                        if(!sleep())SafeLog.add("Automatic screen-off failed; backing off")
                    }

                }
            } catch(_:Exception){SafeLog.add("Control watchdog recovered from an error")}
            finally{if(active)main.postDelayed(this,if(bootRestorePending && lastActual && (modePending || wakeRestore.pending || modeVerifyUntil!=0L))250 else if(lastActual)1000 else 2000)}
        }
    }
    override fun onCreate(){
        super.onCreate()
        SafeLog.initialize(this)
        config=Config(this);pm=getSystemService(PowerManager::class.java);dpm=getSystemService(DevicePolicyManager::class.java)
        connectivity=getSystemService(ConnectivityManager::class.java)
        policy=ScreenPolicy(config.desired);started=SystemClock.elapsedRealtime()
        powerSync=PowerSync(started)
        modeObserver=ModeObserver(this)
        if(!config.mqttSettings.enabled)powerSync.synchronized(powerSync.generation,false)
        else if(registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0)powerSync.charger(started)
        modePending=true
        try {
            val nm=getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("receiver","Local screen control",NotificationManager.IMPORTANCE_LOW))
            val pi=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java).setAction(MainActivity.OPEN_SETTINGS),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification=Notification.Builder(this,"receiver").setSmallIcon(R.drawable.ic_kiosk)
                .setContentTitle("Office Panel Kiosk").setContentText("Local control • tap for settings").setContentIntent(pi).setOngoing(true).build()
            if(Build.VERSION.SDK_INT>=34)startForeground(1,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)else startForeground(1,notification)
        }catch(_:Exception){SafeLog.add("Foreground service could not start");stopSelf();return}
        active=true;instance=this
        if(!config.receiverNeeded){stopSelf();return}
        ensureLocks()
        val filter=IntentFilter().apply{addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_USER_PRESENT);addAction(Intent.ACTION_POWER_CONNECTED)}
        runCatching {
            if(Build.VERSION.SDK_INT>=33) registerReceiver(screenReceiver,filter,Context.RECEIVER_NOT_EXPORTED) else registerReceiver(screenReceiver,filter)
            receiverRegistered=true
        }.onFailure{SafeLog.add("Screen receiver unavailable; polling enabled")}
        runCatching {connectivity.registerDefaultNetworkCallback(networkCallback,main);networkRegistered=true}
            .onFailure{SafeLog.add("Network callback unavailable")}
        lastActual=actualOn;policy.observed(lastActual,SystemClock.elapsedRealtime())
        if(config.httpEnabled)ensureServer()
        startMqtt()
        MainActivity.current?.let{attach(it)}
        main.post(tick)
        SafeLog.add("Control service started")
    }
    override fun onStartCommand(i:Intent?,flags:Int,id:Int):Int {
        if(!active || !config.receiverNeeded){stopSelf();return START_NOT_STICKY}
        if(config.httpEnabled && !isListening && SystemClock.elapsedRealtime()>=nextServerAttempt)ensureServer()
        if(i?.action==RESTORE_AFTER_BOOT || i==null){
            if(config.controlActive && config.configured){
                bootRestorePending=true;bootUnlockAttempted=false;bootRestoreStarted=SystemClock.elapsedRealtime()
                if(config.desired)requestModeRestore()
                else {modePending=false;wakeRestore.cancel()}
                SafeLog.add("Automatic kiosk restore armed; target_on=${config.desired}; mqtt=${config.mqttSettings.enabled}; actual_on=$actualOn; uptime_ms=$bootRestoreStarted")
                // Start display restoration now, not after connection/discovery/retained replay.
                kickRestore()
                if(shouldRestoreAfterBoot(config.controlActive,config.configured,config.desired,actualOn,config.mqttSettings.enabled))
                    runCatching{testWorker.execute{runCatching{screen(true)}}}
            }
        }
        return START_STICKY
    }
    override fun onBind(intent:Intent?)=null
    override fun onDestroy(){
        active=false
        if(instance===this)instance=null
        main.removeCallbacksAndMessages(null)
        if(receiverRegistered)runCatching{unregisterReceiver(screenReceiver)}
        if(networkRegistered)runCatching{connectivity.unregisterNetworkCallback(networkCallback)}
        server?.close();server=null
        mqtt?.close();mqtt=null
        testWorker.shutdownNow();gate.endTest()
        releaseWakePulse();releaseDisplayHold();wakeSurfaceUntil=0
        runCatching{wifi?.let{if(it.isHeld)it.release()}};wifi=null
        runCatching{cpu?.let{if(it.isHeld)it.release()}};cpu=null
        SafeLog.add("Control service stopped")
        super.onDestroy()
    }
    @Suppress("DEPRECATION")
    private fun ensureLocks(){
        runCatching{
            if(cpu?.isHeld!=true){
                val lock=cpu ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"OfficePanel:receiver").also{it.setReferenceCounted(false);cpu=it}
                lock.acquire()
            }
        }.onFailure{SafeLog.add("CPU wake lock unavailable")}
        runCatching{
            if(wifi?.isHeld!=true){
                val lock=wifi ?: (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF,"OfficePanel:network").also{it.setReferenceCounted(false);wifi=it}
                lock.acquire()
            }
        }.onFailure{SafeLog.add("Wi-Fi lock unavailable")}
    }
    private fun createListener(p:Int)=LocalServer(p,ApiRouter({config.token},this,readOnly=true),SafeLog::add,autostart=false)
    private fun installListener(candidate:LocalServer,newPort:Int){
        candidate.start()
        val previous=server;server=candidate;port=newPort
        previous?.close();serverBackoff.reset();nextServerAttempt=0
        SafeLog.add("Local HTTP listener ready")
    }
    private fun ensureServer():Boolean{
        if(!config.httpEnabled)return false
        if(isListening)return true
        var candidate:LocalServer?=null
        return try{val requested=config.port;candidate=createListener(requested);installListener(candidate,requested);true}
        catch(_:Exception){candidate?.close();nextServerAttempt=SystemClock.elapsedRealtime()+serverBackoff.take();SafeLog.add("HTTP port unavailable; retry scheduled");false}
    }
    /** Called on main only. Bind candidate before changing any saved user setting. */
    fun saveSettings(draft:SettingsDraft,pin:PinCredential?,encryptedMqtt:String?=null):String?{
        if(!active)return "Control service is stopping. Try again."
        val oldMqtt=config.mqttSettings
        val oldName=config.deviceName
        val candidate=try{if(draft.httpEnabled && (draft.port!=port || !isListening))createListener(draft.port)else null}
        catch(_:Exception){return "Port unavailable. No settings were changed."}
        return try {
            if(!config.save(draft,pin,encryptedMqtt)){candidate?.close();return "Could not save settings. Verify previous values and try again."}
            if(!draft.httpEnabled){server?.close();server=null;port=0}
            else candidate?.let{installListener(it,draft.port)}
            if(!oldMqtt.enabled && config.mqttSettings.enabled)powerSync.charger(SystemClock.elapsedRealtime())
            if(oldMqtt!=config.mqttSettings || encryptedMqtt!=null || oldName!=config.deviceName)mqtt?.reconfigure()
            if(!config.mqttSettings.enabled)powerSync.freshScreen(true)
            if(Settings.System.canWrite(this))brightnessError=DeviceBrightness.applyMode(this,config.autoBrightness,config.brightness) ?: "none"
            modePending=true
            null
        }catch(_:Exception){candidate?.close(); "Could not apply settings. Check receiver status."}
    }
    private fun startMqtt(){
        mqtt=MqttSupervisor(
            topics={MqttTopics(config.mqttId,version,config.deviceName)}, enabled={active && config.receiverNeeded && config.mqttSettings.enabled},
            resolve={
                val settings=config.mqttSettings
                val uri=resolveMqttUri(this,settings){name->config.rememberMqttService(name,settings)}
                val secret=runCatching{config.mqttCredentials()}.getOrElse{throw MqttFailure("credentials_unavailable")}
                secret.use{BrokerConnection(uri,it.user,it.password.copyOf())}
            },
            snapshot={
                ui{val state=snapshot();state.keys().asSequence().associateWith{k->if(state.isNull(k))"None" else state.optString(k)}}
            },
            execute={command->
                val response=if(!allowedWhilePaused(command.action) && !config.controlActive)errorReply(409,"kiosk_paused") else when(command.action){
                    MqttAction.EXIT->ui{
                        if(!config.setPaused(true))errorReply(503,"persistence_failed")
                        else{
                            onLocalPause()
                            val exited=MainActivity.current?.remoteExitKiosk() ?: !locked
                            SafeLog.add("MQTT exit kiosk: paused; lock released=$exited")
                            if(exited)ApiReply(200,"{}") else errorReply(409,"lock_task_exit_not_confirmed")
                        }
                    }
                    MqttAction.ENTER->ui{
                        if(!config.enabled || !config.configured)errorReply(409,"control_disabled")
                        else if(gate.testActive || gate.commandActive || MainActivity.current?.maintenanceActive==true)errorReply(409,"maintenance_active")
                        else if(!config.setPaused(false))errorReply(503,"persistence_failed")
                        else{
                            MainActivity.current?.remoteEnterKiosk()
                            onLocalResume()
                            SafeLog.add("MQTT enter kiosk: resumed; reconciling targets")
                            ApiReply(202,"{}")
                        }
                    }
                    MqttAction.ADAPTIVE->adaptiveBrightness(command.value=="ON")
                    MqttAction.SCREEN->{
                        val accepted=ui{
                            if(!config.controlActive || syncedGeneration!=powerSync.generation)false
                            else{powerSync.freshScreen(false);true}
                        }
                        if(!accepted)errorReply(409,"waiting_for_mqtt_sync")else screen(command.value=="ON")
                    }
                    MqttAction.BRIGHTNESS->brightness(command.value.toInt())
                    MqttAction.MODE->mode(DisplayMode.parse(command.value)!!)
                    MqttAction.RELOAD->reload()
                }
                if(response.code in 200..299)MqttOutcome()
                else {
                    val error=runCatching{JSONObject(response.body).optString("error","operation_failed")}.getOrDefault("operation_failed")
                    val safe=if(error.matches(Regex("[a-z_]{1,64}")))error else "operation_failed"
                    MqttOutcome(safe,safe in listOf("maintenance_active","screen_command_busy","screen_test_active","settings_open"))
                }
            }, log=SafeLog::add,
            syncEpoch={ui{powerSync.generation}},
            afterSync={epoch,commands->ui{
                val fresh=commands.any{it.action==MqttAction.SCREEN}
                if(!powerSync.synchronized(epoch,fresh))throw MqttFailure("sync_superseded")
                syncedGeneration=epoch
                policy.command(config.desired)
                if(!config.controlActive)commands.filter{allowedWhilePaused(it.action)} else reconcileTargets(commands,!powerSync.blocked || config.desired,config.desired,config.desiredMode,config.brightness,config.autoBrightness)
            }}
        ).also{it.start()}
    }
    fun telemetryChanged(){mqtt?.stateChanged()}
    fun touched(){policy.touch(SystemClock.elapsedRealtime(),actualOn)}
    fun attach(a:MainActivity){a.applyScreenState(actualOn,policy.desiredOn)}
    private fun releaseWakePulse(){runCatching{wakePulse?.let{if(it.isHeld)it.release()}};wakePulse=null}
    private fun releaseDisplayHold(){
        val held=screenHoldActive
        runCatching{displayHold?.let{if(it.isHeld)it.release()}}
        displayHold=null;nextHoldAttempt=0
        if(held)SafeLog.add("Display keep-awake released")
    }
    @Suppress("DEPRECATION")
    private fun updateDisplayHold(now:Long){
        val eligible=shouldHoldDisplay(config.controlActive && config.configured,policy.desiredOn,actualOn,
            MainActivity.current?.maintenanceActive==true,gate.testActive,lastMode.mode==config.desiredMode.wire)
        if(!eligible){releaseDisplayHold();return}
        if(screenHoldActive || now<nextHoldAttempt)return
        nextHoldAttempt=now+30_000
        runCatching{
            // No ACQUIRE_CAUSES_WAKEUP: this hold cannot turn an off screen on.
            displayHold=pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK,"OfficePanel:display-hold")
                .apply{setReferenceCounted(false);acquire()}
            SafeLog.add("Display keep-awake acquired; mode=${config.desiredMode.wire}")
        }.onFailure{SafeLog.add("Display keep-awake failed; backing off")}
    }
    private fun sleep(test:Boolean=false):Boolean=if(!config.controlActive && !(test && gate.testActive))false else try{
        wakePendingUntil=0;wakeSurfaceUntil=0;releaseWakePulse();releaseDisplayHold()
        MainActivity.current?.cancelWake()
        if(!dpm.isAdminActive(admin))false else {dpm.lockNow();true}
    }catch(_:Exception){false}
    private fun launchWakeSurface(test:Boolean):Boolean{
        if(!config.controlActive && !(test && gate.testActive))return false
        if(MainActivity.current?.isInForeground!=true && !Settings.canDrawOverlays(this) && !owner){
            SafeLog.add("Wake activity blocked: background launch permission missing");return false
        }
        return try{
            wakeSurfaceUntil=SystemClock.elapsedRealtime()+5500
            SafeLog.add("Wake requested: Android wake activity; api=${Build.VERSION.SDK_INT}")
            startActivity(Intent(this,WakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            true
        }catch(_:Exception){wakeSurfaceUntil=0;SafeLog.add("Wake activity launch failed");false}
    }
    @Suppress("DEPRECATION")
    private fun legacyWakePulse():Boolean=try{
        releaseWakePulse()
        wakePulse=pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,"OfficePanel:screen")
            .apply{setReferenceCounted(false);acquire(5500L)}
        SafeLog.add("Wake requested: legacy wake pulse; api=${Build.VERSION.SDK_INT}")
        true
    }catch(_:Exception){releaseWakePulse();SafeLog.add("Legacy wake pulse failed");false}
    private fun wake(test:Boolean=false):Boolean{
        if(!config.controlActive && !(test && gate.testActive))return false
        releaseWakePulse();wakeSurfaceUntil=0
        val activity=launchWakeSurface(test)
        if(Build.VERSION.SDK_INT>32)return activity
        // On older Samsung devices the service-only pulse is unreliable. Start the blank
        // Activity first when permitted, then also request the platform wake lock.
        val pulse=legacyWakePulse()
        return activity || pulse
    }

    fun onLocalPause(){
        releaseWakePulse();releaseDisplayHold();bootRestorePending=false;wakePendingUntil=0;wakeSurfaceUntil=0;modePending=false;modeVerifyUntil=0;wakeRestore.cancel()
        if(!config.receiverNeeded)stopSelf()
    }
    fun onLocalResume(){
        requestModeRestore()
        if(config.mqttSettings.enabled){powerSync.charger(SystemClock.elapsedRealtime());mqtt?.reconfigure()}
        if(Settings.System.canWrite(this))brightnessError=DeviceBrightness.applyMode(this,config.autoBrightness,config.brightness) ?: "none"
    }
    private val restoreKick=Runnable{
        if(active)runCatching{
            val now=SystemClock.elapsedRealtime()
            observeActual(now)
            updateMode(now)
        }.onFailure{SafeLog.add("Immediate kiosk restore deferred; watchdog will retry")}
    }
    private fun kickRestore(){
        main.removeCallbacks(restoreKick)
        main.post(restoreKick)
    }
    fun requestModeRestore(){
        if(config.controlActive){
            modePending=true
            wakeRestore.request(bootRestorePending)
            kickRestore()
        }
    }
    private fun updateBootUnlock(){
        if(!bootRestorePending || bootUnlockAttempted)return
        val keyguard=getSystemService(KeyguardManager::class.java)
        if(!modeCanLaunch() && shouldDismissBootKeyguard(config.controlActive,config.desired,actualOn,keyguard.isKeyguardLocked,keyguard.isDeviceSecure,
                !config.mqttSettings.enabled || syncedGeneration==powerSync.generation,
                MainActivity.current?.maintenanceActive==true || gate.testActive || gate.commandActive)){
            bootUnlockAttempted=true
            SafeLog.add("Boot restore: requesting non-secure keyguard dismissal")
            launchWakeSurface(false)
        }
    }
    private fun modeCanLaunch():Boolean{
        val locked=getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val maintenance=MainActivity.current?.maintenanceActive==true
        return modeMayLaunch(locked,
            allowLockedDisplay(config.showOverLock,config.controlActive,config.configured,config.managed,config.desiredMode,config.photoPackage,maintenance),
            externalPhotoLaunchAllowed(config.controlActive,config.configured,config.managed,config.desiredMode,config.photoPackage,maintenance,getSystemService(UserManager::class.java).isUserUnlocked))
    }
    private fun observeMode():ModeObservation=modeObserver.observe(actualOn,config.photoPackage)
    private fun launchMode():String?{
        if(!config.controlActive)return "control_disabled"
        if(!actualOn)return "screen_off_deferred"
        if(!modeCanLaunch())return "keyguard_locked"
        if(config.managed && config.desiredMode==DisplayMode.PHOTOS)return "managed_mode_not_supported"
        config.modeError(config.desiredMode)?.let{return it}
        MainActivity.current?.syncDisplaySurface()
        val observed=observeMode()
        if(observed.mode==config.desiredMode.wire)return null
        if(MainActivity.current?.isInForeground!=true && !Settings.canDrawOverlays(this) && !owner)return "background_launch_permission_required"
        val intent=when(config.desiredMode){
            DisplayMode.PANEL->Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            DisplayMode.PHOTOS->if(config.photoPackage==LOCAL_PHOTOS)Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP) else PhotoApps.launch(this,config.photoPackage) ?: return "photo_app_missing"
        }
        return try{startActivity(intent);modeVerifyUntil=SystemClock.elapsedRealtime()+wakeRestore.verifyMs;null}
        catch(_:Exception){"activity_launch_failed"}
    }
    private fun updateMode(now:Long){
        val previousMode=lastMode
        lastMode=observeMode()
        if(previousMode!=lastMode)mqtt?.stateChanged()
        if(!config.controlActive || (bootRestorePending && !config.desired)){wakeRestore.cancel();modePending=false;modeVerifyUntil=0;return}
        if(lastMode.mode==config.desiredMode.wire){
            if(bootRestorePending)SafeLog.add("Boot kiosk foreground confirmed; elapsed_ms=${now-bootRestoreStarted}; uptime_ms=$now")
            val recovered=modeError!="none"
            modeError="none";modeVerifyUntil=0;modePending=false;wakeRestore.cancel();bootRestorePending=false
            if(recovered)mqtt?.stateChanged()
            return
        }
        if(modeVerifyUntil!=0L && now>=modeVerifyUntil){
            modeVerifyUntil=0
            modeError=if(lastMode.reason=="usage_access_required")lastMode.reason else "activity_not_confirmed"
            SafeLog.add("Kiosk restore not confirmed: $modeError")
        }
        val unlocked=modeCanLaunch()
        val maintenance=MainActivity.current?.maintenanceActive==true
        val busy=gate.commandActive || gate.testActive
        val eligible=if(bootRestorePending)bootMayShow(config.controlActive,config.configured,config.desired,actualOn,unlocked,maintenance,busy)
            else config.controlActive && config.configured && actualOn && unlocked && !maintenance && !busy
        if(modePending && eligible){
            modePending=false
            if(!wakeRestore.pending)wakeRestore.request(bootRestorePending)
        }
        if(eligible && wakeRestore.ready(now,config.controlActive && config.configured,actualOn,unlocked,maintenance,busy || modeVerifyUntil!=0L)){
            val error=launchMode()
            wakeRestore.tried(now)
            modeError=error ?: "none"
            SafeLog.add("Kiosk restore attempt ${wakeRestore.attempts}: ${error ?: "launch requested"}; boot=$bootRestorePending; uptime_ms=$now")
            // If the permission/configuration is missing, don't repeatedly steal focus.
            if(error in listOf("background_launch_permission_required","dashboard_not_configured","photo_app_missing","managed_mode_not_supported") ||
                (config.desiredMode==DisplayMode.PHOTOS && config.photoPackage!=LOCAL_PHOTOS && !modeObserver.allowed()))wakeRestore.cancel()
        }
        if(bootRestorePending && eligible && !wakeRestore.pending && !modePending && modeVerifyUntil==0L){
            SafeLog.add("Boot kiosk restore ended without foreground confirmation; elapsed_ms=${now-bootRestoreStarted}; reason=$modeError")
            bootRestorePending=false
        }
    }
    private fun mode(target:DisplayMode):ApiReply{
        val result=ui{
            conflict(true)?.let{return@ui it}
            config.modeError(target)?.let{modeError=it;return@ui it}
            val changed=config.desiredMode!=target
            if(!config.persistMode(target))return@ui "persistence_failed"
            if(bootRestorePending){
                if(changed){modeVerifyUntil=0;requestModeRestore()}
                else if(!wakeRestore.pending && modeVerifyUntil==0L && config.desired)requestModeRestore()
                return@ui "boot_restore_queued"
            }
            wakeRestore.cancel();modeVerifyUntil=0
            if(!actualOn || !modeCanLaunch()){
                requestModeRestore();modeError=if(!actualOn)"screen_off_deferred" else "keyguard_locked";return@ui modeError
            }
            modePending=false
            modeError=launchMode() ?: "none"
            modeError
        }
        if(result=="boot_restore_queued")return ApiReply(202,"{}")
        if(result!="none")return errorReply(409,result)
        val until=SystemClock.elapsedRealtime()+4000
        while(active && SystemClock.elapsedRealtime()<until){
            if(ui{observeMode().mode==target.wire})return ui{modeError="none";modeVerifyUntil=0;mqtt?.stateChanged();ApiReply(200,"{}")}
            if(ui{!actualOn})break
            Thread.sleep(150)
        }
        return ui{modeError=if(!actualOn)"screen_off_deferred" else if(observeMode().reason=="usage_access_required")"usage_access_required" else "activity_not_confirmed"
            if(!actualOn)modePending=true
            errorReply(503,modeError)}
    }
    private fun <T> ui(block:()->T):T{
        check(active)
        if(Looper.myLooper()==Looper.getMainLooper())return block()
        val f=FutureTask{check(active);block()}
        check(main.post(f))
        return try{f.get(4,TimeUnit.SECONDS)}catch(e:Exception){f.cancel(false);throw e}
    }
    @Suppress("DEPRECATION")
    private fun snapshot():JSONObject{
        val battery=registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level=battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
        val scale=battery?.getIntExtra(BatteryManager.EXTRA_SCALE,100) ?: 100
        val charging=(battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED,0) ?: 0)!=0
        val a=MainActivity.current
        val observedMode=observeMode()
        return JSONObject().put("screen_on",actualOn).put("desired_on",config.desired)
            .put("dashboard_loaded",a?.dashboardLoaded==true)
            .put("battery_percent",if(level>=0 && scale>0)(level*100/scale).coerceIn(0,100)else JSONObject.NULL)
            .put("charging",charging).put("device_owner",owner).put("lock_task_active",locked)
            .put("version",version).put("uptime_seconds",(SystemClock.elapsedRealtime()-started)/1000)
            .put("brightness",config.brightness).put("brightness_actual",if(Settings.System.canWrite(this))DeviceBrightness.read(this) else "None")
            .put("brightness_error",brightnessError)
            .put("actual_mode",observedMode.mode).put("desired_mode",config.desiredMode.wire)
            .put("mode_error",modeError).put("mode_reason",observedMode.reason)
            .put("power_error",powerSync.error)
            .put("api_listening",isListening)
            .put("auto_brightness_actual",if(Settings.System.canWrite(this))DeviceBrightness.isAuto(this) else JSONObject.NULL)
            .put("show_over_lock",config.showOverLock).put("keyguard_locked",getSystemService(KeyguardManager::class.java).isKeyguardLocked)
            .put("kiosk_paused",config.paused).put("auto_brightness",config.autoBrightness).put("http_enabled",config.httpEnabled).put("mqtt_state",mqttPhase)
            .put("battery_exempt",pm.isIgnoringBatteryOptimizations(packageName))
            .put("display_state",displayName()).put("dashboard_state",if(!config.dashboardConfigured)"not_configured" else a?.dashboardState ?: "unavailable")
            .put("maintenance_remaining_seconds",a?.maintenanceRemaining ?: 0)
            .put("manual_grace_seconds",policy.graceSeconds(SystemClock.elapsedRealtime()))
            .put("screen_test_active",gate.testActive).put("cpu_lock_held",cpu?.isHeld==true)
            .put("screen_hold_active",screenHoldActive).put("wifi_lock_held",wifi?.isHeld==true).put("network_available",connectivity.activeNetwork!=null)
            .put("device_admin",dpm.isAdminActive(admin))
    }
    override fun status()=ui{ApiReply(200,snapshot().toString())}
    private fun conflict(checkCommand:Boolean=false):String?=when{
        !config.controlActive->"control_disabled"
        gate.testActive->"screen_test_active"
        checkCommand && gate.commandActive->"screen_command_busy"
        MainActivity.current?.maintenanceActive==true->"maintenance_active"
        else->null
    }
    override fun screen(on:Boolean):ApiReply=screenInternal(on,false)
    private fun confirmed(on:Boolean):Boolean=if(on)actualOn else actualOff
    private fun screenInternal(on:Boolean,test:Boolean):ApiReply{
        gate.beginCommand(test)?.let{return errorReply(409,it)}
        try {
            val result=ui{
                if(!test){conflict()?.let{return@ui it};if(config.mqttSettings.enabled && syncedGeneration!=powerSync.generation)return@ui "waiting_for_mqtt_sync"}
                if(!config.controlActive && !(test && gate.testActive))return@ui "control_disabled"
                if(!test && !config.persistDesired(on))return@ui "persistence_failed"
                observeActual(SystemClock.elapsedRealtime())
                if(!test){
                    policy.command(on)
                    if(on)requestModeRestore()
                    else if(bootRestorePending){wakeRestore.cancel();modePending=false;modeVerifyUntil=0}
                }
                if(!on){releaseDisplayHold();wakeSurfaceUntil=0;releaseWakePulse()}
                if(!on && !dpm.isAdminActive(admin))return@ui "device_admin_required"
                MainActivity.current?.applyScreenState(actualOn,policy.desiredOn)
                if(confirmed(on)){
                    if(on && !test){
                        val keyguard=getSystemService(KeyguardManager::class.java)
                        if(!modeCanLaunch() && keyguard.isKeyguardLocked && !keyguard.isDeviceSecure){
                            SafeLog.add("Display already on; requesting non-secure keyguard dismissal")
                            launchWakeSurface(false)
                        }
                    }
                    return@ui ""
                }
                if(on){if(wake(test))"" else "wake_failed"}
                else {
                    policy.sleepAttempted(SystemClock.elapsedRealtime())
                    if(sleep(test))"" else "lock_failed"
                }
            }
            if(result.isNotEmpty())return ui{ApiReply(if(result=="persistence_failed")503 else 409,snapshot().put("error",result).toString())}
            val begin=SystemClock.elapsedRealtime()
            val until=begin+5000
            var fallbackTried=false
            while(active && SystemClock.elapsedRealtime()<until && !confirmed(on)){
                if(!fallbackTried && shouldTryWakeFallback(Build.VERSION.SDK_INT,on,begin,SystemClock.elapsedRealtime())){
                    fallbackTried=true
                    ui {
                        if(!actualOn && gate.commandActive &&
                            (if(test)gate.testActive else config.controlActive && config.desired && MainActivity.current?.maintenanceActive!=true)){
                            SafeLog.add("Wake not confirmed; retrying legacy wake pulse")
                            legacyWakePulse()
                            if(wakeSurfaceUntil==0L)launchWakeSurface(test)
                        }
                    }
                }
                Thread.sleep(60)
            }
            return ui {
                observeActual(SystemClock.elapsedRealtime())
                val achieved=confirmed(on)
                if(on && !achieved){releaseWakePulse();wakeSurfaceUntil=0}
                SafeLog.add("Screen command: requested=${if(on) "ON" else "OFF"}; confirmed=$achieved; display=${displayName()}")
                val body=snapshot()
                if(!achieved)body.put("error","screen_transition_not_confirmed")
                ApiReply(if(achieved)200 else 503,body.toString())
            }
        }finally{gate.endCommand();if(active && !test)kickRestore()}
    }
    /** Device-local test, not tied to the Activity worker or a dialog lifetime. */
    fun testScreen():Boolean{
        if(!active || !config.configured || !dpm.isAdminActive(admin) || !gate.beginTest())return false
        try{
            testWorker.execute{
                var off=0;var on=0
                try{
                    off=runCatching{screenInternal(false,true).code}.getOrDefault(0)
                    if(off==200)Thread.sleep(5000)
                    if(active)on=runCatching{screenInternal(true,true).code}.getOrDefault(0)
                }catch(_:InterruptedException){Thread.currentThread().interrupt()}
                finally{gate.endTest();SafeLog.add("Screen test: off=$off, on=$on; pause=${config.paused}; HA target preserved")}
            }
            return true
        }catch(_:Exception){gate.endTest();return false}
    }
    override fun reload():ApiReply=ui{
        conflict(true)?.let{return@ui errorReply(409,it)}
        if(!config.dashboardConfigured)return@ui errorReply(409,"dashboard_not_configured")
        val a=MainActivity.current ?: return@ui errorReply(503,"dashboard_unavailable")
        if(a.settingsOpen)return@ui errorReply(409,"settings_open")
        if(!a.reloadDashboard(!actualOn))return@ui errorReply(409,"reload_in_progress")
        SafeLog.add("Dashboard reload requested")
        ApiReply(202,JSONObject().put("accepted",true).toString())
    }
    private fun adaptiveBrightness(on:Boolean):ApiReply=ui{
        conflict(true)?.let{return@ui errorReply(409,it)}
        if(!config.persistAutoBrightness(on))return@ui errorReply(503,"persistence_failed")
        brightnessError=DeviceBrightness.applyMode(this,on,config.brightness) ?: "none"
        MainActivity.current?.applyBrightness()
        SafeLog.add("Adaptive brightness: requested=$on; actual=${DeviceBrightness.isAuto(this)}; result=$brightnessError")
        if(brightnessError!="none")return@ui errorReply(409,brightnessError)
        ApiReply(200,JSONObject().put("auto_brightness",DeviceBrightness.isAuto(this)).toString())
    }
    override fun brightness(level:Int):ApiReply=ui{
        conflict(true)?.let{return@ui errorReply(409,it)}
        if(config.autoBrightness)return@ui errorReply(409,"adaptive_brightness_enabled")
        if(!config.persistBrightness(level))return@ui errorReply(503,"persistence_failed")
        MainActivity.current?.applyBrightness()
        brightnessError=DeviceBrightness.apply(this,level) ?: "none"
        if(brightnessError!="none")return@ui errorReply(409,brightnessError)
        ApiReply(200,JSONObject().put("brightness",DeviceBrightness.read(this)).toString())
    }
    companion object{const val RESTORE_AFTER_BOOT="com.officepanel.kiosk.RESTORE_AFTER_BOOT";@Volatile var instance:KioskService?=null;private set}
}
