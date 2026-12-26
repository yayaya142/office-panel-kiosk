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

fun reconcileTargets(commands:List<MqttCommand>,allowSavedScreen:Boolean,savedOn:Boolean,savedMode:DisplayMode,savedBrightness:Int):List<MqttCommand>{
    val merged=commands.associateBy{it.action}.toMutableMap()
    if(allowSavedScreen)merged.putIfAbsent(MqttAction.SCREEN,MqttCommand(MqttAction.SCREEN,if(savedOn)"ON" else "OFF",true))
    merged.putIfAbsent(MqttAction.MODE,MqttCommand(MqttAction.MODE,savedMode.wire,true))
    merged.putIfAbsent(MqttAction.BRIGHTNESS,MqttCommand(MqttAction.BRIGHTNESS,savedBrightness.toString(),true))
    return merged.values.sortedBy{when(it.action){
        MqttAction.SCREEN->if(it.value=="OFF")0 else 3
        MqttAction.MODE->1
        MqttAction.BRIGHTNESS->2
        MqttAction.RELOAD->4
    }}
}
fun allowAutomaticOff(desiredMode:DisplayMode,actualMode:String,syncBlocked:Boolean)=
    desiredMode==DisplayMode.PANEL && actualMode=="Panel" && !syncBlocked
