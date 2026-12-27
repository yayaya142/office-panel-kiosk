package com.officepanel.kiosk

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A bounded discovery scan on the MQTT worker. Resolve exactly one matching instance. */
@Suppress("DEPRECATION")
class HaNsd(context:Context) {
    private val nsd=context.getSystemService(NsdManager::class.java)
    private val wifi=context.applicationContext.getSystemService(WifiManager::class.java)
    data class Found(val name:String,val address:InetAddress)
    fun discover(preferred:String):Found{
        val lock=wifi.createMulticastLock("OfficePanel:HA-discovery").apply{setReferenceCounted(false)}
        val candidates=LinkedHashMap<String,NsdServiceInfo>()
        val finished=CountDownLatch(1)
        val preferredFound=CountDownLatch(1)
        val listener=object:NsdManager.DiscoveryListener{
            override fun onDiscoveryStarted(serviceType:String){}
            override fun onDiscoveryStopped(serviceType:String){finished.countDown();preferredFound.countDown()}
            override fun onStartDiscoveryFailed(serviceType:String,errorCode:Int){finished.countDown();preferredFound.countDown()}
            override fun onStopDiscoveryFailed(serviceType:String,errorCode:Int){finished.countDown();preferredFound.countDown()}
            override fun onServiceFound(info:NsdServiceInfo){
                if(info.serviceType.trimEnd('.')!="_home-assistant._tcp")return
                synchronized(candidates){if(candidates.size<32 || info.serviceName==preferred)candidates[info.serviceName]=info}
                if(preferred.isNotEmpty() && info.serviceName==preferred)preferredFound.countDown()
            }
            override fun onServiceLost(info:NsdServiceInfo){synchronized(candidates){candidates.remove(info.serviceName)}}
        }
        try{
            lock.acquire()
            nsd.discoverServices("_home-assistant._tcp.",NsdManager.PROTOCOL_DNS_SD,listener)
            try{(if(preferred.isNotEmpty())preferredFound else finished).await(5,TimeUnit.SECONDS)}finally{runCatching{nsd.stopServiceDiscovery(listener)}}
            val found=synchronized(candidates){
                if(preferred.isNotEmpty())candidates[preferred] ?: throw MqttFailure("ha_instance_not_found")
                else if(candidates.size==1)candidates.values.first() else throw MqttFailure(if(candidates.isEmpty())"ha_not_found" else "multiple_ha_instances")
            }
            val resolved=CountDownLatch(1)
            var address:InetAddress?=null
            nsd.resolveService(found,object:NsdManager.ResolveListener{
                override fun onResolveFailed(info:NsdServiceInfo,errorCode:Int){resolved.countDown()}
                override fun onServiceResolved(info:NsdServiceInfo){address=info.host;resolved.countDown()}
            })
            if(!resolved.await(5,TimeUnit.SECONDS))throw MqttFailure("ha_resolution_timeout")
            val result=address ?: throw MqttFailure("ha_resolution_failed")
            if(!Lan.allowed(result) || result.isLoopbackAddress)throw MqttFailure("ha_not_on_local_link")
            return Found(found.serviceName,result)
        }finally{runCatching{if(lock.isHeld)lock.release()}}
    }
}


/** Shared resolver for the real receiver and an explicit connection test. Test never saves discovery state. */
internal fun resolveMqttUri(context:Context,settings:MqttSettings,remember:((String)->Boolean)?=null):String{
    if(!settings.valid())throw MqttFailure("invalid_configuration")
    val host=if(settings.host.isBlank()){
        val found=HaNsd(context).discover(settings.serviceName)
        if(remember!=null && !remember(found.name))throw MqttFailure("configuration_changed")
        found.address.hostAddress ?: throw MqttFailure("ha_resolution_failed")
    }else{
        val manual=settings.host.removePrefix("[").removeSuffix("]")
        val addresses=try{InetAddress.getAllByName(manual)}catch(_:java.net.UnknownHostException){throw MqttFailure("broker_resolution_failed")}
        if(addresses.isEmpty() || addresses.any{!MqttEndpoint.isPrivate(it)})throw MqttFailure("broker_not_private")
        if(settings.tls)manual else addresses.first().hostAddress ?: throw MqttFailure("broker_resolution_failed")
    }
    return runCatching{MqttEndpoint.uri(settings,host)}.getOrElse{throw MqttFailure("broker_address_unsupported")}
}
