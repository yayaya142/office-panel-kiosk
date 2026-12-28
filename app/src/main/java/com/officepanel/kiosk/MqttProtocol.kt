package com.officepanel.kiosk

import java.net.URI

data class MqttSettings(val enabled:Boolean=false,val host:String="",val port:Int=1883,val tls:Boolean=false,val serviceName:String=""){
    fun valid():Boolean=port in 1..65535 && serviceName.length<=100 && !serviceName.any{it.isISOControl()} &&
        (host.isEmpty() || hostValid(host)) && (!tls || host.isNotEmpty())
    companion object{
        fun hostValid(host:String):Boolean{
            if(host.length !in 1..253 || host.any{it.isWhitespace() || it.isISOControl() || it in "/@?#\\%"} )return false
            return if(host.contains(':')){
                val h=host.removePrefix("[").removeSuffix("]")
                h.contains(':') && runCatching{URI("http://[$h]/").host!=null}.getOrDefault(false)
            }else host.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?")) && !host.contains("..")
        }
        fun credentialsValid(user:String,password:String)=user.length in 1..256 && password.length in 1..512 &&
            !user.any{it.isISOControl()} && !password.any{it.isISOControl()}
    }
}

enum class MqttAction{SCREEN,BRIGHTNESS,ADAPTIVE,RELOAD,MODE,EXIT,ENTER}
data class MqttCommand(val action:MqttAction,val value:String,val retained:Boolean)
data class MqttPublication(val topic:String,val payload:String,val retain:Boolean=true,val qos:Int=1)
class MqttTopics(val id:String,val version:String,val deviceName:String="Office Panel"){
    init{require(id.matches(Regex("[a-f0-9]{32}")))}
    val root="office_panel/$id"
    val availability="$root/availability"
    val screenSet="$root/screen/set"
    val brightSet="$root/brightness/set"
    val reloadSet="$root/reload/set"
    val modeSet="$root/mode/set"
    val adaptiveSet="$root/brightness/auto/set"
    val enterSet="$root/kiosk/enter"
    val exitSet="$root/kiosk/exit"
    val sync="$root/sync"
    val birth="homeassistant/status"
    val subscriptions=arrayOf(screenSet,brightSet,reloadSet,birth,modeSet,sync,exitSet,enterSet,adaptiveSet)
    private fun q(s:String)="\""+s.replace("\\","\\\\").replace("\"","\\\"")+"\""
    private fun obj(vararg fields:Pair<String,String>)=fields.joinToString(",", "{","}"){(k,v)->q(k)+":"+v}
    private fun str(k:String,v:String)=k to q(v)
    private val device=obj("identifiers" to "[${q("office_panel_$id")}]",str("name",deviceName),str("manufacturer","Office Panel"),str("model","Android Kiosk"),str("sw_version",version))
    private fun config(component:String,key:String,name:String,vararg extras:Pair<String,String>):MqttPublication {
        val fields=arrayOf(str("name",name),str("unique_id","office_panel_${id}_$key"),str("availability_topic",availability),
            str("payload_available","online"),str("payload_not_available","offline"),"device" to device)
        return MqttPublication("homeassistant/$component/office_panel_$id/$key/config",obj(*fields,*extras))
    }
    fun discoveries()=listOf(
        config("select","mode","Mode",str("state_topic","$root/mode/select_state"),str("command_topic",modeSet),
            "options" to "[\"Panel\",\"Photos\"]","optimistic" to "false","retain" to "true","qos" to "1"),
        config("sensor","actual_mode","Actual mode",str("state_topic","$root/mode/state")),
        config("switch","screen","Screen",str("state_topic","$root/screen/state"),str("command_topic",screenSet),
            str("payload_on","ON"),str("payload_off","OFF"),"optimistic" to "false","retain" to "true","qos" to "1"),
        config("number","brightness","Brightness",str("state_topic","$root/brightness/state"),str("command_topic",brightSet),
            str("unit_of_measurement","%"),"min" to "0","max" to "100","step" to "1","optimistic" to "false","retain" to "true","qos" to "1"),
        config("switch","auto_brightness","Automatic brightness",str("state_topic","$root/brightness/auto/state"),str("command_topic",adaptiveSet),
            str("payload_on","ON"),str("payload_off","OFF"),"optimistic" to "false","retain" to "true","qos" to "1"),
        config("button","enter","Enter kiosk",str("command_topic",enterSet),str("payload_press","PRESS"),"retain" to "false","qos" to "0"),
        config("button","reload","Reload dashboard",str("command_topic",reloadSet),str("payload_press","PRESS"),"retain" to "false","qos" to "0"),
        config("button","exit","Exit kiosk",str("command_topic",exitSet),str("payload_press","PRESS"),"retain" to "false","qos" to "0"),
        config("binary_sensor","kiosk_paused","Kiosk paused",str("state_topic","$root/kiosk/paused"),str("payload_on","ON"),str("payload_off","OFF")),
        config("sensor","battery","Battery",str("state_topic","$root/battery/state"),str("unit_of_measurement","%"),str("device_class","battery"),str("state_class","measurement")),
        config("binary_sensor","charging","Charging",str("state_topic","$root/charging/state"),str("device_class","battery_charging"),str("payload_on","ON"),str("payload_off","OFF")),
        config("sensor","dashboard","Dashboard state",str("state_topic","$root/dashboard/state")),
        config("sensor","version","Version",str("state_topic","$root/version/state"),str("entity_category","diagnostic")),
        config("sensor","desired","Desired screen",str("state_topic","$root/screen/desired"),str("entity_category","diagnostic")),
        config("sensor","display","Physical display state",str("state_topic","$root/display/state"),str("entity_category","diagnostic")),
        config("sensor","error","Last command error",str("state_topic","$root/error/state"),str("entity_category","diagnostic"))
    )
    fun command(topic:String,payload:String,retained:Boolean):MqttCommand?=when(topic){
        modeSet->DisplayMode.parse(payload)?.let{MqttCommand(MqttAction.MODE,it.wire,retained)}
        screenSet->if(payload in listOf("ON","OFF"))MqttCommand(MqttAction.SCREEN,payload,retained)else null
        brightSet->if(payload.matches(Regex("(?:0|[1-9][0-9]{0,2})(?:\\.0+)?")) && payload.toDoubleOrNull()?.let{it in 0.0..100.0}==true)
            MqttCommand(MqttAction.BRIGHTNESS,payload.toDouble().toInt().toString(),retained)else null
        adaptiveSet->if(payload in listOf("ON","OFF"))MqttCommand(MqttAction.ADAPTIVE,payload,retained)else null
        enterSet->if(!retained && payload=="PRESS")MqttCommand(MqttAction.ENTER,payload,false)else null
        exitSet->if(!retained && payload=="PRESS")MqttCommand(MqttAction.EXIT,payload,false)else null
        reloadSet->if(!retained && payload=="PRESS")MqttCommand(MqttAction.RELOAD,payload,false)else null
        else->null
    }
    fun recoveredCommandError(values:Map<String,String>,error:String):String {
        val recovered=values["actual_mode"]==values["desired_mode"] && values["actual_mode"] in listOf("Panel","Photos") &&
            (values["mode_error"]==null || values["mode_error"]=="none")
        return if(recovered && error in listOf("mode:screen_off_deferred","mode:keyguard_locked","mode:activity_not_confirmed","mode:usage_access_required"))"none" else error
    }
    fun state(values:Map<String,String>,error:String):List<MqttPublication>{
        val actual=when{values["screen_on"]=="true" && values["display_state"]=="on"->"ON";values["screen_on"]=="false" && values["display_state"]=="off"->"OFF";else->"None"}
        fun value(k:String)=values[k] ?: "None"
        fun bool(k:String)=when(values[k]){"true"->"ON";"false"->"OFF";else->"None"}
        val modeError=values["mode_error"]?.takeIf{it!="none"}
        val commandError=recoveredCommandError(values,error)
        val errors=listOfNotNull(commandError.takeIf{it!="none"},modeError?.let{"mode:$it"},
            values["brightness_error"]?.takeIf{it!="none"}?.let{"brightness:$it"},
            values["power_error"]?.takeIf{it!="none"}?.let{"power:$it"}).distinct()
        return listOf("mode/select_state" to (values["actual_mode"]?.takeIf{DisplayMode.parse(it)!=null} ?: "None"),
            "mode/state" to (values["actual_mode"] ?: "unknown"),"mode/desired" to (values["desired_mode"] ?: "unknown"),
            "mode/reason" to (values["mode_reason"] ?: "none"),
            "screen/state" to actual,"screen/desired" to bool("desired_on"),"brightness/state" to (values["brightness_actual"] ?: value("brightness")),
            "brightness/auto/state" to bool("auto_brightness_actual"),"brightness/auto/desired" to bool("auto_brightness"),
            "battery/state" to value("battery_percent"),"charging/state" to bool("charging"),"dashboard/state" to value("dashboard_state"),
            "kiosk/paused" to bool("kiosk_paused"),"version/state" to version,"display/state" to value("display_state"),"error/state" to errors.joinToString(";").ifEmpty{"none"}).map{MqttPublication("$root/${it.first}",it.second)}
    }
}

