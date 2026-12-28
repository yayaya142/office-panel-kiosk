package com.officepanel.kiosk

import org.eclipse.paho.client.mqttv3.*
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.concurrent.atomic.AtomicLong
import java.net.InetAddress

class MqttFailure(val reason:String):Exception(reason)
class BrokerConnection(val uri:String,val user:String,val password:CharArray):AutoCloseable{
    override fun close(){password.fill('\u0000')}
}
/** Safe diagnostic codes; never return Throwable.message or a host/credential. */
internal object MqttDiagnostics {
    fun code(error:Throwable):String {
        val chain=generateSequence(error){it.cause?.takeIf{cause->cause!==it}}.take(8).toList()
        val known=chain.filterIsInstance<MqttFailure>().firstOrNull()
        if(known!=null)return known.reason.takeIf{it.matches(Regex("[a-z_]{1,64}"))} ?: "connection_failed"
        if(chain.filterIsInstance<MqttException>().any{it.reasonCode in listOf(4,5)})return "authentication_failed"
        if(chain.any{it is javax.net.ssl.SSLException || it is java.security.cert.CertificateException})return "tls_failed"
        if(chain.any{it is java.net.UnknownHostException})return "broker_resolution_failed"
        if(chain.any{it is java.net.SocketTimeoutException} || chain.filterIsInstance<MqttException>().any{it.reasonCode==32000})return "connection_timeout"
        if(chain.any{it is java.net.ConnectException})return "connection_refused_or_unreachable"
        if(chain.any{it is java.net.NoRouteToHostException})return "broker_unreachable"
        return "connection_failed"
    }
    /** Separate transient client; only CONNECT/DISCONNECT, never subscribe, publish, will or device ID. */
    fun probe(connection:BrokerConnection):String=connection.use{broker->
        val client=MqttClient(broker.uri,"opk-test-"+java.util.UUID.randomUUID().toString().replace("-","").take(12),MemoryPersistence())
        try{
            client.setTimeToWait(8_000)
            client.connect(MqttConnectOptions().apply{
                mqttVersion=MqttConnectOptions.MQTT_VERSION_3_1_1
                isCleanSession=true;isAutomaticReconnect=false;connectionTimeout=6;keepAliveInterval=20
                userName=broker.user;password=broker.password
                if(broker.uri.startsWith("ssl://"))isHttpsHostnameVerificationEnabled=true
            })
            "connected"
        }catch(e:Exception){code(e)}
        finally{
            if(client.isConnected)runCatching{client.disconnect(1000)}
            runCatching{client.close(true)}
        }
    }
}

/** Same dependency and transport in Android and host integration tests. */
class MqttLink(private val topics:MqttTopics,private val broker:BrokerConnection,private val wakeWorker:()->Unit={}):AutoCloseable{
    val inbox=MqttInbox(topics)
    private val client=MqttAsyncClient(broker.uri,"opk_${topics.id}",MemoryPersistence())
    val connected get()=client.isConnected
    fun connect(log:(String)->Unit={}){
        client.setCallback(object:MqttCallback{
            override fun connectionLost(cause:Throwable?){wakeWorker()}
            override fun deliveryComplete(token:IMqttDeliveryToken?){}
            override fun messageArrived(topic:String,message:MqttMessage){
                inbox.receive(topic,message.payload,message.isRetained);wakeWorker()
            }
        })
        val options=MqttConnectOptions().apply{
            mqttVersion=MqttConnectOptions.MQTT_VERSION_3_1_1
            isCleanSession=true
            isAutomaticReconnect=false
            connectionTimeout=6
            // Shorter MQTT keepalive for a mains-powered wall tablet; no busy reconnect loops.
            keepAliveInterval=10
            maxInflight=10
            userName=broker.user
            password=broker.password
            setWill(topics.availability,"offline".toByteArray(Charsets.UTF_8),1,true)
            if(broker.uri.startsWith("ssl://"))isHttpsHostnameVerificationEnabled=true
        }
        client.connect(options).waitForCompletion(8000)
        log("MQTT broker login accepted; subscribing to control topics")
        client.subscribe(topics.subscriptions,intArrayOf(1,1,0,1,1,1,0,0,1)).waitForCompletion(6000)
        log("MQTT subscriptions accepted; waiting for retained synchronization")
        // Mosquitto queues retained subscription replay before a later self-published marker.
        // A unique non-retained marker proves our callback has drained preceding messages.
        val nonce=java.util.UUID.randomUUID().toString().replace("-","")
        publish(MqttPublication(topics.sync,nonce,false))
        val until=System.nanoTime()+6_000_000_000L
        while(connected && !inbox.synced(nonce) && System.nanoTime()<until)Thread.sleep(20)
        if(!inbox.synced(nonce))throw MqttFailure("retained_sync_failed")
        log("MQTT retained synchronization complete")
    }
    fun publish(p:MqttPublication)=publishAll(listOf(p))
    /** Pipeline a bounded group of QoS 1 publications; acknowledge every token before committing
     * the sent-state cache. The MQTT worker remains the only publisher, with a single deadline
     * per group instead of one round trip per topic. */
    fun publishAll(publications:List<MqttPublication>){
        for(group in publications.chunked(8)){
            val deadline=System.nanoTime()+4_000_000_000L
            val tokens=group.map{p->client.publish(p.topic,p.payload.toByteArray(Charsets.UTF_8),p.qos,p.retain)}
            for(token in tokens){
                val remaining=(deadline-System.nanoTime())/1_000_000
                if(remaining<=0 && !token.isComplete)throw MqttFailure("publish_timeout")
                token.waitForCompletion(remaining.coerceAtLeast(1))
            }
        }
    }
    fun close(graceful:Boolean){
        try{
            if(connected && graceful){
                val offline=runCatching{publish(MqttPublication(topics.availability,"offline"))}.isSuccess
                if(offline)runCatching{client.disconnect(1000).waitForCompletion(2000)}
            }
            // Unhealthy or invalidated transports use LWT instead of waiting for an
            // offline publish on a broken socket. Explicit ordinary shutdown is graceful.
            if(connected)runCatching{client.disconnectForcibly(0,1000,false)}
            runCatching{client.close(true)}
        }finally{broker.close()}
    }
    override fun close()=close(true)
}
data class MqttOutcome(val error:String?=null,val defer:Boolean=false)

