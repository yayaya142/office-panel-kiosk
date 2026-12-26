package com.officepanel.kiosk
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

private var count=0
private fun checkCase(name:String, block:()->Unit){block();count++;println("PASS $name")}
fun main(){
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
        check(parse("GET $status HTTP/1.1\r\nAuthorization: Bearer $token\r\n\r\n").headers["authorization"]=="Bearer $token"); for(s in listOf("Authorization: a\r\nAuthorization: b","Content-Length: -1","Transfer-Encoding: chunked","Content-Length: 2000","Expect: 100-continue"))check(runCatching { parse("POST $on HTTP/1.1\r\n$s\r\n\r\n") }.exceptionOrNull() is HttpProblem)}
    checkCase("origin allowlist"){val o=Origin.parse("http://example.local:8123/dashboard")!!;check(o.allows("http://example.local:8123/auth"));for(u in listOf("https://example.local:8123/","http://example.local.evil:8123/","http://example.local:80/","file:///x","http://example.local:8123@evil/","javascript:alert(1)"))check(!o.allows(u))}
    checkCase("screen policy charging wake 15 seconds"){val p=ScreenPolicy(false);p.observed(true,1000,false);check(!p.shouldSleep(15999,true));check(p.shouldSleep(16000,true));p.observed(false,17000);check(p.deadline==null)}
    checkCase("screen policy manual wake and touch 2 minutes"){val p=ScreenPolicy(false);p.observed(true,0,true);check(!p.shouldSleep(119999,true));p.touch(90000,true);check(!p.shouldSleep(209999,true));check(p.shouldSleep(210000,true));p.command(true);check(!p.shouldSleep(Long.MAX_VALUE,true))}
    checkCase("screen policy 50 simulated cycles"){val p=ScreenPolicy(true);repeat(50){p.command(false);p.observed(false,it.toLong());check(!p.desiredOn);p.command(true);p.observed(true,it.toLong());check(p.desiredOn && p.deadline==null)}}
    checkCase("public addresses rejected"){check(!Lan.allowed(InetAddress.getByName("8.8.8.8")));check(!Lan.allowed(InetAddress.getByName("2001:4860:4860::8888")));check(Lan.allowed(InetAddress.getLoopbackAddress()))}
    checkCase("live loopback socket API"){ val server=LocalServer(0,router){}; server.close() // separate fixed ephemeral port avoided by choosing OS assigned port below
        val p=java.net.ServerSocket(0).use { it.localPort }
        LocalServer(p,router){}.use{
            Socket("127.0.0.1",p).use { s->s.soTimeout=3000;s.getOutputStream().write("GET $status HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer $token\r\n\r\n".toByteArray());check(s.getInputStream().bufferedReader().readText().startsWith("HTTP/1.1 200")) }
            Socket("127.0.0.1",p).use { s->s.soTimeout=3000;s.getOutputStream().write("POST $on HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n".toByteArray());check(s.getInputStream().bufferedReader().readText().startsWith("HTTP/1.1 401")) }
        }
    }
    println("$count test groups passed")
}
