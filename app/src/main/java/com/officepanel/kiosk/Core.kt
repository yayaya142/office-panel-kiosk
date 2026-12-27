package com.officepanel.kiosk

import java.io.*
import java.net.*
import java.nio.charset.StandardCharsets
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.atomic.AtomicBoolean
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.*
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object Secrets {
    fun random(bytes: Int = 32): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also { SecureRandom().nextBytes(it) })
    fun same(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    fun pinHash(pin: String, salt: String): String {
        val spec = PBEKeySpec(pin.toCharArray(), Base64.getUrlDecoder().decode(salt), 120_000, 256)
        return try { Base64.getUrlEncoder().withoutPadding().encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded) } finally { spec.clearPassword() }
    }
}

data class Origin(val scheme: String, val host: String, val port: Int) {
    companion object {
        fun parse(raw: String): Origin? = try {
            val u = URI(raw)
            val s = u.scheme?.lowercase(Locale.ROOT)
            val h = u.host?.lowercase(Locale.ROOT)
            if (s !in listOf("http","https") || h.isNullOrBlank() || u.rawUserInfo != null || u.rawAuthority?.endsWith(":")==true || u.port == 0 || u.port > 65535) null
            else Origin(s!!, h, if (u.port == -1) if (s == "https") 443 else 80 else u.port)
        } catch (_: Exception) { null }
    }
    fun allows(url: String) = parse(url) == this
}

/** Backoff is capped, and the caller owns time; no sleeping on the UI thread. */
class Backoff(private val first:Long=2000L, private val cap:Long=60_000L){
    private var next=first
    fun take():Long=next.also{ next=(next*2).coerceAtMost(cap) }
    fun reset(){ next=first }
}

/** Screen policy (monotonic ms). Duplicate broadcasts do not change the wake epoch. */
class ScreenPolicy(initialDesired: Boolean) {
    var desiredOn = initialDesired; private set
    var deadline: Long? = null; private set
    private var actual:Boolean?=null
    private var wakeAt:Long?=null
    private var touchedSinceWake=false
    private var chargerAt:Long?=null
    private val sleepBackoff=Backoff(10_000,60_000)
    fun command(on: Boolean) {
        desiredOn=on; deadline=null; sleepBackoff.reset()
    }
    fun observed(on:Boolean, now:Long, userWake:Boolean=false){
        val changed=actual!=on
        actual=on
        if(!on){
            deadline=null; wakeAt=null; touchedSinceWake=false; sleepBackoff.reset()
            return
        }
        if(changed){ wakeAt=now; touchedSinceWake=false; sleepBackoff.reset() }
        if(desiredOn){ deadline=null; return }
        if(deadline==null){
            val charger=chargerAt?.let{ now-it in 0..5000 }==true
            deadline=now+if(userWake && !charger) 120_000 else 15_000
        }
    }
    fun powerConnected(now:Long){
        chargerAt=now
        val wake=wakeAt ?: return
        if(!desiredOn && actual==true && !touchedSinceWake && now-wake in 0..5000)
            deadline=wake+15_000
    }
    fun touch(now:Long, actualOn:Boolean){
        if(!desiredOn && actualOn){
            touchedSinceWake=true; deadline=now+120_000; sleepBackoff.reset()
        }
    }
    /** Wait even if lockNow returns success but display does not actually turn off. */
    fun sleepAttempted(now:Long){ if(!desiredOn) deadline=now+sleepBackoff.take() }
    fun shouldSleep(now:Long,actualOn:Boolean)=!desiredOn && actualOn && deadline?.let{now>=it}==true
    fun graceSeconds(now:Long):Long=deadline?.let{((it-now).coerceAtLeast(0)+999)/1000} ?: 0
}

/** Time-limited local settings session. Explicit remote commands see a conflict during it. */
class MaintenanceLease(private val timeoutMs:Long=300_000L){
    private var until=0L
    fun begin(now:Long){until=now+timeoutMs}
    fun touch(now:Long){if(active(now))begin(now)}
    fun end(){until=0}
    fun active(now:Long)=now<until
    fun remaining(now:Long)=((until-now).coerceAtLeast(0)+999)/1000
}

/** Atomically reserve a local screen test and individual screen commands. */
class ControlGate{
    @Volatile var commandActive=false;private set
    @Volatile var testActive=false;private set
    @Synchronized fun beginCommand(test:Boolean):String? {
        if(test && !testActive)return "screen_test_inactive"
        if(!test && testActive)return "screen_test_active"
        if(commandActive)return "screen_command_busy"
        commandActive=true;return null
    }
    @Synchronized fun endCommand(){commandActive=false}
    @Synchronized fun beginTest():Boolean{
        if(commandActive || testActive)return false
        testActive=true;return true
    }
    @Synchronized fun endTest(){testActive=false}
}

