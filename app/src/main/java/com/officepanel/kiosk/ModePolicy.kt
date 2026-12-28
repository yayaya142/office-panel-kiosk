package com.officepanel.kiosk

enum class DisplayMode(val wire:String){PANEL("Panel"),PHOTOS("Photos");
    companion object{fun parse(value:String)=entries.firstOrNull{it.wire==value}}
}
object DeviceIdentity{
    fun valid(id:String)=id.matches(Regex("[a-f0-9]{32}"))
    fun fromAndroidId(id:String):String=java.security.MessageDigest.getInstance("SHA-256")
        .digest(("com.officepanel.kiosk:device:v1:"+id).toByteArray(Charsets.UTF_8))
        .take(16).joinToString(""){"%02x".format(it.toInt() and 255)}
}
/** Main-thread only. Never use an old OFF after charger reconnect until fresh subscription replay. */
class PowerSync(initialNow:Long){
    var generation=0L;private set
    var blocked=true;private set
    var requireFresh=false;private set
    var error="none";private set
    private var deadline:Long?=initialNow+60_000
    fun charger(now:Long){
        generation++;blocked=true;requireFresh=true;deadline=now+60_000;error="none"
    }
    fun tick(now:Long){
        if(deadline?.let{now>=it}==true){deadline=null;error="mqtt_sync_timeout"}
    }
    fun synchronized(epoch:Long,hasFreshScreen:Boolean):Boolean{
        if(epoch!=generation)return false
        deadline=null
        if(hasFreshScreen || !requireFresh){blocked=false;requireFresh=false}
        else if(error=="none")error="retained_screen_missing"
        return true
    }
    fun freshScreen(clearError:Boolean){
        blocked=false;requireFresh=false;deadline=null
        if(clearError)error="none"
    }
}

fun reconcileTargets(commands:List<MqttCommand>,allowSavedScreen:Boolean,savedOn:Boolean,savedMode:DisplayMode,savedBrightness:Int,savedAdaptive:Boolean?=null):List<MqttCommand>{
    val merged=commands.associateBy{it.action}.toMutableMap()
    if(allowSavedScreen)merged.putIfAbsent(MqttAction.SCREEN,MqttCommand(MqttAction.SCREEN,if(savedOn)"ON" else "OFF",true))
    merged.putIfAbsent(MqttAction.MODE,MqttCommand(MqttAction.MODE,savedMode.wire,true))
    if(savedAdaptive!=null)merged.putIfAbsent(MqttAction.ADAPTIVE,MqttCommand(MqttAction.ADAPTIVE,if(savedAdaptive)"ON" else "OFF",true))
    merged.putIfAbsent(MqttAction.BRIGHTNESS,MqttCommand(MqttAction.BRIGHTNESS,savedBrightness.toString(),true))
    if(merged[MqttAction.ADAPTIVE]?.value=="ON")merged.remove(MqttAction.BRIGHTNESS)
    return merged.values.sortedBy{when(it.action){
        MqttAction.SCREEN->if(it.value=="OFF")0 else 4
        MqttAction.MODE->1
        MqttAction.ADAPTIVE->2
        MqttAction.BRIGHTNESS->3
        MqttAction.RELOAD->5
        MqttAction.EXIT->-2
        MqttAction.ENTER->-1
    }}
}
fun allowAutomaticOff(desiredMode:DisplayMode,actualMode:String,syncBlocked:Boolean)=
    desiredMode==DisplayMode.PANEL && actualMode=="Panel" && !syncBlocked

/** Distinguish a human launcher entry from HA/service/boot/HOME alias/notification launches. */
internal fun manualKioskEntry(action:String?, launcherCategory:Boolean, homeCategory:Boolean):Boolean =
    action=="android.intent.action.MAIN" && launcherCategory && !homeCategory

