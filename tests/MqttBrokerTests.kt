package com.officepanel.kiosk

import org.eclipse.paho.client.mqttv3.*
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.io.File
import java.net.ServerSocket
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private const val USER="fixture-only"
private const val PASS="fixture-only-test-password"
private val topics=MqttTopics("c".repeat(32),"0.3.0")
private fun options()=MqttConnectOptions().apply{isCleanSession=true;userName=USER;password=PASS.toCharArray();connectionTimeout=4;keepAliveInterval=5}
private fun await(label:String,timeout:Long=15_000,check:()->Boolean){
    val until=System.nanoTime()+timeout*1_000_000
    while(System.nanoTime()<until){if(check())return;Thread.sleep(40)}
    error("Timed out: $label")
}
private class Observer(uri:String):AutoCloseable{
    private val seen=ConcurrentHashMap<String,String>()
    private val counts=ConcurrentHashMap<String,AtomicInteger>()
    val client=MqttClient(uri,"observer-"+System.nanoTime(),MemoryPersistence())
    init{
        client.setTimeToWait(4000)
        client.setCallback(object:MqttCallback{
            override fun connectionLost(cause:Throwable?){}
            override fun deliveryComplete(token:IMqttDeliveryToken?){}
            override fun messageArrived(topic:String,m:MqttMessage){seen[topic]=m.payload.toString(Charsets.UTF_8);counts.computeIfAbsent(topic){AtomicInteger()}.incrementAndGet()}
        })
        client.connect(options());client.subscribe("#",1)
    }
    fun get(suffix:String)=seen[topics.root+"/"+suffix]
    fun value(topic:String)=seen[topic]
    fun count(topic:String)=counts[topic]?.get() ?: 0
    fun send(topic:String,value:String,retain:Boolean=true,qos:Int=1){client.publish(topic,value.toByteArray(),qos,retain)}
    override fun close(){runCatching{if(client.isConnected)client.disconnect()};runCatching{client.close(true)}}
}
/** Keep TCP sockets open while discarding bytes to emulate a dead Wi-Fi link, not a clean TCP close. */
private class StallProxy(private val upstreamPort:Int):AutoCloseable{
    private val listener=ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))
    val uri="tcp://127.0.0.1:${listener.localPort}"
    val stalled=AtomicBoolean(false)
    @Volatile private var client:Socket?=null
    @Volatile private var upstream:Socket?=null
    private fun pump(from:Socket,to:Socket){
        Thread({
            runCatching{
                val buf=ByteArray(8192)
                while(true){
                    val n=from.getInputStream().read(buf);if(n<0)break
                    if(!stalled.get()){to.getOutputStream().write(buf,0,n);to.getOutputStream().flush()}
                }
            }
        },"mqtt-proxy-pump").apply{isDaemon=true;start()}
    }
    init{
        Thread({
            runCatching{
                val c=listener.accept();client=c;val b=Socket("127.0.0.1",upstreamPort);upstream=b
                pump(c,b);pump(b,c)
            }
        },"mqtt-proxy-accept").apply{isDaemon=true;start()}
    }
    override fun close(){runCatching{listener.close()};runCatching{client?.close()};runCatching{upstream?.close()}}
}
private class Fixture(private val dir:File,private val port:Int):AutoCloseable{
    private var process:Process?=null
    private val bin=System.getenv("MOSQUITTO_BIN") ?: "mosquitto"
    init{
        val passwd=System.getenv("MOSQUITTO_PASSWD_BIN") ?: "mosquitto_passwd"
        check(ProcessBuilder(passwd,"-b","-c",File(dir,"passwd").path,USER,PASS).redirectErrorStream(true).start().waitFor()==0)
    }
    fun start(host:String){
        val conf=File(dir,"broker.conf")
        conf.writeText("listener $port $host\nallow_anonymous false\npassword_file ${File(dir,"passwd").path}\npersistence true\npersistence_location ${dir.path}/\npersistence_file retain.db\nautosave_interval 1\nlog_type error\n")
        process=ProcessBuilder(bin,"-c",conf.path).redirectErrorStream(true).redirectOutput(File(dir,"broker.log")).start()
        await("broker start",5000){runCatching{Socket(host,port).use{};true}.getOrDefault(false) && process?.isAlive==true}
    }
    fun stop(){process?.let{it.destroy();check(it.waitFor(5,java.util.concurrent.TimeUnit.SECONDS))};process=null}
    override fun close(){stop()}
}
fun main(args:Array<String>){
    if(args.firstOrNull()=="child"){
        val t=MqttTopics("d".repeat(32),"0.3.0")
        val link=MqttLink(t,BrokerConnection(args[1],USER,PASS.toCharArray()))
        link.connect();link.publish(MqttPublication(t.availability,"online"))
        Thread.sleep(60_000);return
    }
    val retryAttempts=AtomicInteger()
    val offline=MqttSupervisor({topics},{true},{
        retryAttempts.incrementAndGet();throw MqttFailure("broker_unreachable")
    },{emptyMap()},{MqttOutcome()},{})
    try{
        offline.start()
        await("first offline attempt"){retryAttempts.get()==1}
        repeat(10){offline.stateChanged();Thread.sleep(20)}
        check(retryAttempts.get()==1) // telemetry events must not defeat the reconnect backoff
        offline.networkAvailable()
        await("network event interrupts reconnect backoff",1000){retryAttempts.get()>=2}
        println("PASS network event accelerates reconnect; telemetry does not defeat backoff")
    }finally{offline.close()}
    val dir=java.nio.file.Files.createTempDirectory("opk-broker-test").toFile()
    val port=ServerSocket(0).use{it.localPort}
    val endpoint=AtomicReference("tcp://127.0.0.1:$port")
    val actual=AtomicBoolean(false);val desired=AtomicBoolean(false);val bright=AtomicInteger(70);val battery=AtomicInteger(75)
    val reloads=AtomicInteger();val fail=AtomicBoolean(false);val calls=AtomicInteger();val resolves=AtomicInteger()
    val enabled=AtomicBoolean(true);val paused=AtomicBoolean(false);val exits=AtomicInteger();val enters=AtomicInteger();val adaptive=AtomicBoolean(false)
    val mode=AtomicReference("Panel");val modeDesired=AtomicReference("Panel")
    val deferMode=AtomicBoolean(false);val modeFailure=AtomicReference("none")
    val replay=AtomicReference<List<MqttCommand>>(emptyList())
    fun worker()=MqttSupervisor({topics},{enabled.get()},{
        resolves.incrementAndGet();BrokerConnection(endpoint.get(),USER,PASS.toCharArray())
    },{
        mapOf("screen_on" to actual.get().toString(),"desired_on" to desired.get().toString(),
            "display_state" to if(actual.get())"on" else "off","brightness" to bright.get().toString(),
            "actual_mode" to mode.get(),"desired_mode" to modeDesired.get(),"mode_error" to modeFailure.get(),"battery_percent" to battery.get().toString(),"charging" to "false","dashboard_state" to "ready","kiosk_paused" to paused.get().toString(),"auto_brightness" to adaptive.get().toString(),"auto_brightness_actual" to adaptive.get().toString())
    },{cmd->
        calls.incrementAndGet()
        if(paused.get() && !allowedWhilePaused(cmd.action))MqttOutcome("kiosk_paused") else when(cmd.action){
            MqttAction.SCREEN->{desired.set(cmd.value=="ON");if(fail.get())MqttOutcome("wake_failed")else{actual.set(desired.get());MqttOutcome()}}
            MqttAction.BRIGHTNESS->{if(adaptive.get())MqttOutcome("adaptive_brightness_enabled")else{bright.set(cmd.value.toInt());MqttOutcome()}}
            MqttAction.ADAPTIVE->{adaptive.set(cmd.value=="ON");MqttOutcome()}
            MqttAction.ENTER->{paused.set(false);enters.incrementAndGet();MqttOutcome()}
            MqttAction.RELOAD->{reloads.incrementAndGet();MqttOutcome()}
            MqttAction.MODE->{modeDesired.set(cmd.value);if(deferMode.get()){mode.set("unknown");modeFailure.set("keyguard_locked");MqttOutcome("keyguard_locked")}else{mode.set(cmd.value);modeFailure.set("none");MqttOutcome()}}
            MqttAction.EXIT->{paused.set(true);exits.incrementAndGet();MqttOutcome()}
        }
    },{},afterSync={_,commands->replay.set(commands);if(paused.get())commands.filter{allowedWhilePaused(it.action)}else commands})
    var supervisor:MqttSupervisor?=null
    try{
        Fixture(dir,port).use{broker->
            broker.start("127.0.0.1")
            val unauth=MqttClient(endpoint.get(),"invalid-auth",MemoryPersistence())
            try{check(runCatching{unauth.connect(MqttConnectOptions().apply{userName=USER;password="wrong".toCharArray()})}.isFailure)}
            finally{runCatching{unauth.close(true)}}
            println("PASS Mosquitto refuses wrong credentials")
            Observer(endpoint.get()).use{ha->
                ha.send(topics.screenSet,"ON");ha.send(topics.modeSet,"Photos");ha.send(topics.brightSet,"37");ha.send(topics.reloadSet,"PRESS",true);ha.send(topics.exitSet,"PRESS",true);ha.send(topics.enterSet,"PRESS",true)
                supervisor=worker().also{it.start()}
                await("retained commands and discovery"){ha.get("screen/state")=="ON" && ha.get("brightness/state")=="37" &&
                    ha.value(topics.availability)=="online" && topics.discoveries().all{ha.value(it.topic)==it.payload}}
                val versionTopic=topics.root+"/version/state"
                check(ha.count(versionTopic)==1) // one complete state after retained replay, not one per command
                val initialVersionCount=ha.count(versionTopic)
                val initialBrightCount=ha.count(topics.root+"/brightness/state")
                val stateTopics=topics.state(emptyMap(),"none").map{it.topic}
                val initialStateCount=stateTopics.sumOf{ha.count(it)}
                val latencies=mutableListOf<Long>()
                for(level in 40..59){
                    val start=System.nanoTime()
                    ha.send(topics.brightSet,level.toString())
                    val deadline=start+4_000_000_000
                    while(ha.get("brightness/state")!=level.toString() && System.nanoTime()<deadline)Thread.sleep(5)
                    check(ha.get("brightness/state")==level.toString())
                    latencies.add((System.nanoTime()-start)/1_000_000)
                }
                check(ha.count(versionTopic)==initialVersionCount)
                await("twenty brightness publications"){ha.count(topics.root+"/brightness/state")>=initialBrightCount+20}
                check(ha.count(topics.root+"/brightness/state")==initialBrightCount+20)
                check(stateTopics.sumOf{ha.count(it)}==initialStateCount+20)
                // Unchanged topics (version/battery/etc.) must not be republished on commands.
                check(ha.count(topics.root+"/battery/state")==1)
                val sorted=latencies.sorted()
                println("PASS 20 brightness commands: one changed publication each; host round-trip p50=${sorted[9]}ms p95=${sorted[18]}ms")
                battery.set(74);supervisor!!.stateChanged()
                await("event-driven local telemetry"){ha.get("battery/state")=="74"}
                ha.send(topics.brightSet,"37");await("restore fixture brightness"){ha.get("brightness/state")=="37"}
                println("PASS local state event wakes MQTT telemetry; full retained state preserved")
                val probeCount=ha.count(topics.availability); val commandCount=calls.get()
                check(MqttDiagnostics.probe(BrokerConnection(endpoint.get(),USER,PASS.toCharArray()))=="connected")
                check(MqttDiagnostics.probe(BrokerConnection(endpoint.get(),USER,"wrong".toCharArray()))=="authentication_failed")
                Thread.sleep(200)
                check(ha.count(topics.availability)==probeCount && ha.value(topics.availability)=="online")
                check(calls.get()==commandCount && supervisor?.phase=="online")
                println("PASS isolated MQTT login probe: valid/invalid credentials, live receiver unaffected")
                check(reloads.get()==0 && exits.get()==0 && enters.get()==0)
                check(replay.get().any{it.action==MqttAction.MODE && it.value=="Photos" && it.retained})
                check(replay.get().any{it.action==MqttAction.SCREEN && it.value=="ON" && it.retained})
                await("retained mode"){ha.get("mode/state")=="Photos"}
                ha.send(topics.screenSet,"OFF");await("off with mode"){ha.get("screen/state")=="OFF"}
                ha.send(topics.modeSet,"Panel");await("mode with off"){ha.get("mode/state")=="Panel" && ha.get("screen/state")=="OFF"}
                ha.send(topics.screenSet,"ON");await("screen on stays panel"){ha.get("screen/state")=="ON" && ha.get("mode/state")=="Panel"}
                println("PASS retained replay barrier and mode/screen independence on broker (fixture)")
                val second=MqttTopics("f".repeat(32),"0.4.0","Photo Frame")
                MqttLink(second,BrokerConnection(endpoint.get(),USER,PASS.toCharArray())).use{other->
                    other.connect()
                    check(other.inbox.take().isEmpty())
                    ha.send(second.modeSet,"Photos")
                    var received:List<MqttCommand> = emptyList()
                    await("second isolated mode"){received=other.inbox.take();received.isNotEmpty()}
                    check(received.single().value=="Photos" && mode.get()=="Panel")
                }
                println("PASS second tablet topic isolation (two real clients)")

                // Model a deferred launch, later independent UsageEvents confirmation, then Home.
                deferMode.set(true);ha.send(topics.modeSet,"Photos")
                await("locked mode deferred"){ha.get("mode/state")=="unknown" && ha.get("mode/desired")=="Photos" && ha.get("error/state")=="mode:keyguard_locked"}
                mode.set("Photos");modeFailure.set("none");supervisor!!.stateChanged()
                await("actual photos clears error"){ha.get("mode/state")=="Photos" && ha.get("error/state")=="none" && supervisor!!.lastError=="none"}
                mode.set("unknown");supervisor!!.stateChanged()
                await("home clears actual without reviving error"){ha.get("mode/state")=="unknown" && ha.get("error/state")=="none"}
                deferMode.set(false);ha.send(topics.modeSet,"Panel")
                await("restore fixture panel"){ha.get("mode/state")=="Panel"}
                println("PASS deferred mode error cleared permanently after later actual confirmation")
                println("PASS real broker: discovery, retained screen and brightness, retained reload ignored")
                ha.send(topics.reloadSet,"PRESS",false,0);await("reload"){reloads.get()==1}
                ha.send(topics.screenSet,"OFF");await("off"){ha.get("screen/state")=="OFF"}
                fail.set(true);ha.send(topics.screenSet,"ON")
                await("actual failure"){ha.get("screen/state")=="OFF" && ha.get("screen/desired")=="ON" && ha.get("error/state")=="screen:wake_failed"}
                fail.set(false);ha.send(topics.screenSet,"ON");await("recover"){ha.get("screen/state")=="ON" && ha.get("error/state")=="none"}
                println("PASS command failure publishes actual and error; nonretained reload works")
                ha.send(topics.exitSet,"PRESS",false,0)
                await("exit remains online"){ha.get("kiosk/paused")=="ON" && ha.value(topics.availability)=="online" && exits.get()==1}
                ha.send(topics.screenSet,"OFF")
                await("paused blocks screen"){ha.get("error/state")=="screen:kiosk_paused" && ha.get("screen/state")=="ON"}
                val resumeResolves=resolves.get()
                supervisor!!.reconfigure()
                await("paused reconnect"){resolves.get()>resumeResolves && supervisor!!.phase=="online" && ha.value(topics.availability)=="online"}
                check(exits.get()==1 && paused.get())
                ha.send(topics.enterSet,"PRESS",false,0);await("remote enter"){ha.get("kiosk/paused")=="OFF" && enters.get()==1};ha.send(topics.screenSet,"ON")
                await("resume"){ha.get("kiosk/paused")=="OFF" && ha.get("error/state")=="none"}
                println("PASS remote exit/enter and paused telemetry across reconnect (mock device, real broker); retained buttons not replayed")
                ha.send(topics.adaptiveSet,"ON");await("adaptive on"){ha.get("brightness/auto/state")=="ON"}
                ha.send(topics.brightSet,"50");await("manual blocked"){ha.get("error/state")=="brightness:adaptive_brightness_enabled"}
                ha.send(topics.adaptiveSet,"OFF");await("adaptive off"){ha.get("brightness/auto/state")=="OFF"}
                ha.send(topics.brightSet,"50");await("manual restored"){ha.get("brightness/state")=="50" && ha.get("error/state")=="none"}
                println("PASS adaptive switch actual state and manual brightness guard (mock device, real broker)")
                val discovery=topics.discoveries().first().topic;val count=ha.count(discovery)
                ha.send(topics.birth,"online",false)
                await("birth discovery"){ha.count(discovery)>count}
                check(ha.count(versionTopic)>initialVersionCount)
                println("PASS HA birth republishes discovery and states")
                // Kill an actual linked child without sending DISCONNECT.
                val childTopics=MqttTopics("d".repeat(32),"0.3.0")
                val child=ProcessBuilder("java","-cp",System.getProperty("java.class.path"),"com.officepanel.kiosk.MqttBrokerTestsKt","child",endpoint.get())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
                try{
                    await("child online"){ha.value(childTopics.availability)=="online"}
                    child.destroyForcibly();child.waitFor()
                    await("LWT"){ha.value(childTopics.availability)=="offline"}
                    println("PASS real Last Will after abrupt process death")
                }finally{if(child.isAlive)child.destroyForcibly()}
                supervisor!!.close();await("graceful offline"){ha.value(topics.availability)=="offline" && supervisor!!.phase=="disabled"}
                ha.send(topics.screenSet,"OFF");ha.send(topics.brightSet,"63")
                supervisor=worker().also{it.start()}
                await("offline retained replay"){ha.get("screen/state")=="OFF" && ha.get("brightness/state")=="63" && ha.value(topics.availability)=="online"}
                println("PASS graceful offline and reconnect retained updates")
            }
            // No TCP FIN or RST reaches the tablet; the MQTT keepalive must detect silence.
            StallProxy(port).use{proxy->
                val probeTopics=MqttTopics("e".repeat(32),"1.0.0")
                MqttLink(probeTopics,BrokerConnection(proxy.uri,USER,PASS.toCharArray())).use{link->
                    link.connect()
                    proxy.stalled.set(true)
                    val start=System.nanoTime()
                    await("silent TCP keepalive failure",30_000){!link.connected}
                    println("PASS half-open TCP link detected by 10s keepalive; host elapsed_ms=${(System.nanoTime()-start)/1_000_000}")
                }
            }
            // Real broker restart and endpoint relocation. Resolver callback returns a new address,
            // analogous to reconnect after HA IP change; Android NSD itself is not exercised here.
            val before=resolves.get();broker.stop()
            endpoint.set("tcp://127.0.0.2:$port")
            broker.start("127.0.0.2")
            Observer(endpoint.get()).use{ha->
                await("broker relocation",30_000){resolves.get()>before && supervisor!!.phase=="online" && ha.get("brightness/state")=="63"}
                ha.send(topics.screenSet,"ON");await("new endpoint ON"){ha.get("screen/state")=="ON"}
                println("PASS broker restart + changed loopback IP, retained state and command recovery")
            }
            supervisor!!.close();await("stop"){supervisor!!.phase=="disabled"}
        }
    }finally{supervisor?.close();dir.deleteRecursively()}
    println("17 MQTT test groups passed (host-only, including live Mosquitto, no Android/HA)")
}