object DailyRefresh {
    fun due(now:LocalDateTime, time:String, last:String):Boolean =
        runCatching { now.toLocalTime()>=LocalTime.parse(time) && (last.isBlank() || java.time.LocalDate.parse(last).isBefore(now.toLocalDate())) }.getOrDefault(false)
}

/** Bounded, explicit disconnect recovery; unknown HA state never triggers reload. */
class DashboardCare {
    private var misses=0
    private var lastReload=-300_000L
    fun reset(){misses=0}
    fun observe(now:Long, disconnected:Boolean?):Boolean{
        if(disconnected!=true){reset();return false}
        misses=(misses+1).coerceAtMost(2)
        if(misses<2 || now-lastReload<300_000L)return false
        lastReload=now;reset();return true
    }
    companion object {
        fun allowed(panel:Boolean,foreground:Boolean,screenOn:Boolean,ready:Boolean,settingsOpen:Boolean,controlActive:Boolean,idleMs:Long)=
            panel && foreground && screenOn && ready && !settingsOpen && controlActive && idleMs>=30_000
        fun shift(step:Int):Pair<Int,Int> = listOf(0 to 0, 3 to 0, 0 to 3, -3 to 0, 0 to -3, 3 to 3, -3 to -3)[Math.floorMod(step,7)]
    }
}

/** Shared validation for first setup, changes and host tests. */
data class SettingsDraft(val url:String,val port:Int,val refresh:String,val brightness:Int,val dailyEnabled:Boolean,val httpEnabled:Boolean=false,val mqtt:MqttSettings=MqttSettings(),val deviceName:String="Office Panel",val photoPackage:String="",val recoveryId:String="",val pinEnabled:Boolean=true,val pixelShift:Boolean=false,val dashboardWatchdog:Boolean=true,val autoBrightness:Boolean=false,val showOverLock:Boolean=false,val localPhotos:List<String> = emptyList(),val protectLockedPanel:Boolean=false)
object SettingsValidation {
    fun urlOk(url:String)=url.length in 1..2048 && Origin.parse(url)!=null
    // An explicit non-empty URL must still validate; blank is allowed only with a photo app.
    fun displayOk(url:String,photoPackage:String)=urlOk(url) || (url.isEmpty() && photoPackage.isNotBlank())
    fun modeError(mode:DisplayMode,url:String,photoPackage:String):String?=when(mode){
        DisplayMode.PANEL->if(urlOk(url))null else "dashboard_not_configured"
        DisplayMode.PHOTOS->if(photoPackage.isNotBlank())null else "photo_app_missing"
    }
    fun preferredMode(previous:DisplayMode,url:String,photoPackage:String):DisplayMode =
        if(modeError(previous,url,photoPackage)==null)previous
        else if(urlOk(url))DisplayMode.PANEL else DisplayMode.PHOTOS
    fun portOk(port:Int?)=port!=null && port in 1024..65535
    fun refreshOk(time:String)=time.matches(Regex("([01][0-9]|2[0-3]):[0-5][0-9]"))
    fun pinOk(pin:String)=pin.matches(Regex("[0-9]{4,12}"))
    fun brightnessOk(level:Int?)=level!=null && level in 0..100
    fun valid(d:SettingsDraft)=(d.photoPackage!=LOCAL_PHOTOS || d.localPhotos.isNotEmpty()) && d.localPhotos.size<=200 && d.localPhotos.all{it.startsWith("content://") && it.length<=4096} && displayOk(d.url,d.photoPackage)&&portOk(d.port)&&refreshOk(d.refresh)&&brightnessOk(d.brightness)&&d.mqtt.valid() && d.deviceName.length in 1..64 && !d.deviceName.any{it.isISOControl()} && (d.recoveryId.isEmpty() || DeviceIdentity.valid(d.recoveryId))
}