/** Pure startup recovery state; all Activity calls happen on the main thread. */
internal class StartupRecovery(private val timeoutMs:Long=5000){
    enum class Stage { IDLE, PENDING, OFFER, PIN }
    var stage=Stage.IDLE;private set
    private var deadline=0L
    val blocksControl get()=stage!=Stage.IDLE
    fun arm(manual:Boolean,configured:Boolean):Boolean{
        if(!manual || !configured || blocksControl)return false
        stage=Stage.PENDING;return true
    }
    fun begin(now:Long):Boolean{
        if(stage!=Stage.PENDING)return false
        stage=Stage.OFFER;deadline=now+timeoutMs;return true
    }
    fun choose(now:Long):Boolean{
        if(stage!=Stage.OFFER || now>=deadline)return false
        stage=Stage.PIN;return true
    }
    fun expired(now:Long)=stage==Stage.OFFER && now>=deadline
    fun remaining(now:Long)=if(stage==Stage.OFFER)((deadline-now).coerceAtLeast(0)+999)/1000 else 0
    fun clear(){stage=Stage.IDLE;deadline=0}
}
internal fun kioskControlEnabled(enabled:Boolean,paused:Boolean)=enabled && !paused

internal fun receiverEnabled(enabled:Boolean,paused:Boolean,mqttEnabled:Boolean)=enabled && (!paused || mqttEnabled)

/** Restore is bounded to a wake/unlock or explicit request; never fight a local/remote pause. */
internal class WakeRestore(private val maxAttempts:Int=3){
    var pending=false;private set
    var attempts=0;private set
    private var nextAt=0L
    private var boot=false
    private val limit get()=if(boot)10 else maxAttempts
    // Android may accept startActivity while its startup UI still owns the foreground.
    // Fast first retry, widening intervals during boot only; ordinary wake stays unchanged.
    val verifyMs get()=if(boot)2000L else 4000L
    fun request(boot:Boolean=false){pending=true;attempts=0;nextAt=0;this.boot=boot}
    fun cancel(){pending=false;attempts=0;nextAt=0;boot=false}
    fun ready(now:Long,active:Boolean,interactive:Boolean,unlocked:Boolean,maintenance:Boolean,busy:Boolean)=
        pending && active && interactive && unlocked && !maintenance && !busy && attempts<limit && now>=nextAt
    fun tried(now:Long){
        attempts++
        nextAt=now+(if(boot)when(attempts){1->2000L;2->3000L;3->4000L;4->5000L;else->8000L} else 4000L)
        if(attempts>=limit)pending=false
    }
}

/** Hold an already lit, confirmed kiosk surface only; never override OFF, pause, settings or the test. */
internal fun shouldHoldDisplay(active:Boolean,desiredOn:Boolean,actualOn:Boolean,maintenance:Boolean,test:Boolean,modeConfirmed:Boolean)=
    active && desiredOn && actualOn && !maintenance && !test && modeConfirmed

/** One fallback per explicit wake command; keep total confirmation window bounded at five seconds. */
internal fun shouldTryWakeFallback(api:Int,waking:Boolean,started:Long,now:Long)=
    api<=32 && waking && now-started in 1200 until 5000


internal fun allowedWhilePaused(action:MqttAction)=action==MqttAction.EXIT || action==MqttAction.ENTER

/** Exit wins a simultaneous batch. Adaptive mode precedes numeric brightness; other order stays stable. */
internal fun prioritizeCommands(commands:List<MqttCommand>):List<MqttCommand>{
    val safe=if(commands.any{it.action==MqttAction.EXIT})commands.filter{it.action!=MqttAction.ENTER}else commands
    return safe.sortedBy{when(it.action){MqttAction.EXIT->0;MqttAction.ENTER->1;MqttAction.SCREEN->if(it.value=="OFF")2 else 5;MqttAction.ADAPTIVE->3;MqttAction.RELOAD->6;else->4}}
}

internal fun shouldRestoreAfterBoot(active:Boolean,configured:Boolean,desiredOn:Boolean,screenOn:Boolean,mqttEnabled:Boolean)=
    active && configured && desiredOn && !screenOn && !mqttEnabled