/** Bounded coalescing inbox: newest target per control, one transient reload, one birth. */
class MqttInbox(private val topics:MqttTopics){
    private val queued=LinkedHashMap<MqttAction,MqttCommand>()
    private var born=false
    private var bad=false
    private var fence:String?=null
    @Synchronized fun synced(nonce:String)=fence==nonce
    @Synchronized fun receive(topic:String,bytes:ByteArray,retained:Boolean){
        if(bytes.size>32){bad=true;return}
        val text=bytes.toString(Charsets.UTF_8)
        if(topic==topics.sync){if(!retained)fence=text;return}
        if(topic==topics.birth){if(text=="online")born=true;return}
        if((topic==topics.reloadSet || topic==topics.exitSet || topic==topics.enterSet) && retained)return // Never replay a retained button on subscription.
        val c=topics.command(topic,text,retained)
        if(c==null){bad=true;return}
        queued[c.action]=c
    }
    @Synchronized fun take():List<MqttCommand> = queued.values.toList().also{queued.clear()}
    @Synchronized fun retry(c:MqttCommand){if(c.action !in listOf(MqttAction.RELOAD,MqttAction.EXIT,MqttAction.ENTER) && !queued.containsKey(c.action))queued[c.action]=c}
    @Synchronized fun birth():Boolean=born.also{born=false}
    @Synchronized fun invalid():Boolean=bad.also{bad=false}
}
