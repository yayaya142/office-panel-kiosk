package com.officepanel.kiosk

import java.io.*
import java.net.*
import java.nio.charset.StandardCharsets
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
            val s = u.scheme?.lowercase()
            val h = u.host?.lowercase()
            if (s !in listOf("http","https") || h.isNullOrBlank() || u.rawUserInfo != null || u.port == 0 || u.port > 65535) null
            else Origin(s!!, h, if (u.port == -1) if (s == "https") 443 else 80 else u.port)
        } catch (_: Exception) { null }
    }
    fun allows(url: String) = parse(url) == this
}

/** Pure screen policy, monotonic milliseconds; Android screen broadcasts feed the actual state. */
class ScreenPolicy(initialDesired: Boolean) {
    var desiredOn = initialDesired; private set
    var deadline: Long? = null; private set
    fun command(on: Boolean) { desiredOn = on; deadline = null }
    fun observed(on: Boolean, now: Long, userWake: Boolean = false) {
        if (!on || desiredOn) deadline = null
        else if (deadline == null) deadline = now + if (userWake) 120_000 else 15_000
    }
    fun touch(now: Long, actualOn: Boolean) { if (!desiredOn && actualOn) deadline = now + 120_000 }
    fun shouldSleep(now: Long, actualOn: Boolean) = !desiredOn && actualOn && (deadline?.let { now >= it } == true)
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
class ApiRouter(private val token:()->String, private val actions:ApiActions) {
    private val levelPattern = Regex("""\s*\{\s*"level"\s*:\s*(0|[1-9][0-9]{0,2})\s*}\s*""")
    fun route(r:ApiRequest):ApiReply {
        val auth = r.headers["authorization"] ?: ""
        val secret = token()
        if (secret.isEmpty() || !Secrets.same(auth, "Bearer $secret")) return errorReply(401,"unauthorized")
        val isStatus = r.path == "/api/v1/status"
        if (r.path !in setOf("/api/v1/status","/api/v1/screen/on","/api/v1/screen/off","/api/v1/reload","/api/v1/brightness")) return errorReply(404,"not_found")
        if (r.method != if(isStatus) "GET" else "POST") return errorReply(405,"method_not_allowed")
        if (r.path != "/api/v1/brightness" && r.body.isNotEmpty()) return errorReply(400,"unexpected_body")
        return when(r.path) {
            "/api/v1/status" -> actions.status()
            "/api/v1/screen/on" -> actions.screen(true)
            "/api/v1/screen/off" -> actions.screen(false)
            "/api/v1/reload" -> actions.reload()
            else -> {
                if (r.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase() != "application/json") return errorReply(415,"expected_application_json")
                val level = levelPattern.matchEntire(r.body)?.groupValues?.get(1)?.toIntOrNull()
                if (level == null || level !in 0..100) errorReply(400,"invalid_level") else actions.brightness(level)
            }
        }
    }
}
class HttpProblem(val status:Int, val reason:String): IOException(reason)
/** Absolute request deadline as well as per-read timeout, mitigating slow clients. */
private class DeadlineInput(private val socket:Socket):FilterInputStream(socket.getInputStream()){
    private val deadline=System.nanoTime()+5_000_000_000L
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
            if(c == 10 || c == 0 || b.size() >= limit) throw HttpProblem(400,"invalid_header")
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
            val k=l.substring(0,i).lowercase()
            val v=l.substring(i+1).trim()
            if(!k.matches(Regex("[a-z0-9-]+")) || v.any { it.code < 32 && it != '\t' } || h.containsKey(k)) throw HttpProblem(400,"invalid_header")
            h[k]=v
        }
        if(h.containsKey("transfer-encoding") || h.containsKey("expect")) throw HttpProblem(400,"unsupported_framing")
        val n=h["content-length"]?.let { if(!it.matches(Regex("[0-9]{1,5}"))) throw HttpProblem(400,"invalid_length"); it.toInt() } ?: 0
        if(n>1024) throw HttpProblem(413,"body_too_large")
        val body=ByteArray(n)
        var i=0
        while(i<n) { val read=input.read(body,i,n-i); if(read<0) throw HttpProblem(400,"incomplete_body"); i+=read }
        return ApiRequest(start[0],start[1],h,String(body,Charsets.UTF_8))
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
class LocalServer(port:Int, private val router:ApiRouter, private val log:(String)->Unit) : Closeable {
    private val listener=ServerSocket().apply { reuseAddress=true; bind(InetSocketAddress(port), 16) }
    private val pool=ThreadPoolExecutor(3,3,0,TimeUnit.MILLISECONDS,ArrayBlockingQueue(8))
    private val sockets=ConcurrentHashMap.newKeySet<Socket>()
    private val accept=Thread({
        while(!listener.isClosed) {
            try {
                val s=listener.accept(); sockets.add(s)
                try { pool.execute { try { s.use { socket ->
                    socket.soTimeout=2500
                    val result=if(!Lan.allowed(socket.inetAddress)) errorReply(403,"local_network_only") else try { router.route(HttpCodec.read(BufferedInputStream(DeadlineInput(socket)))) } catch(p:HttpProblem) { errorReply(p.status,p.reason) } catch(_:SocketTimeoutException) { errorReply(400,"request_timeout") } catch(_:Exception) { errorReply(503,"operation_failed") }
                    HttpCodec.write(socket.getOutputStream(),result)
                } } catch(_:IOException) {} finally { sockets.remove(s) } } }
                catch(_:RejectedExecutionException){ sockets.remove(s); s.close() }
            } catch(_:IOException){ if(!listener.isClosed) log("HTTP listener interrupted") }
        }
    },"kiosk-http").apply { isDaemon=true; start() }
    override fun close(){ listener.close(); sockets.forEach { runCatching { it.close() } }; pool.shutdownNow() }
}