/** One long-lived worker, no synchronous MQTT operations on Android main/callback threads. */
class MqttSupervisor(
    private val topics:()->MqttTopics,
    private val enabled:()->Boolean,
    private val resolve:()->BrokerConnection,
    private val snapshot:()->Map<String,String>,
    private val execute:(MqttCommand)->MqttOutcome,
    private val log:(String)->Unit,
    private val syncEpoch:()->Long={0L},
    private val afterSync:(Long,List<MqttCommand>)->List<MqttCommand> = {_,commands->commands}
):AutoCloseable{
    @Volatile private var running=true
    @Volatile var phase="disabled";private set
    @Volatile var lastError="none";private set
    private val revision=AtomicLong()
    private val signal=Object()
    private val signalVersion=AtomicLong()
    private val networkVersion=AtomicLong()
    private val worker=Thread({runLoop()},"office-panel-mqtt").apply{isDaemon=true}
    fun start(){worker.start()}
    fun reconfigure(){revision.incrementAndGet();networkAvailable()}
    private fun signalWorker(){synchronized(signal){signalVersion.incrementAndGet();signal.notifyAll()}}
    fun networkAvailable(){networkVersion.incrementAndGet();signalWorker()}
    /** Local state events wake telemetry without falsely resetting network backoff. */
    fun stateChanged()=signalWorker()
    private fun waitFor(ms:Long,epoch:Long,observed:Long=signalVersion.get()){
        synchronized(signal){if(running && revision.get()==epoch && signalVersion.get()==observed)signal.wait(ms)}
    }
    private fun waitBackoff(ms:Long,epoch:Long,network:Long){
        val deadline=System.nanoTime()+ms*1_000_000
        synchronized(signal){
            while(running && revision.get()==epoch && networkVersion.get()==network){
                val remaining=(deadline-System.nanoTime())/1_000_000
                if(remaining<=0)break
                signal.wait(remaining)
            }
        }
    }
    private fun active(epoch:Long)=running && revision.get()==epoch && enabled()
    private fun runLoop(){
        val backoff=Backoff(1000,30_000)
        var observedRevision=-1L
        while(running){
            val epoch=revision.get()
            if(epoch!=observedRevision){backoff.reset();observedRevision=epoch}
            if(!enabled()){phase="disabled";waitFor(30_000,epoch);continue}
            var link:MqttLink?=null
            var endpoint:BrokerConnection?=null
            var connectedAt=0L
            val attemptStarted=System.nanoTime()
            val attemptNetwork=networkVersion.get()
            var failed=false
            try{
                phase="discovering"
                log("MQTT receiver resolving broker")
                val syncGeneration=syncEpoch()
                val t=topics()
                endpoint=resolve()
                if(!active(epoch))continue
                phase="connecting"
                log("MQTT receiver endpoint resolved; connecting")
                val session=MqttLink(t,endpoint,::signalWorker)
                link=session
                session.connect(log)
                if(!active(epoch))continue
                var sent=emptyMap<String,String>()
                fun publishState(force:Boolean=false){
                    val values=snapshot()
                    lastError=t.recoveredCommandError(values,lastError)
                    val state=t.state(values,lastError)
                    session.publishAll(state.filter{force || sent[it.topic]!=it.payload})
                    sent=state.associate{it.topic to it.payload}
                }
                fun announce(){
                    session.publishAll(t.discoveries())
                    publishState(true)
                    session.publish(MqttPublication(t.availability,"online"))
                }
                // Merge persisted fallback only after retained replay. Screen OFF first, then
                // mode/brightness, screen ON last, so mode never wakes the display by itself.
                fun process(commands:List<MqttCommand>,initialReplay:Boolean=false){
                    for(c in prioritizeCommands(commands)){
                        if(!active(epoch) || !session.connected)break
                        val start=System.nanoTime()
                        val outcome=runCatching{execute(c)}.getOrElse{MqttOutcome("operation_failed")}
                        val elapsed=(System.nanoTime()-start)/1_000_000
                        val action=c.action.name.lowercase(java.util.Locale.ROOT)
                        if(outcome.error!=null){lastError="$action:"+outcome.error;log("MQTT command error: $lastError")}
                        else {
                            log("MQTT command accepted: $action"+if(elapsed>=250)" execution_ms=$elapsed" else "")
                            if(lastError.startsWith("$action:") || lastError=="invalid_command")lastError="none"
                        }
                        if(outcome.defer)session.inbox.retry(c)
                        if(!initialReplay)publishState()
                    }
                }
                process(afterSync(syncGeneration,session.inbox.take()),initialReplay=true)
                if(!active(epoch))continue
                log("MQTT publishing HA discovery and state")
                announce()
                connectedAt=System.nanoTime()
                phase="online";log("MQTT online; startup_ms=${(connectedAt-attemptStarted)/1_000_000}")
                var fullAt=connectedAt
                while(active(epoch) && session.connected){
                    val observedSignal=signalVersion.get()
                    if(session.inbox.invalid())lastError="invalid_command"
                    val pending=session.inbox.take()
                    if(pending.isNotEmpty())process(pending)
                    val now=System.nanoTime()
                    if(session.inbox.birth()){announce();fullAt=now}
                    else {
                        val heartbeat=now-fullAt>=60_000_000_000L
                        if(heartbeat || pending.isEmpty())publishState(heartbeat)
                        if(heartbeat){session.publish(MqttPublication(t.availability,"online"));fullAt=now}
                    }
                    waitFor(1000,epoch,observedSignal)
                }
                if(active(epoch))throw MqttFailure("connection_lost")
            }catch(e:Exception){
                failed=true
                if(active(epoch)){
                    phase=MqttDiagnostics.code(e)
                    log("MQTT connection: $phase; retry scheduled")
                }
            }finally{
                link?.close(graceful=!failed && revision.get()==epoch)
                endpoint?.close()
            }
            if(!active(epoch))continue
            if(connectedAt!=0L && System.nanoTime()-connectedAt>30_000_000_000L)backoff.reset()
            // A real Android network notification that arrives during resolution or cleanup
            // must not be lost before the next backoff wait. Routine MQTT messages never reset it.
            if(networkVersion.get()!=attemptNetwork){backoff.reset();continue}
            waitBackoff(backoff.take(),epoch,attemptNetwork)
            if(networkVersion.get()!=attemptNetwork)backoff.reset()
        }
        phase="disabled"
    }
    override fun close(){running=false;signalWorker()}
}

object MqttEndpoint {
    fun uri(settings:MqttSettings,host:String):String {
        val raw=host.removePrefix("[").removeSuffix("]")
        require(MqttSettings.hostValid(raw))
        val bracket=if(raw.contains(':'))"[$raw]" else raw
        return "${if(settings.tls)"ssl" else "tcp"}://$bracket:${settings.port}"
    }
    fun isPrivate(address:InetAddress):Boolean=address.isSiteLocalAddress || address.isLinkLocalAddress ||
        address.isLoopbackAddress || (address.address.size==16 && (address.address[0].toInt() and 254)==252)
}