/** Only a non-secure lock screen may be dismissed after boot, once, after target synchronization. */
internal fun shouldDismissBootKeyguard(active:Boolean,desiredOn:Boolean,actualOn:Boolean,locked:Boolean,secure:Boolean,synced:Boolean,busy:Boolean)=
    active && desiredOn && actualOn && locked && !secure && synced && !busy

/** Own activities only. A third-party photo app controls its own keyguard visibility. */
const val LOCAL_PHOTOS="com.officepanel.kiosk.local_photos"
internal fun ownDisplay(mode:DisplayMode,photo:String)=mode==DisplayMode.PANEL || photo==LOCAL_PHOTOS
internal fun allowLockedDisplay(enabled:Boolean,active:Boolean,configured:Boolean,managed:Boolean,mode:DisplayMode,photo:String,maintenance:Boolean)=
    enabled && active && configured && !managed && ownDisplay(mode,photo) && !maintenance
/** Third-party apps decide whether their own Activity may appear above the keyguard.
 * Launch permission is not evidence that the app is visible. */
internal fun externalPhotoLaunchAllowed(active:Boolean,configured:Boolean,managed:Boolean,mode:DisplayMode,photo:String,maintenance:Boolean,userUnlocked:Boolean)=
    active && configured && !managed && mode==DisplayMode.PHOTOS && externalPhotoSelected(photo) && !maintenance && userUnlocked
internal fun externalPhotoSelected(photo:String)=photo.isNotEmpty() && photo!=LOCAL_PHOTOS
internal fun modeMayLaunch(locked:Boolean,allowOwnAboveLock:Boolean,allowExternalAboveLock:Boolean=false)=
    !locked || allowOwnAboveLock || allowExternalAboveLock

data class ModeObservation(val mode:String,val reason:String="none")

/** Actual foreground only: never infer Photos from a requested or launched mode. */
internal fun externalModeObservation(locked:Boolean,photo:String,access:Boolean,eventsAvailable:Boolean,resumed:String?):ModeObservation {
    if(locked && !externalPhotoSelected(photo))return ModeObservation("unknown","keyguard_locked")
    if(!access)return ModeObservation("unknown","usage_access_required")
    if(!eventsAvailable)return ModeObservation("unknown","usage_events_unavailable")
    if(externalPhotoSelected(photo) && resumed==photo)return ModeObservation("Photos")
    return ModeObservation("unknown",if(locked)"keyguard_locked" else if(resumed==null)"foreground_unverified" else "other_app_or_settings")
}

/** Replay lifecycle observations in timestamp order. A pause of another package cannot clear the current one. */
internal class UsageForeground {
    var resumed:String?=null;private set
    private var eventTime=0L
    fun reset(){resumed=null;eventTime=0}
    fun event(time:Long,pkg:String?,isResume:Boolean){
        if(time<eventTime)return
        if(isResume){resumed=pkg;eventTime=time}
        else if(resumed==pkg){resumed=null;eventTime=time}
    }
}

/** Startup UI can render from saved config immediately; it never changes screen power. */
internal fun bootMayShow(active:Boolean,configured:Boolean,desiredOn:Boolean,interactive:Boolean,mayShowAboveLock:Boolean,maintenance:Boolean,busy:Boolean)=
    active && configured && desiredOn && interactive && mayShowAboveLock && !maintenance && !busy

/** Optional local input protection; a saved setting never changes existing installs implicitly. */
internal fun blockLockedPanelInput(enabled:Boolean,overLock:Boolean,secure:Boolean,locked:Boolean,active:Boolean,mode:DisplayMode)=
    enabled && overLock && secure && locked && active && mode==DisplayMode.PANEL

/** Once a gesture is blocked, its tail must not reach the dashboard after unlock. */
internal class LockedGesture {
    private var blocked=false
    fun shouldBlock(down:Boolean,end:Boolean,locked:Boolean):Boolean {
        if(down)blocked=locked else if(locked)blocked=true
        val result=blocked
        if(end)blocked=false
        return result
    }
}