data class ApiRequest(val method:String, val path:String, val headers: Map<String,String>, val body:String)
data class ApiReply(val code:Int, val body:String)
fun errorReply(code:Int, error:String) = ApiReply(code, """{"error":"$error"}""")
interface ApiActions {
    fun status(): ApiReply
    fun screen(on:Boolean): ApiReply
    fun reload(): ApiReply
    fun brightness(level:Int): ApiReply
}
class ApiRouter(private val token:()->String, private val actions:ApiActions, private val readOnly:Boolean=false) {
    private val levelPattern = Regex("""[ \t\r\n]*\{[ \t\r\n]*"level"[ \t\r\n]*:[ \t\r\n]*(0|[1-9][0-9]{0,2})[ \t\r\n]*}[ \t\r\n]*""")
    fun route(r:ApiRequest):ApiReply {
        val auth = r.headers["authorization"] ?: ""
        val secret = token()
        if (secret.isEmpty() || !Secrets.same(auth, "Bearer $secret")) return errorReply(401,"unauthorized")
        val isStatus = r.path == "/api/v1/status"
        if (r.path !in setOf("/api/v1/status","/api/v1/screen/on","/api/v1/screen/off","/api/v1/reload","/api/v1/brightness")) return errorReply(404,"not_found")
        if (r.method != if(isStatus) "GET" else "POST") return errorReply(405,"method_not_allowed")
        if(readOnly && !isStatus)return errorReply(405,"diagnostics_read_only")
        if (r.path != "/api/v1/brightness" && r.body.isNotEmpty()) return errorReply(400,"unexpected_body")
        return when(r.path) {
            "/api/v1/status" -> actions.status()
            "/api/v1/screen/on" -> actions.screen(true)
            "/api/v1/screen/off" -> actions.screen(false)
            "/api/v1/reload" -> actions.reload()
            else -> {
                if (r.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) != "application/json") return errorReply(415,"expected_application_json")
                val level = levelPattern.matchEntire(r.body)?.groupValues?.get(1)?.toIntOrNull()
                if (level == null || level !in 0..100) errorReply(400,"invalid_level") else actions.brightness(level)
            }
        }
    }
}
class HttpProblem(val status:Int, val reason:String): IOException(reason)
/** Absolute request deadline as well as per-read timeout, mitigating slow clients. */
private class DeadlineInput(private val socket:Socket, private val deadline:Long):FilterInputStream(socket.getInputStream()){
    private fun checkTime(){
        val left=(deadline-System.nanoTime())/1_000_000
        if(left<=0) throw SocketTimeoutException("Request deadline")
        socket.soTimeout=left.coerceIn(1,2500).toInt()
    }
    override fun read():Int { checkTime(); return super.read() }
    override fun read(b:ByteArray,off:Int,len:Int):Int { checkTime(); return super.read(b,off,len) }
}
object HttpCodec {
    private fun line(input:InputStream, limit:Int):String {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if(c < 0) throw HttpProblem(400,"incomplete_request")
            if(c == 13) {
                if(input.read()!=10) throw HttpProblem(400,"bad_line_ending")
                return b.toString("ISO-8859-1")
            }
            if(c == 10 || c == 0 || c == 127 || b.size() >= limit) throw HttpProblem(400,"invalid_header")
            b.write(c)
        }
    }
    fun read(input:InputStream):ApiRequest {
        val start = line(input,2048).split(' ')
        if(start.size!=3 || !start[2].matches(Regex("HTTP/1\\.[01]")) || !start[0].matches(Regex("[A-Z]{1,12}")) || !start[1].startsWith('/')) throw HttpProblem(400,"bad_request")
        val h = linkedMapOf<String,String>()
        var bytes = 0
        while(true) {
            val l = line(input,4096); bytes += l.length+2
            if(bytes>8192 || h.size >= 40) throw HttpProblem(431,"headers_too_large")
            if(l.isEmpty()) break
            val i=l.indexOf(':')
            if(i<=0) throw HttpProblem(400,"invalid_header")
            val k=l.substring(0,i).lowercase(Locale.ROOT)
            val raw=l.substring(i+1)
            val v=raw.trim(' ','\t')
            if(!k.matches(Regex("[a-z0-9-]+")) || raw.any { it.code < 32 && it != '\t' } || h.containsKey(k)) throw HttpProblem(400,"invalid_header")
            h[k]=v
        }
        if(start[2]=="HTTP/1.1" && h["host"].isNullOrBlank()) throw HttpProblem(400,"host_required")
        if(h.containsKey("transfer-encoding") || h.containsKey("expect")) throw HttpProblem(400,"unsupported_framing")
        val n=h["content-length"]?.let { if(!it.matches(Regex("[0-9]{1,5}"))) throw HttpProblem(400,"invalid_length"); it.toInt() } ?: 0
        if(n>1024) throw HttpProblem(413,"body_too_large")
        val body=ByteArray(n)
        var i=0
        while(i<n) { val read=input.read(body,i,n-i); if(read<=0) throw HttpProblem(400,"incomplete_body"); i+=read }
        val decoded=try { StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString() } catch(_:Exception){throw HttpProblem(400,"invalid_utf8")}
        return ApiRequest(start[0],start[1],h,decoded)
    }
    fun write(output:OutputStream,r:ApiReply) {
        val reason=when(r.code){200->"OK";202->"Accepted";400->"Bad Request";401->"Unauthorized";403->"Forbidden";404->"Not Found";405->"Method Not Allowed";409->"Conflict";413->"Payload Too Large";415->"Unsupported Media Type";431->"Request Header Fields Too Large";503->"Service Unavailable";else->"Internal Server Error"}
        val body=r.body.toByteArray(Charsets.UTF_8)
        output.write(("HTTP/1.1 ${r.code} $reason\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n"+(if(r.code==401) "WWW-Authenticate: Bearer\r\n" else "")+"\r\n").toByteArray(StandardCharsets.US_ASCII))
        output.write(body); output.flush()
    }
}
object Lan {
    /** Directly connected private network only; loopback for local testing. Never trust forwarded headers. */
    fun allowed(peer:InetAddress):Boolean {
        if(peer.isLoopbackAddress) return true
        val b=peer.address.map { it.toInt() and 255 }
        val privateAddress=if(b.size==4) b[0]==10 || (b[0]==172 && b[1] in 16..31) || (b[0]==192 && b[1]==168) || (b[0]==169 && b[1]==254) else b.size==16 && ((b[0] and 254)==252 || peer.isLinkLocalAddress)
        if(!privateAddress) return false
        return try { NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") && !it.name.startsWith("ppp") }.any { nic -> nic.interfaceAddresses.any { a ->
            val local=a.address.address; val prefix=a.networkPrefixLength.toInt()
            local.size==peer.address.size && prefix in 1..local.size*8 && (0 until prefix).all { bit -> ((local[bit/8].toInt() xor peer.address[bit/8].toInt()) and (128 shr (bit%8)))==0 }
        } } } catch(_:Exception) { false }
    }
}
/** A bound listener can be prepared before committing a port change. No work before start(). */
class LocalServer(port:Int, private val router:ApiRouter, private val log:(String)->Unit, autostart:Boolean=true) : Closeable {
    private val listener=ServerSocket().let { socket ->
        try { socket.reuseAddress=true; socket.bind(InetSocketAddress(port),16); socket }
        catch(e:Exception){ runCatching{socket.close()}; throw e }
    }
    val boundPort:Int get()=listener.localPort
    private val closed=AtomicBoolean(false)
    private val started=AtomicBoolean(false)
    private val pool=ThreadPoolExecutor(3,3,0,TimeUnit.MILLISECONDS,ArrayBlockingQueue(8)){r->Thread(r,"kiosk-http-worker").apply{isDaemon=true}}
    private val sockets=ConcurrentHashMap.newKeySet<Socket>()
    private val accept=Thread({
        try {
            while(!closed.get()) {
                val s=listener.accept()
                val deadline=System.nanoTime()+5_000_000_000L
                sockets.add(s)
                if(closed.get()){sockets.remove(s); s.close(); break}
                try { pool.execute {
                    try { s.use { socket ->
                        val result=if(!Lan.allowed(socket.inetAddress)) errorReply(403,"local_network_only")
                        else try {
                            router.route(HttpCodec.read(BufferedInputStream(DeadlineInput(socket,deadline))))
                        } catch(p:HttpProblem){errorReply(p.status,p.reason)}
                        catch(_:SocketTimeoutException){errorReply(400,"request_timeout")}
                        catch(_:Exception){errorReply(503,"operation_failed")}
                        HttpCodec.write(socket.getOutputStream(),result)
                    } } catch(_:IOException){} finally{sockets.remove(s)}
                } } catch(_:RejectedExecutionException){
                    // Small reply fits socket buffer; close immediately, never queue unbounded requests.
                    runCatching { s.use { HttpCodec.write(it.getOutputStream(),errorReply(503,"server_busy")) } }
                    sockets.remove(s)
                }
            }
        } catch(_:IOException){if(!closed.get())log("HTTP listener interrupted")}
        finally{close()}
    },"kiosk-http").apply{isDaemon=true}
    val healthy get()=started.get() && !closed.get() && accept.isAlive
    init{if(autostart)start()}
    fun start(){check(!closed.get()); if(started.compareAndSet(false,true))accept.start()}
    /** Optional worker-side shutdown confirmation; never join from Android UI. */
    fun awaitStopped(timeoutMs:Long):Boolean{
        if(started.get() && Thread.currentThread()!==accept)accept.join(timeoutMs)
        return !accept.isAlive
    }
    override fun close(){
        if(!closed.compareAndSet(false,true))return
        runCatching{listener.close()}
        sockets.forEach{runCatching{it.close()}}
        sockets.clear()
        pool.shutdownNow()
    }
}
