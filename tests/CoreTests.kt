package com.officepanel.kiosk
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.time.LocalDateTime
import java.net.ServerSocket
import java.net.BindException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private var count=0
private fun checkCase(name:String, block:()->Unit){block();count++;println("PASS $name")}
fun main(){
    checkCase("dashboard care: only idle foreground Panel, not settings, sleep or Photos"){
        for(panel in listOf(false,true)) for(fg in listOf(false,true)) for(on in listOf(false,true))
          for(ready in listOf(false,true)) for(settings in listOf(false,true)) for(active in listOf(false,true))
            for(idle in listOf(29_999L,30_000L)){
              check(DashboardCare.allowed(panel,fg,on,ready,settings,active,idle)==(panel && fg && on && ready && !settings && active && idle>=30_000))
            }
        check((0..6).map{DashboardCare.shift(it)}.toSet().size==7)
        check(DashboardCare.shift(7)==(0 to 0))
    }
    checkCase("dashboard care: reconnect only after two explicit disconnects; cooldown and unknown reset"){
        val c=DashboardCare()
        check(!c.observe(60_000,true));check(!c.observe(120_000,null))
        check(!c.observe(180_000,true));check(c.observe(240_000,true))
        check(!c.observe(300_000,true));check(!c.observe(360_000,true));check(!c.observe(539_999,true))
        check(c.observe(540_000,true));c.reset();check(!c.observe(900_000,true))
        check(!c.observe(960_000,false));check(!c.observe(1_020_000,true))
    }

    checkCase("manual launcher startup only; HA/boot/home alias/notification bypass offer"){
        val main="android.intent.action.MAIN"
        check(manualKioskEntry(main,true,false))
        check(!manualKioskEntry(main,false,true))
        check(!manualKioskEntry(main,true,true))
        check(!manualKioskEntry(main,false,false))
        check(!manualKioskEntry(null,false,false))
        check(!manualKioskEntry("com.officepanel.kiosk.OPEN_SETTINGS",false,false))
    }
    checkCase("wake restore waits for unlock and maintenance, retries bounded, cancels on pause"){
        val r=WakeRestore()
        r.request()
        check(!r.ready(0,true,false,true,false,false))
        check(!r.ready(0,true,true,false,false,false))
        check(!r.ready(0,true,true,true,true,false))
        check(!r.ready(0,false,true,true,false,false))
        check(!r.ready(0,true,true,true,false,true))
        check(r.ready(0,true,true,true,false,false))
        r.tried(0);check(!r.ready(3999,true,true,true,false,false))
        r.tried(4000);r.tried(8000);check(!r.pending)
        r.request();check(r.pending);r.cancel();check(!r.pending)
    }
    checkCase("startup recovery five seconds with no interaction"){
        val e=StartupRecovery()
        check(!e.arm(true,false));check(!e.arm(false,true))
        check(e.arm(true,true));check(e.blocksControl);check(!e.arm(true,true))
        check(e.begin(1000));check(e.remaining(1000)==5L)
        check(!e.expired(5999));check(e.remaining(5999)==1L)
        check(e.expired(6000));check(!e.choose(6000));e.clear();check(!e.blocksControl)
    }
    checkCase("click before expiry suspends countdown through PIN; cancellation clears guard"){
        val e=StartupRecovery()
        check(e.arm(true,true));check(e.begin(0));check(e.choose(4999))
        check(e.stage==StartupRecovery.Stage.PIN);check(e.blocksControl)
        check(!e.expired(99_999));check(!e.choose(4999))
        e.clear();check(e.stage==StartupRecovery.Stage.IDLE)
        check(e.arm(true,true));check(e.begin(100_000));e.clear();check(!e.expired(Long.MAX_VALUE))
    }
    checkCase("persisted local pause gates control without changing enabled flag"){
        check(kioskControlEnabled(true,false))
        check(!kioskControlEnabled(true,true))
        check(!kioskControlEnabled(false,false))
        check(!kioskControlEnabled(false,true))
    }
    val token=Secrets.random()
    val calls=AtomicInteger()
    val a=object:ApiActions{
        override fun status()=ApiReply(200,"{}")
        override fun screen(on:Boolean):ApiReply {calls.incrementAndGet();return ApiReply(200,"{}")}
        override fun reload()=ApiReply(202,"{}")
        override fun brightness(level:Int)=ApiReply(200,"""{"brightness":$level}""")
    }
    val router=ApiRouter({token},a)
    val auth=mapOf("authorization" to "Bearer $token")
    val json=auth+("content-type" to "application/json")
    val status="/api/v1/status";val on="/api/v1/screen/on";val brightness="/api/v1/brightness"
    fun req(method:String,path:String,headers:Map<String,String> = auth,body:String="")=router.route(ApiRequest(method,path,headers,body)).code
    checkCase("generated token strength and PIN hash"){ check(token.length==43); check(token!=Secrets.random()); val salt=Secrets.random(16); check(Secrets.pinHash("1234",salt)==Secrets.pinHash("1234",salt)); check(Secrets.pinHash("1234",salt)!=Secrets.pinHash("1235",salt)) }
    checkCase("no/malformed/wrong token rejected without action"){check(req("POST",on,emptyMap())==401);check(req("POST",on,mapOf("authorization" to "Bearer wrong"))==401);check(req("POST",on,mapOf("authorization" to token))==401);check(calls.get()==0)}
    checkCase("all routes and methods"){check(req("GET",status)==200);check(req("POST",on)==200);check(req("POST","/api/v1/screen/off")==200);check(req("POST","/api/v1/reload")==202);check(req("GET",on)==405);check(req("POST",status)==405);check(req("GET","/not-found")==404)}
    checkCase("brightness limits / malformed exact schema"){for(x in listOf(0,1,50,100))check(req("POST",brightness,json,"""{"level":$x}""")==200);for(x in listOf("-1","101","1.0","true","null","01","\"50\""))check(req("POST",brightness,json,"""{"level":$x}""")==400);for(b in listOf("","{}","{","{\"level\":5,\"extra\":1}","{\"level\":1,\"level\":2}"))check(req("POST",brightness,json,b)==400);check(req("POST",brightness,auth,"{\"level\":1}")==415);check(req("POST",on,auth,"{}")==400)}
    checkCase("strict HTTP framing"){fun parse(s:String)=HttpCodec.read(ByteArrayInputStream(s.toByteArray()))
        check(parse("GET $status HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer $token\r\n\r\n").headers["authorization"]=="Bearer $token"); for(s in listOf("Authorization: a\r\nAuthorization: b","Content-Length: -1","Transfer-Encoding: chunked","Content-Length: 2000","Expect: 100-continue"))check(runCatching { parse("POST $on HTTP/1.1\r\nHost: localhost\r\n$s\r\n\r\n") }.exceptionOrNull() is HttpProblem)}
    checkCase("origin allowlist"){val o=Origin.parse("http://example.local:8123/dashboard")!!;check(o.allows("http://example.local:8123/auth"));for(u in listOf("https://example.local:8123/","http://example.local.evil:8123/","http://example.local:80/","file:///x","http://example.local:8123"+"@evil/","javascript:alert(1)"))check(!o.allows(u))}
    checkCase("screen policy charging wake 15 seconds"){val p=ScreenPolicy(false);p.observed(true,1000,false);check(!p.shouldSleep(15999,true));check(p.shouldSleep(16000,true));p.observed(false,17000);check(p.deadline==null)}
    checkCase("screen policy manual wake and touch 2 minutes"){val p=ScreenPolicy(false);p.observed(true,0,true);check(!p.shouldSleep(119999,true));p.touch(90000,true);check(!p.shouldSleep(209999,true));check(p.shouldSleep(210000,true));p.command(true);check(!p.shouldSleep(Long.MAX_VALUE,true))}
    checkCase("screen policy 50 simulated cycles"){val p=ScreenPolicy(true);repeat(50){p.command(false);p.observed(false,it.toLong());check(!p.desiredOn);p.command(true);p.observed(true,it.toLong());check(p.desiredOn && p.deadline==null)}}
    checkCase("public addresses rejected"){check(!Lan.allowed(InetAddress.getByName("8.8.8.8")));check(!Lan.allowed(InetAddress.getByName("2001:4860:4860::8888")));check(Lan.allowed(InetAddress.getLoopbackAddress()))}
    checkCase("duplicate wake broadcasts do not extend grace"){
        val p=ScreenPolicy(false);p.observed(true,1000,true);p.observed(true,2000,true)
        check(p.deadline==121000L);p.touch(5000,true);p.observed(true,6000,false);check(p.deadline==125000L)
    }
    checkCase("charger race and real touch precedence"){
        val first=ScreenPolicy(false);first.powerConnected(1000);first.observed(true,1500,true);check(first.deadline==16500L)
        val second=ScreenPolicy(false);second.observed(true,1000,true);second.powerConnected(2000);check(second.deadline==16000L)
        val touched=ScreenPolicy(false);touched.observed(true,1000,true);touched.touch(1500,true);touched.powerConnected(2000);check(touched.deadline==121500L)
    }
    checkCase("failed physical off retries with bounded backoff"){
        val p=ScreenPolicy(false);p.observed(true,0,false);check(p.shouldSleep(15000,true))
        p.sleepAttempted(15000);check(!p.shouldSleep(16000,true));check(p.shouldSleep(25000,true))
        p.sleepAttempted(25000);check(p.deadline==45000L);p.sleepAttempted(45000);check(p.deadline==85000L)
        p.sleepAttempted(85000);check(p.deadline==145000L);p.sleepAttempted(145000);check(p.deadline==205000L)
        p.touch(150000,true);check(p.deadline==270000L);p.command(true);check(!p.shouldSleep(Long.MAX_VALUE,true))
    }
    checkCase("maintenance lease expires, extends, and closes"){
        val lease=MaintenanceLease(300000);check(!lease.active(0));lease.begin(1000);check(lease.remaining(1000)==300L)
        lease.touch(299000);check(lease.active(301000));check(!lease.active(599000));lease.touch(600000);check(!lease.active(600000))
        lease.begin(700000);lease.end();check(!lease.active(700001))
    }
    checkCase("daily refresh schedule tolerates invalid config and once-per-day"){
        val now=LocalDateTime.parse("2026-12-26T04:29:59");check(!DailyRefresh.due(now,"04:30",""))
        check(DailyRefresh.due(now.plusSeconds(1),"04:30",""));check(!DailyRefresh.due(now.plusHours(1),"04:30","2026-12-26"))
        check(DailyRefresh.due(now.plusDays(1).plusHours(1),"04:30","2026-12-26"));check(!DailyRefresh.due(now,"invalid",""));check(!DailyRefresh.due(now.plusHours(1),"04:30","2026-12-27"))
    }
    checkCase("screen command and local test mutually exclude across threads"){
        val gate=ControlGate()
        check(gate.beginCommand(false)==null);check(gate.beginCommand(false)=="screen_command_busy");check(!gate.beginTest())
        gate.endCommand();check(gate.beginTest());check(gate.beginCommand(false)=="screen_test_active")
        check(gate.beginCommand(true)==null);check(gate.beginCommand(true)=="screen_command_busy")
        gate.endCommand();gate.endTest();check(gate.beginCommand(true)=="screen_test_inactive")
        check(gate.beginCommand(false)==null);gate.endCommand()
        val pool=Executors.newFixedThreadPool(4)
        val active=AtomicInteger();val max=AtomicInteger()
        try{
            val jobs=(1..100).map{pool.submit{
                if(gate.beginCommand(false)==null){val n=active.incrementAndGet();max.accumulateAndGet(n,::maxOf);Thread.sleep(1);active.decrementAndGet();gate.endCommand()}
            }}
            jobs.forEach{it.get(10,TimeUnit.SECONDS)};check(max.get()==1)
        }finally{pool.shutdownNow()}
    }
    checkCase("dashboard stale finish rejected after error; retry bounded"){
        val r=DashboardRecovery();val first=r.begin();check(!r.canFinish("http://example.local/"))
        r.started("http://example.local/");check(r.canFinish("http://example.local/"));check(r.fail()==2000L)
        check(!r.current(first) && !r.canFinish("http://example.local/"));check(r.fail()==null)
        for(delay in listOf(4000L,8000L,16000L,32000L,60000L,60000L)){r.begin();check(r.fail()==delay)}
        r.begin();r.started("http://example.local/login");check(!r.canFinish("http://example.local/"));r.ready("http://example.local/login",Origin.parse("http://example.local/")!!);r.begin();check(r.fail()==2000L)
    }
    checkCase("HA authorization route only on configured top-level origin"){
        val o=Origin.parse("http://example.local:8123/dashboard?kiosk")!!
        val login="http://example.local:8123/auth/authorize"
        for(u in listOf(login,login+"/",login+"?client_id=example&state=dummy",login+"#example"))check(HaLoginRoute.matches(u,o))
        for(u in listOf("https://example.local:8123/auth/authorize","http://other.local:8123/auth/authorize",
            "http://example.local:8124/auth/authorize","http://example.local:8123/auth/login_flow",
            login+"-fake",login+"/other","http://example.local:8123/dashboard?next=/auth/authorize",
            "http://example.local:8123/dashboard#/auth/authorize"))check(!HaLoginRoute.matches(u,o))
    }
    checkCase("dashboard login_required, history, navigation and retry lifecycle"){
        val o=Origin.parse("http://example.local:8123/")!!
        val login="http://example.local:8123/auth/authorize?client_id=example"
        val home="http://example.local:8123/dashboard?kiosk"
        val r=DashboardRecovery()
        r.begin();r.started(login);r.historyUpdated(login,o);check(r.phase==DashboardPhase.LOADING)
        check(r.canFinish(login));r.ready(login,o);check(r.phase.wire=="login_required")
        r.historyUpdated("http://other.local:8123/dashboard",o);check(r.phase==DashboardPhase.LOGIN_REQUIRED)
        r.started(home);check(r.phase==DashboardPhase.LOADING && !r.canFinish(login));r.ready(home,o)
        check(r.phase==DashboardPhase.READY);r.historyUpdated(login,o);check(r.phase==DashboardPhase.LOGIN_REQUIRED)
        r.historyUpdated(home,o);check(r.phase==DashboardPhase.READY)
        r.fail();r.historyUpdated(login,o);check(r.phase==DashboardPhase.RETRY)
    }
    checkCase("boot grace and public timer values"){
        val off=ScreenPolicy(false);off.observed(true,1000)
        check(off.graceSeconds(1000)==15L && off.graceSeconds(1001)==15L)
        check(off.graceSeconds(15999)==1L && off.graceSeconds(16000)==0L)
        off.sleepAttempted(16000);check(off.graceSeconds(16000)==10L)
        off.observed(false,17000);check(off.graceSeconds(17000)==0L)
        val on=ScreenPolicy(true);on.observed(false,1000);check(on.graceSeconds(1000)==0L && !on.shouldSleep(100000,true))
    }
    checkCase("photo-only settings and mode fallback without a dashboard"){
        val draft=SettingsDraft("",2324,"04:30",70,false,photoPackage="example.photos")
        check(SettingsValidation.valid(draft))
        check(!SettingsValidation.valid(draft.copy(photoPackage="")))
        check(!SettingsValidation.valid(draft.copy(url="broken")))
        check(SettingsValidation.modeError(DisplayMode.PANEL,"",draft.photoPackage)=="dashboard_not_configured")
        check(SettingsValidation.modeError(DisplayMode.PHOTOS,"",draft.photoPackage)==null)
        check(SettingsValidation.preferredMode(DisplayMode.PANEL,"",draft.photoPackage)==DisplayMode.PHOTOS)
        check(SettingsValidation.preferredMode(DisplayMode.PHOTOS,"http://ha.local:8123","")==DisplayMode.PANEL)
        check(SettingsValidation.preferredMode(DisplayMode.PANEL,"http://ha.local:8123",draft.photoPackage)==DisplayMode.PANEL)
        check(SettingsValidation.preferredMode(DisplayMode.PHOTOS,"http://ha.local:8123",draft.photoPackage)==DisplayMode.PHOTOS)
    }
    checkCase("validated settings draft and origin corner cases"){
        val valid=SettingsDraft("http://example.local:8123/dashboard?kiosk",2324,"04:30",70,true)
        check(SettingsValidation.valid(valid));check(!SettingsValidation.valid(valid.copy(port=1)));check(!SettingsValidation.valid(valid.copy(refresh="24:00")))
        check(!SettingsValidation.valid(valid.copy(brightness=101)));check(!SettingsValidation.valid(valid.copy(url="http://example.local:")))
        for(x in listOf("","abc","123","1234567890123","12 34"))check(!SettingsValidation.pinOk(x))
        check(SettingsValidation.pinOk("0123"));check(Origin.parse("http://[::1]:8123/")!=null)
    }
    checkCase("strict host, controls and UTF-8; JSON whitespace"){
        fun parse(s:ByteArray)=HttpCodec.read(ByteArrayInputStream(s))
        for(raw in listOf("GET $status HTTP/1.1\r\n\r\n","GET $status HTTP/1.1\r\nHost: x\r\nAuthorization: \u0001Bearer x\r\n\r\n","GET $status HTTP/1.1\r\nHost: x\r\nX: a\u007f\r\n\r\n")){
            check(runCatching{parse(raw.toByteArray())}.exceptionOrNull() is HttpProblem)
        }
        val bad="POST $brightness HTTP/1.1\r\nHost: x\r\nContent-Length: 1\r\n\r\n".toByteArray()+byteArrayOf(0xff.toByte())
        check((runCatching{parse(bad)}.exceptionOrNull() as HttpProblem).reason=="invalid_utf8")
        check(req("POST",brightness,json,"\u000c{\"level\":1}") == 400)
        check(req("POST",brightness,json," \t{\"level\":1}\r\n") == 200)
    }
    checkCase("token rotation immediately rejects old token"){
        var current=token;val rotated=ApiRouter({current},a)
        check(rotated.route(ApiRequest("GET",status,auth,"")).code==200)
        current=Secrets.random()
        check(rotated.route(ApiRequest("GET",status,auth,"")).code==401)
        check(rotated.route(ApiRequest("GET",status,mapOf("authorization" to "Bearer $current"),"")).code==200)
    }
    fun exchange(port:Int,raw:String):String=Socket("127.0.0.1",port).use{s->
        s.soTimeout=3000;s.getOutputStream().write(raw.toByteArray());s.getInputStream().bufferedReader().readText()
    }
    val good="GET $status HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer $token\r\n\r\n"
    checkCase("live loopback socket API"){
        LocalServer(0,router,{}).use{server->
            check(server.healthy)
            check(exchange(server.boundPort,good).startsWith("HTTP/1.1 200"))
            check(exchange(server.boundPort,"POST $on HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n").startsWith("HTTP/1.1 401"))
            check(exchange(server.boundPort,"GET $status HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 400"))
            check(exchange(server.boundPort,good).startsWith("HTTP/1.1 200"))
        }
    }
    checkCase("transactional TCP bind, listener replacement and failed bind cleanup"){
        LocalServer(0,router,{}).use{old->
            val oldPort=old.boundPort
            repeat(10){check(runCatching{LocalServer(oldPort,router,{})}.isFailure)}
            check(exchange(oldPort,good).startsWith("HTTP/1.1 200"))
            LocalServer(0,router,{},autostart=false).use{candidate->
                check(!candidate.healthy);candidate.start();check(candidate.healthy)
                check(exchange(candidate.boundPort,good).startsWith("HTTP/1.1 200"))
                old.close();check(!old.healthy)
                check(exchange(candidate.boundPort,good).startsWith("HTTP/1.1 200"))
            }
        }
    }
    checkCase("concurrent TCP requests complete, close releases listener"){
        val srv=LocalServer(0,router,{})
        val port=srv.boundPort
        val workers=Executors.newFixedThreadPool(3)
        try{
            val jobs=(1..30).map{workers.submit<Boolean>{exchange(port,good).startsWith("HTTP/1.1 200")}}
            check(jobs.all{it.get(10,TimeUnit.SECONDS)})
        }finally{workers.shutdownNow();srv.close()}
        check(!srv.healthy);check(srv.awaitStopped(2000))
        // The OS/proxy can release a port asynchronously after the last accepted socket closes.
        // Mirror production bounded bind retry; never accept a permanently leaked listener.
        var restarted:LocalServer?=null
        repeat(20){
            if(restarted==null){
                try{restarted=LocalServer(port,router,{})}
                catch(_:BindException){Thread.sleep(100)}
            }
        }
        checkNotNull(restarted).use{check(exchange(port,good).startsWith("HTTP/1.1 200"))}
    }
    checkCase("bounded socket overload returns busy and listener recovers"){
        LocalServer(0,router,{}).use{srv->
            val held=mutableListOf<Socket>()
            try{
                repeat(11){held.add(Socket("127.0.0.1",srv.boundPort));Thread.sleep(30)}
                Socket("127.0.0.1",srv.boundPort).use{s->
                    s.soTimeout=3000;s.getOutputStream().write(good.toByteArray())
                    check(s.getInputStream().bufferedReader().readText().startsWith("HTTP/1.1 503"))
                }
            }finally{held.forEach{runCatching{it.close()}}}
            var ok=false
            repeat(20){if(!ok){Thread.sleep(100);ok=runCatching{exchange(srv.boundPort,good).startsWith("HTTP/1.1 200")}.getOrDefault(false)}}
            check(ok && srv.healthy)
        }
    }
    checkCase("MQTT settings validation and optional HTTP diagnostics"){
        check(MqttSettings().valid() && !MqttSettings().enabled)
        check(MqttSettings(true,"ha.example.local",1883).valid())
        check(MqttSettings(true,"192.168.1.7",8883,true).valid())
        check(MqttSettings(true,"2001:db8::1",1883).valid())
        for(host in listOf("http://evil","host:1883","user@host","a..b","host/","host?","host#","bad host"))
            check(!MqttSettings(true,host).valid())
        check(!MqttSettings(true,"",1883,true).valid())
        check(!MqttSettings(true,"",0).valid())
        val diagnostic=ApiRouter({token},a,readOnly=true)
        val before=calls.get()
        check(diagnostic.route(ApiRequest("GET",status,auth,"")).code==200)
        check(diagnostic.route(ApiRequest("POST",on,auth,"")).code==405)
        check(calls.get()==before)
    }
    checkCase("MQTT discoveries one stable device, retained desired vs actual, nonretained reload"){
        val t=MqttTopics("a".repeat(32),"0.3.0")
        check(receiverEnabled(true,true,true) && !receiverEnabled(true,true,false) && !receiverEnabled(false,false,true))
        check(t.command(t.exitSet,"PRESS",false)?.action==MqttAction.EXIT)
        check(t.command(t.exitSet,"PRESS",true)==null)
        val exitInbox=MqttInbox(t)
        exitInbox.receive(t.exitSet,"PRESS".toByteArray(),true);check(exitInbox.take().isEmpty())
        exitInbox.receive(t.exitSet,"PRESS".toByteArray(),false)
        val exit=exitInbox.take().single();exitInbox.retry(exit);check(exitInbox.take().isEmpty())
        check(reconcileTargets(listOf(exit),true,false,DisplayMode.PANEL,70).first()==exit)
        val d=t.discoveries();check(d.size==16 && d.all{it.retain && it.qos==1 && it.payload.contains("office_panel_"+t.id)})
        val sw=d.first{it.topic.contains("/switch/")};check(sw.payload.contains(""""optimistic":false""") && sw.payload.contains(""""retain":true""") && sw.payload.contains(t.screenSet))
        val reload=d.first{it.topic.contains("/button/")};check(reload.payload.contains(""""retain":false""") && reload.payload.contains(""""qos":0"""))
        val state=t.state(mapOf("screen_on" to "true","desired_on" to "false","display_state" to "on","brightness" to "42"),"lock_failed").associate{it.topic to it.payload}
        check(state[t.root+"/screen/state"]=="ON" && state[t.root+"/screen/desired"]=="OFF" && state[t.root+"/error/state"]=="lock_failed")
        check(t.state(mapOf("screen_on" to "false","display_state" to "doze"),"none").first{it.topic.endsWith("/screen/state")}.payload=="None")
    }
    checkCase("MQTT command exact schema, bounded mailbox, retained reload rejected"){
        val t=MqttTopics("b".repeat(32),"0.3.0");val i=MqttInbox(t)
        check(t.command(t.screenSet,"on",false)==null)
        check(t.command(t.brightSet,"40.0",true)?.value=="40")
        for(x in listOf("NaN","101","-1","1.5","01"," 5","1e2"))check(t.command(t.brightSet,x,false)==null)
        i.receive(t.reloadSet,"PRESS".toByteArray(),true);check(i.take().isEmpty())
        repeat(1000){i.receive(t.brightSet,(it%101).toString().toByteArray(),true)}
        i.receive(t.screenSet,"ON".toByteArray(),true);i.receive(t.screenSet,"OFF".toByteArray(),false)
        val commands=i.take();check(commands.size==2 && commands.last().value=="OFF")
        i.receive(t.screenSet,"ON".toByteArray(),false);i.retry(commands.last());check(i.take().single().value=="ON")
        i.receive(t.birth,"online".toByteArray(),false);check(i.birth() && !i.birth())
        i.receive(t.brightSet,ByteArray(1000),false);check(i.invalid() && !i.invalid())
    }
    checkCase("stable Android-scoped identity and two isolated topic roots"){
        val a=DeviceIdentity.fromAndroidId("fixture-a");val b=DeviceIdentity.fromAndroidId("fixture-b")
        check(DeviceIdentity.valid(a) && a==DeviceIdentity.fromAndroidId("fixture-a") && a!=b)
        val office=MqttTopics(a,"0.4.0","Office Panel");val frame=MqttTopics(b,"0.4.0","Photo Frame")
        check(office.root!=frame.root && office.discoveries().none{p->frame.discoveries().any{it.topic==p.topic}})
        check(office.discoveries().all{it.payload.contains("Office Panel")} && frame.discoveries().all{it.payload.contains("Photo Frame")})
    }
    checkCase("charger sync blocks stale OFF, expires in 60s, rejects stale generation"){
        val p=PowerSync(0);check(p.blocked)
        check(p.synchronized(0,false) && !p.blocked)
        p.charger(1000);check(p.blocked && p.requireFresh)
        check(!p.synchronized(0,true) && p.blocked)
        p.tick(60999);check(p.error=="none")
        p.tick(61000);check(p.error=="mqtt_sync_timeout" && p.blocked)
        check(p.synchronized(p.generation,false) && p.blocked)
        check(p.synchronized(p.generation,true) && !p.blocked && p.error=="mqtt_sync_timeout")
        p.freshScreen(true);check(p.error=="none")
        p.charger(100000);check(p.synchronized(p.generation,false) && p.error=="retained_screen_missing" && p.blocked)
    }
    checkCase("mode and screen targets independent; reconciliation never replays stale OFF"){
        val off=MqttCommand(MqttAction.SCREEN,"OFF",true)
        val photos=MqttCommand(MqttAction.MODE,"Photos",true)
        val on=MqttCommand(MqttAction.SCREEN,"ON",true)
        val skipped=reconcileTargets(listOf(photos),false,false,DisplayMode.PANEL,70)
        check(skipped.none{it.action==MqttAction.SCREEN} && skipped.first()==photos)
        check(reconcileTargets(listOf(photos,off),true,true,DisplayMode.PANEL,70).first()==off)
        check(reconcileTargets(listOf(on,photos),true,false,DisplayMode.PANEL,70).last()==on)
        check(reconcileTargets(emptyList(),true,false,DisplayMode.PHOTOS,42).map{it.value}==listOf("OFF","Photos","42"))
        check(!allowAutomaticOff(DisplayMode.PHOTOS,"Photos",false))
        check(!allowAutomaticOff(DisplayMode.PANEL,"Photos",false))
        check(!allowAutomaticOff(DisplayMode.PANEL,"unknown",false))
        check(!allowAutomaticOff(DisplayMode.PANEL,"Panel",true))
        check(allowAutomaticOff(DisplayMode.PANEL,"Panel",false))
    }
    checkCase("MQTT mode grammar and unknown state separate from desired"){
        val t=MqttTopics("e".repeat(32),"0.4.0")
        check(t.command(t.modeSet,"Photos",true)?.action==MqttAction.MODE)
        check(t.command(t.modeSet,"Panel",false)?.value=="Panel")
        check(t.command(t.modeSet,"com.other.app",false)==null)
        val s=t.state(mapOf("actual_mode" to "unknown","desired_mode" to "Photos","mode_reason" to "screen_off"),"none").associate{it.topic to it.payload}
        check(s[t.root+"/mode/state"]=="unknown" && s[t.root+"/mode/select_state"]=="None" && s[t.root+"/mode/desired"]=="Photos" && s[t.root+"/mode/reason"]=="screen_off")
    }
    checkCase("display hold requires active confirmed ON; releases on OFF, pause, maintenance, test, app switch"){
        for (active in listOf(false,true)) for(desired in listOf(false,true)) for(actual in listOf(false,true))
            for(maintenance in listOf(false,true)) for(test in listOf(false,true)) for(mode in listOf(false,true))
                check(shouldHoldDisplay(active,desired,actual,maintenance,test,mode)==
                    (active && desired && actual && !maintenance && !test && mode))
    }
    checkCase("legacy wake fallback only for ON within bounded confirmation window"){
        for(api in listOf(28,30,32,33,36)) for(on in listOf(false,true))
            for(elapsed in listOf(0L,1199,1200,3000,4999,5000,6000))
                check(shouldTryWakeFallback(api,on,1000,1000+elapsed)==(api<=32 && on && elapsed in 1200 until 5000))
    }
    checkCase("HA adaptive brightness discovery, actual vs desired, retained validation and manual target ordering"){
        val t=MqttTopics("a".repeat(32),"0.8.0")
        check(t.command(t.adaptiveSet,"ON",true)?.action==MqttAction.ADAPTIVE)
        check(t.command(t.adaptiveSet,"OFF",false)?.value=="OFF")
        check(t.command(t.adaptiveSet,"true",true)==null)
        val state=t.state(mapOf("auto_brightness" to "true","auto_brightness_actual" to "false"),"none").associate{it.topic to it.payload}
        check(state[t.root+"/brightness/auto/state"]=="OFF" && state[t.root+"/brightness/auto/desired"]=="ON")
        val br=MqttCommand(MqttAction.BRIGHTNESS,"40",true)
        val auto=MqttCommand(MqttAction.ADAPTIVE,"ON",true)
        val manual=auto.copy(value="OFF")
        check(reconcileTargets(listOf(br,auto),true,true,DisplayMode.PANEL,70,false).none{it.action==MqttAction.BRIGHTNESS})
        val restored=reconcileTargets(listOf(br,manual),true,true,DisplayMode.PANEL,70,true)
        check(restored.indexOf(manual)<restored.indexOf(br))
        check(prioritizeCommands(listOf(br,manual))==listOf(manual,br))
    }
    checkCase("Enter kiosk is nonretained and never retried; Exit wins simultaneous commands"){
        val t=MqttTopics("b".repeat(32),"0.8.0");val inbox=MqttInbox(t)
        check(t.command(t.enterSet,"PRESS",true)==null)
        inbox.receive(t.enterSet,"PRESS".toByteArray(),true);check(inbox.take().isEmpty())
        inbox.receive(t.enterSet,"PRESS".toByteArray(),false)
        val enter=inbox.take().single();check(enter.action==MqttAction.ENTER && allowedWhilePaused(enter.action))
        inbox.retry(enter);check(inbox.take().isEmpty())
        val exit=MqttCommand(MqttAction.EXIT,"PRESS",false)
        check(prioritizeCommands(listOf(enter,exit))==listOf(exit))
        check(!allowedWhilePaused(MqttAction.SCREEN) && !allowedWhilePaused(MqttAction.ADAPTIVE))
    }
    checkCase("boot restore never wakes from paused, unconfigured, HA OFF, already on or unsynced MQTT"){
        for(active in listOf(false,true))for(configured in listOf(false,true))for(on in listOf(false,true))
            for(actual in listOf(false,true))for(mqtt in listOf(false,true))
                check(shouldRestoreAfterBoot(active,configured,on,actual,mqtt)==(active && configured && on && !actual && !mqtt))
    }
    checkCase("boot nonsecure keyguard dismissal is gated by active ON, unlock security, synchronization and idle"){
        for(active in listOf(false,true))for(on in listOf(false,true))for(actual in listOf(false,true))
        for(locked in listOf(false,true))for(secure in listOf(false,true))for(synced in listOf(false,true))for(busy in listOf(false,true))
            check(shouldDismissBootKeyguard(active,on,actual,locked,secure,synced,busy)==(active && on && actual && locked && !secure && synced && !busy))
    }
    checkCase("optional secure lock panel input guard, all 64 policy combinations"){
        for(enabled in listOf(false,true))for(overLock in listOf(false,true))for(secure in listOf(false,true))
            for(locked in listOf(false,true))for(active in listOf(false,true))for(mode in DisplayMode.values()){
                check(blockLockedPanelInput(enabled,overLock,secure,locked,active,mode)==
                    (enabled && overLock && secure && locked && active && mode==DisplayMode.PANEL))
            }
    }
    checkCase("blocked gesture stays blocked across unlock; new unlocked gesture works"){
        val g=LockedGesture()
        check(g.shouldBlock(true,false,true));check(g.shouldBlock(false,false,false));check(g.shouldBlock(false,true,false))
        check(!g.shouldBlock(true,false,false));check(g.shouldBlock(false,false,true));check(g.shouldBlock(false,true,false))
        check(!g.shouldBlock(true,false,false));check(!g.shouldBlock(false,true,false))
    }
    checkCase("lock-screen display only for opted-in active configured own surfaces, never maintenance or managed"){
        for(enabled in listOf(false,true)) for(active in listOf(false,true)) for(configured in listOf(false,true))
        for(managed in listOf(false,true)) for(mode in DisplayMode.entries) for(photo in listOf("",LOCAL_PHOTOS,"org.external.photos"))
        for(maintenance in listOf(false,true)){
            val allowed=allowLockedDisplay(enabled,active,configured,managed,mode,photo,maintenance)
            check(allowed==(enabled && active && configured && !managed && (mode==DisplayMode.PANEL || photo==LOCAL_PHOTOS) && !maintenance))
            check(modeMayLaunch(true,allowed)==allowed)
            check(modeMayLaunch(false,allowed))
        }
    }
    checkCase("locked external Photos launch preserves own Panel gate, maintenance, managed and first unlock"){
        for(active in listOf(false,true))for(configured in listOf(false,true))for(managed in listOf(false,true))
            for(mode in DisplayMode.entries)for(photo in listOf("",LOCAL_PHOTOS,"org.example.photos"))
                for(maintenance in listOf(false,true))for(unlocked in listOf(false,true)){
                    val allowed=externalPhotoLaunchAllowed(active,configured,managed,mode,photo,maintenance,unlocked)
                    check(allowed==(active && configured && !managed && mode==DisplayMode.PHOTOS && photo=="org.example.photos" && !maintenance && unlocked))
                    check(modeMayLaunch(true,false,allowed)==allowed)
                    check(modeMayLaunch(true,true,allowed))
                    check(modeMayLaunch(false,false,allowed))
                }
    }
    checkCase("locked external mode requires observed RESUMED, never requested mode"){
        val photo="org.example.photos"
        val home="org.example.home"
        val f=UsageForeground()
        fun observed()=externalModeObservation(true,photo,true,true,f.resumed)
        check(observed()==ModeObservation("unknown","keyguard_locked"))
        repeat(5){i->
            val t=(i+1)*100L
            f.event(t,photo,true);check(observed()==ModeObservation("Photos"))
            f.event(t+1,home,false);check(observed().mode=="Photos")
            f.event(t+2,photo,false);check(observed()==ModeObservation("unknown","keyguard_locked"))
            f.event(t+3,home,true);check(observed().mode=="unknown")
            f.event(t+4,photo,true);check(observed().mode=="Photos")
            f.event(t+5,home,true);check(observed().mode=="unknown")
            f.event(t+4,photo,true);check(observed().mode=="unknown")
        }
        f.reset();check(observed().mode=="unknown")
        check(externalModeObservation(true,photo,false,true,photo).reason=="usage_access_required")
        check(externalModeObservation(true,photo,true,false,photo).reason=="usage_events_unavailable")
        check(externalModeObservation(true,LOCAL_PHOTOS,true,true,LOCAL_PHOTOS).reason=="keyguard_locked")
        check(externalModeObservation(false,photo,true,true,home).reason=="other_app_or_settings")
    }
    checkCase("confirmed Photos clears only recoverable mode failures; old error stays cleared on Home"){
        val t=MqttTopics("a".repeat(32),"1.0.2")
        val confirmed=mapOf("actual_mode" to "Photos","desired_mode" to "Photos","mode_error" to "none","mode_reason" to "none")
        val notConfirmed=confirmed+("actual_mode" to "unknown")
        for(e in listOf("mode:keyguard_locked","mode:screen_off_deferred","mode:activity_not_confirmed","mode:usage_access_required")){
            check(t.recoveredCommandError(notConfirmed,e)==e)
            val cleared=t.recoveredCommandError(confirmed,e)
            check(cleared=="none")
            check(t.recoveredCommandError(notConfirmed,cleared)=="none")
            check(t.state(confirmed,e).first{it.topic.endsWith("/error/state")}.payload=="none")
        }
        check(t.recoveredCommandError(confirmed,"screen:lock_failed")=="screen:lock_failed")
        check(t.recoveredCommandError(confirmed+("mode_error" to "keyguard_locked"),"mode:keyguard_locked")=="mode:keyguard_locked")
    }
    checkCase("built-in photos require selected content URIs with bounded count"){
        val d=SettingsDraft("",2324,"04:30",70,false,photoPackage=LOCAL_PHOTOS)
        check(!SettingsValidation.valid(d))
        check(SettingsValidation.valid(d.copy(localPhotos=listOf("content://photo/1"))))
        check(!SettingsValidation.valid(d.copy(localPhotos=listOf("file:///secret"))))
        check(!SettingsValidation.valid(d.copy(localPhotos=List(201){"content://photo/$it"})))
        check(SettingsValidation.valid(d.copy(photoPackage="org.external.photos")))
    }
    checkCase("boot recovery first retry after two seconds, bounded ten attempts and cancellation"){
        val r=WakeRestore()
        r.request(true)
        check(r.verifyMs==2000L)
        var now=0L
        val delays=listOf(2000L,3000L,4000L,5000L,8000L,8000L,8000L,8000L,8000L)
        delays.forEach{delay->
            check(r.ready(now,true,true,true,false,false))
            r.tried(now)
            check(!r.ready(now+delay-1,true,true,true,false,false))
            now+=delay
        }
        check(r.attempts==9 && r.ready(now,true,true,true,false,false))
        r.tried(now);check(!r.pending)
        r.request(true);check(!r.ready(now,true,true,false,false,false))
        check(!r.ready(now,true,true,true,true,false));check(!r.ready(now,true,true,true,false,true))
        r.cancel();check(!r.pending)
        r.request();check(r.verifyMs==4000L)
    }
    checkCase("fast boot foreground is independent of MQTT but gated by saved ON, screen and lock"){
        for(active in listOf(false,true))for(configured in listOf(false,true))for(on in listOf(false,true))
        for(interactive in listOf(false,true))for(mayShow in listOf(false,true))for(maintenance in listOf(false,true))for(busy in listOf(false,true))
            check(bootMayShow(active,configured,on,interactive,mayShow,maintenance,busy)==(active && configured && on && interactive && mayShow && !maintenance && !busy))
    }
    println("$count test groups passed")
}
