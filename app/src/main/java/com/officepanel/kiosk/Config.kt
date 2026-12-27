package com.officepanel.kiosk

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque

data class PinCredential(val salt:String,val hash:String){
    companion object {
        fun create(pin:String):PinCredential{
            require(SettingsValidation.pinOk(pin))
            val salt=Secrets.random(16)
            return PinCredential(salt,Secrets.pinHash(pin,salt))
        }
    }
}

class Config(context:Context) {
    private val app=context.applicationContext
    private val p:SharedPreferences=context.getSharedPreferences("kiosk",Context.MODE_PRIVATE)
    var url:String get()=p.getString("url","")!!; set(v){p.edit().putString("url",v).apply()}
    var port:Int get()=p.getInt("port",2324); set(v){p.edit().putInt("port",v).apply()}
    var desired:Boolean get()=p.getBoolean("desired",true); set(v){persistDesired(v)}
    fun persistDesired(v:Boolean):Boolean = synchronized(lock){
        val before=desired
        if(before==v)true else if(p.edit().putBoolean("desired",v).commit())true
        else{p.edit().putBoolean("desired",before).apply();false}
    }
    var enabled:Boolean get()=p.getBoolean("enabled",true); set(v){if(enabled!=v)p.edit().putBoolean("enabled",v).commit()}
    val paused:Boolean get()=p.getBoolean("locally_paused",false)
    val controlActive:Boolean get()=kioskControlEnabled(enabled,paused)
    val receiverNeeded:Boolean get()=configured && receiverEnabled(enabled,paused,mqttSettings.enabled)
    /** Local temporary exit changes only this flag, never HA targets, credentials or ownership. */
    fun setPaused(v:Boolean):Boolean=synchronized(lock){
        val previous=paused
        if(previous==v)true else if(p.edit().putBoolean("locally_paused",v).commit())true
        else{p.edit().putBoolean("locally_paused",previous).apply();false}
    }
    var managed:Boolean get()=p.getBoolean("managed",false); set(v){if(managed!=v)p.edit().putBoolean("managed",v).commit()}
    var refresh:String get()=p.getString("refresh","04:30")!!; set(v){p.edit().putString("refresh",v).apply()}
    val dailyEnabled get()=p.getBoolean("daily_enabled",true)
    var lastRefresh:String get()=p.getString("last_refresh","")!!; set(v){p.edit().putString("last_refresh",v).apply()}
    val brightness:Int get()=p.getInt("brightness",70)
    val autoBrightness:Boolean get()=p.getBoolean("auto_brightness",DeviceBrightness.isAuto(app))
    fun persistAutoBrightness(v:Boolean):Boolean=synchronized(lock){
        val before=autoBrightness
        if(p.edit().putBoolean("auto_brightness",v).commit())true
        else{p.edit().putBoolean("auto_brightness",before).apply();false}
    }
    fun persistBrightness(v:Int):Boolean = synchronized(lock){
        require(v in 0..100)
        val before=brightness
        if(before==v)true else if(p.edit().putInt("brightness",v).commit())true
        else{p.edit().putInt("brightness",before).apply();false}
    }
    val httpEnabled get()=p.getBoolean("http_enabled",false)
    val mqttSettings get()=MqttSettings(p.getBoolean("mqtt_enabled",false),p.getString("mqtt_host","")!!,
        p.getInt("mqtt_port",1883),p.getBoolean("mqtt_tls",false),p.getString("mqtt_nsd_name","")!!)
    val hasMqttCredentials get()=p.getString("mqtt_secret",null)!=null
    fun mqttCredentials():MqttCredentials=MqttVault.open(p.getString("mqtt_secret",null) ?: error("credentials_missing"))
    val deviceName get()=p.getString("device_name","Office Panel")!!
    val protectLockedPanel get()=p.getBoolean("protect_locked_panel",false)
    val showOverLock get()=p.getBoolean("show_over_lock",false)
    val localPhotos get()=p.getString("local_photos","")!!.lineSequence().filter{it.startsWith("content://")}.take(200).toList()
    val photoPackage get()=p.getString("photo_package","")!!
    val desiredMode get()=DisplayMode.parse(p.getString("desired_mode","Panel")!!) ?: DisplayMode.PANEL
    fun persistMode(mode:DisplayMode):Boolean=synchronized(lock){
        val before=desiredMode
        if(before==mode)true else if(p.edit().putString("desired_mode",mode.wire).commit())true
        else{p.edit().putString("desired_mode",before.wire).apply();false}
    }
    val hasMqttId get()=p.contains("mqtt_id")
    val mqttId:String get()=synchronized(lock){
        p.getString("mqtt_id",null) ?: (
            android.provider.Settings.Secure.getString(app.contentResolver,android.provider.Settings.Secure.ANDROID_ID)
                ?.takeIf{it.isNotBlank() && it!="9774d56d682e549c"}?.let(DeviceIdentity::fromAndroidId)
                ?: java.util.UUID.randomUUID().toString().replace("-","")).also{
            check(p.edit().putString("mqtt_id",it).commit())
        }
    }
    fun rememberMqttService(name:String,expected:MqttSettings):Boolean=synchronized(lock){
        if(mqttSettings!=expected || expected.host.isNotEmpty())false
        else if(expected.serviceName.isNotEmpty())expected.serviceName==name
        else p.edit().putString("mqtt_nsd_name",name).commit()
    }
    val pixelShift get()=p.getBoolean("pixel_shift",false)
    val dashboardWatchdog get()=p.getBoolean("dashboard_watchdog",true)
    val setupComplete get()=hasPin || p.getBoolean("pin_disabled",false)
    val dashboardConfigured get()=SettingsValidation.urlOk(url)
    val configured get()=SettingsValidation.displayOk(url,photoPackage) && setupComplete
    fun modeError(mode:DisplayMode)=SettingsValidation.modeError(mode,url,photoPackage)
    val hasPin get()=p.contains("pin_hash") && p.contains("pin_salt")
    private fun newToken():String{
        val previous=p.getString("token",null)
        val next=Secrets.random()
        if(p.edit().putString("token",next).commit())return next
        if(previous==null)p.edit().remove("token").apply()else p.edit().putString("token",previous).apply()
        error("Token persistence failed")
    }
    val token:String get()=synchronized(lock){p.getString("token",null) ?: newToken()}
    fun rotateToken():String=synchronized(lock){newToken()}
    /** All user-visible settings and a new PIN are one disk transaction. Old keys are retained for updates. */
    fun save(draft:SettingsDraft, pin:PinCredential?, encryptedMqtt:String?=null):Boolean = synchronized(lock){
        require(SettingsValidation.valid(draft) && (!draft.pinEnabled || hasPin || pin!=null))
        require(!draft.mqtt.enabled || hasMqttCredentials || encryptedMqtt!=null)
        val keys=mutableListOf("url","port","refresh","brightness","daily_enabled","enabled","http_enabled",
            "mqtt_enabled","mqtt_host","mqtt_port","mqtt_tls","mqtt_nsd_name","device_name","photo_package","pin_disabled","pixel_shift","dashboard_watchdog","auto_brightness","show_over_lock","protect_locked_panel","local_photos","pin_salt","pin_hash","pin_attempts","pin_until","desired_mode")
        if(!hasMqttId && draft.recoveryId.isNotEmpty())keys.add("mqtt_id")
        if(encryptedMqtt!=null)keys.add("mqtt_secret")
        val previous=p.all.filterKeys{it in keys}
        val edit=p.edit().putString("url",draft.url).putInt("port",draft.port)
            .putString("refresh",draft.refresh).putInt("brightness",draft.brightness)
            .putBoolean("daily_enabled",draft.dailyEnabled).putBoolean("enabled",true)
            .putBoolean("http_enabled",draft.httpEnabled).putBoolean("mqtt_enabled",draft.mqtt.enabled)
            .putString("mqtt_host",draft.mqtt.host).putInt("mqtt_port",draft.mqtt.port).putBoolean("mqtt_tls",draft.mqtt.tls)
            .putString("mqtt_nsd_name",draft.mqtt.serviceName).putString("device_name",draft.deviceName).putString("photo_package",draft.photoPackage)
            .putString("desired_mode",SettingsValidation.preferredMode(desiredMode,draft.url,draft.photoPackage).wire)
            .putBoolean("pin_disabled",!draft.pinEnabled).putBoolean("pixel_shift",draft.pixelShift).putBoolean("dashboard_watchdog",draft.dashboardWatchdog).putBoolean("auto_brightness",draft.autoBrightness).putBoolean("show_over_lock",draft.showOverLock).putBoolean("protect_locked_panel",draft.protectLockedPanel).putString("local_photos",draft.localPhotos.joinToString("\n"))
        if(!hasMqttId && draft.recoveryId.isNotEmpty())edit.putString("mqtt_id",draft.recoveryId)
        if(encryptedMqtt!=null)edit.putString("mqtt_secret",encryptedMqtt)
        if(!draft.pinEnabled)edit.remove("pin_salt").remove("pin_hash").remove("pin_attempts").remove("pin_until")
        else if(pin!=null)edit.putString("pin_salt",pin.salt).putString("pin_hash",pin.hash).remove("pin_attempts").remove("pin_until")
        if(edit.commit())true
        else{
            // SharedPreferences commit may update the in-memory map even if disk I/O failed.
            // Restore only fields touched by this transaction, not concurrent token/desired state.
            val rollback=p.edit()
            keys.forEach{k->when(val v=previous[k]){
                is String->rollback.putString(k,v)
                is Int->rollback.putInt(k,v)
                is Boolean->rollback.putBoolean(k,v)
                is Long->rollback.putLong(k,v)
                else->rollback.remove(k)
            }}
            rollback.apply()
            false
        }
    }
    fun suspendControl():Boolean=p.edit().putBoolean("managed",false).putBoolean("enabled",false).putBoolean("locally_paused",false).putBoolean("desired",true).commit()
    fun checkPin(pin:String):Boolean = synchronized(lock) {
        if(!SettingsValidation.pinOk(pin) || !hasPin || lockedMs()>0) return@synchronized false
        val ok=runCatching{Secrets.same(Secrets.pinHash(pin,p.getString("pin_salt","")!!),p.getString("pin_hash","")!!)}.getOrDefault(false)
        if(ok) p.edit().remove("pin_attempts").remove("pin_until").apply()
        else {
            val count=(p.getInt("pin_attempts",0)+1).coerceAtMost(5)
            p.edit().putInt("pin_attempts",count).putLong("pin_until",if(count>=5) System.currentTimeMillis()+30_000 else 0).commit()
        }
        ok
    }
    fun lockedMs():Long=(p.getLong("pin_until",0)-System.currentTimeMillis()).coerceIn(0,30_000)
    companion object { private val lock=Any() }
}
object SafeLog {
    const val LIMIT=1000
    private val entries=ArrayDeque<String>()
    private var storage:SharedPreferences?=null
    private var lastEvent=""
    private var lastAt=0L
    @Synchronized fun initialize(context:Context){
        if(storage!=null)return
        storage=context.applicationContext.getSharedPreferences("safe_events",Context.MODE_PRIVATE)
        storage?.getString("last_events","")?.lineSequence()?.filter{it.isNotBlank()}?.toList()?.takeLast(LIMIT)?.forEach(entries::addLast)
    }
    /** Call only with fixed, non-sensitive messages. Never append URLs or exception details. */
    @Synchronized fun add(event:String) {
        val now=SystemClock.elapsedRealtime()
        if(event==lastEvent && now-lastAt<10_000) return
        lastEvent=event; lastAt=now
        if(entries.size>=LIMIT) entries.removeFirst()
        entries.addLast(java.time.LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS"))+"  "+event)
        storage?.edit()?.putString("last_events",entries.joinToString("\n"))?.apply()
    }
    @Synchronized fun text(limit:Int=LIMIT):String=entries.toList().takeLast(limit.coerceIn(1,LIMIT)).joinToString("\n").ifEmpty { "No events yet." }
}
