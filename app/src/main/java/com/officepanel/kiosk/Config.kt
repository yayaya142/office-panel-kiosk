package com.officepanel.kiosk

import android.content.Context
import android.content.SharedPreferences
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque

class Config(context:Context) {
    private val p:SharedPreferences=context.getSharedPreferences("kiosk",Context.MODE_PRIVATE)
    var url:String get()=p.getString("url","")!!; set(v){p.edit().putString("url",v).apply()}
    var port:Int get()=p.getInt("port",2324); set(v){p.edit().putInt("port",v).apply()}
    var desired:Boolean get()=p.getBoolean("desired",true); set(v){p.edit().putBoolean("desired",v).commit()}
    var enabled:Boolean get()=p.getBoolean("enabled",true); set(v){p.edit().putBoolean("enabled",v).commit()}
    var managed:Boolean get()=p.getBoolean("managed",false); set(v){p.edit().putBoolean("managed",v).commit()}
    var refresh:String get()=p.getString("refresh","04:30")!!; set(v){p.edit().putString("refresh",v).apply()}
    var lastRefresh:String get()=p.getString("last_refresh","")!!; set(v){p.edit().putString("last_refresh",v).apply()}
    var brightness:Int get()=p.getInt("brightness",70); set(v){p.edit().putInt("brightness",v).apply()}
    val configured get()=url.isNotBlank() && hasPin
    val hasPin get()=p.contains("pin_hash")
    val token:String get()=synchronized(lock) { p.getString("token",null) ?: Secrets.random().also { p.edit().putString("token",it).commit() } }
    fun rotateToken():String = synchronized(lock) { Secrets.random().also { p.edit().putString("token",it).commit() } }
    fun setPin(pin:String) {
        require(pin.matches(Regex("[0-9]{4,12}")))
        val salt=Secrets.random(16)
        p.edit().putString("pin_salt",salt).putString("pin_hash",Secrets.pinHash(pin,salt)).commit()
        resetAttempts()
    }
    fun checkPin(pin:String):Boolean {
        if(!hasPin || lockedMs()>0) return false
        val ok=Secrets.same(Secrets.pinHash(pin,p.getString("pin_salt","")!!),p.getString("pin_hash","")!!)
        if(ok) resetAttempts() else {
            val count=p.getInt("pin_attempts",0)+1
            p.edit().putInt("pin_attempts",count).putLong("pin_until",if(count>=5) System.currentTimeMillis()+30_000 else 0).commit()
        }
        return ok
    }
    fun lockedMs():Long=(p.getLong("pin_until",0)-System.currentTimeMillis()).coerceIn(0,30_000)
    private fun resetAttempts(){ p.edit().remove("pin_attempts").remove("pin_until").apply() }
    companion object { private val lock=Any() }
}
object SafeLog {
    private val entries=ArrayDeque<String>()
    private var storage:SharedPreferences?=null
    @Synchronized fun initialize(context:Context){
        if(storage!=null)return
        storage=context.applicationContext.getSharedPreferences("safe_events",Context.MODE_PRIVATE)
        storage?.getString("last_events","")?.lineSequence()?.filter{it.isNotBlank()}?.take(40)?.forEach(entries::addLast)
    }
    @Synchronized fun add(event:String) {
        if(entries.size>=40) entries.removeFirst()
        entries.addLast(java.time.LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"))+"  "+event)
        storage?.edit()?.putString("last_events",entries.joinToString("\n"))?.apply()
    }
    @Synchronized fun text():String=entries.joinToString("\n").ifEmpty { "No events yet." }
}
