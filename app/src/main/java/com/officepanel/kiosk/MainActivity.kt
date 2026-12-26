package com.officepanel.kiosk

import android.Manifest
import android.app.*
import android.app.admin.DevicePolicyManager
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.*
import android.provider.Settings
import android.text.InputType
import android.view.*
import android.webkit.*
import android.widget.*
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors

class MainActivity:Activity(){
    lateinit var config:Config
    private lateinit var root:FrameLayout
    private lateinit var dpm:DevicePolicyManager
    private lateinit var pm:PowerManager
    private val admin by lazy { ComponentName(this,KioskAdmin::class.java) }
    private val home by lazy { ComponentName(packageName,"$packageName.KioskHome") }
    private val handler=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private var web:WebView?=null
    private lateinit var overlay:LinearLayout
    private lateinit var message:TextView
    private var settings:ScrollView?=null
    private var pinDialog:AlertDialog?=null
    @Volatile private var origin:Origin?=null
    private var attempt=0
    private var generation=0
    private var failed=false
    private var lastTap=0L
    private var tapCount=0
    private var downX=0f
    private var downY=0f
    private var actualOn=true
    private var wakingUntil=0L
    private var refreshingWhileOff=false
    private var leaving=false
    @Volatile var dashboardLoaded=false; private set
    @Volatile var isInForeground=false; private set
    val settingsOpen get()=settings!=null || pinDialog?.isShowing==true
    private val owner get()=dpm.isDeviceOwnerApp(packageName)

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        SafeLog.initialize(this)
        current=this
        config=Config(this); dpm=getSystemService(DevicePolicyManager::class.java); pm=getSystemService(PowerManager::class.java)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        root=FrameLayout(this).apply { setBackgroundColor(Color.rgb(16,29,37)) }
        setContentView(root)
        actualOn=pm.isInteractive
        createWeb()
        overlay=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; setBackgroundColor(Color.rgb(16,29,37)); setPadding(dp(20),dp(20),dp(20),dp(20)) }
        message=TextView(this).apply { textSize=22f; setTextColor(Color.WHITE); gravity=Gravity.CENTER }
        overlay.addView(message)
        overlay.addView(TextView(this).apply { text="Office Panel Kiosk  •  Tap top-right corner 5 times for settings"; textSize=14f; gravity=Gravity.CENTER; setTextColor(0xffa5bfc7.toInt()); setPadding(0,dp(12),0,0) })
        root.addView(overlay,FrameLayout.LayoutParams(-1,-1))
        immersive()
        if(config.configured) { loadDashboard(); if(config.enabled) startControl(); else showMessage("Control service paused. Open settings to resume.") }
        else showSettings(first=true)
        applyBrightness()
        if(config.managed && config.configured && config.enabled) ensureLock()
        KioskService.instance?.attach(this)
        if(KioskService.instance?.consumeWake()==true) prepareWake()
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        if(KioskService.instance?.consumeWake()==true) prepareWake()
        immersive()
    }
    override fun onResume(){
        super.onResume(); isInForeground=true; immersive()
        if(!leaving && config.managed && config.enabled && !settingsOpen) ensureLock()
        applyScreenState(pm.isInteractive,config.desired)
    }
    override fun onPause(){ isInForeground=false; web?.onPause(); CookieManager.getInstance().flush(); super.onPause() }
    override fun onDestroy(){
        leaving=true; handler.removeCallbacksAndMessages(null); pinDialog?.dismiss(); worker.shutdownNow()
        web?.let { root.removeView(it); it.stopLoading(); it.destroy() }; web=null
        if(current===this) current=null
        super.onDestroy()
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){ super.onWindowFocusChanged(hasFocus); if(hasFocus) immersive() }
    @Suppress("DEPRECATION") private fun immersive(){
        if(Build.VERSION.SDK_INT>=30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { it.hide(WindowInsets.Type.systemBars()); it.systemBarsBehavior=WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }
        } else window.decorView.systemUiVisibility= (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
    }
    @Deprecated("Legacy back handling is intentional for kiosk")
    override fun onBackPressed(){ if(settingsOpen){ pinDialog?.dismiss(); closeSettings() } }
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        if(event.actionMasked==MotionEvent.ACTION_DOWN) { downX=event.x; downY=event.y; KioskService.instance?.touched() }
        if(event.actionMasked==MotionEvent.ACTION_MOVE || event.actionMasked==MotionEvent.ACTION_UP) KioskService.instance?.touched()
        val result=super.dispatchTouchEvent(event)
        if(event.actionMasked==MotionEvent.ACTION_UP && !settingsOpen) {
            val corner=dp(72)
            val now=SystemClock.elapsedRealtime()
            if(downX>=root.width-corner && downY<=corner && event.x>=root.width-corner && event.y<=corner && (now-event.downTime)<350 &&
                kotlin.math.abs(event.x-downX)<dp(16) && kotlin.math.abs(event.y-downY)<dp(16)){
                tapCount=if(now-lastTap<=550) tapCount+1 else 1
                lastTap=now
                if(tapCount>=5){ tapCount=0; handler.post { askPin() } }
            } else tapCount=0
        }
        return result
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun startControl(){
        if(config.configured && config.enabled) {
            runCatching { startForegroundService(Intent(this,KioskService::class.java)) }.onFailure { SafeLog.add("Unable to start receiver") }
        }
    }
    fun prepareWake(){
        if(!config.configured) return
        wakingUntil=SystemClock.elapsedRealtime()+5000
        setTurnScreenOn(true)
        if(owner) setShowWhenLocked(true)
        pinDialog?.dismiss(); closeSettings(); immersive()
    }
    fun applyBrightness(){ window.attributes=window.attributes.apply { screenBrightness=(config.brightness.coerceAtLeast(1)/100f) } }
    fun applyScreenState(on:Boolean,desired:Boolean) {
        actualOn=on
        if(on || desired) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if(!on) {
            if(SystemClock.elapsedRealtime()>=wakingUntil){ setTurnScreenOn(false); setShowWhenLocked(false) }
            if(config.configured){ pinDialog?.dismiss(); closeSettings() }
            web?.visibility=View.INVISIBLE
            if(!refreshingWhileOff) web?.onPause()
        } else {
            refreshingWhileOff=false
            setTurnScreenOn(false); setShowWhenLocked(false)
            web?.visibility=View.VISIBLE
            web?.onResume()
            if(isInForeground) immersive()
        }
    }
    @Suppress("DEPRECATION")
    private fun createWeb(){
        WebView.setWebContentsDebuggingEnabled(false)
        val w=object:WebView(this){
            override fun startActionMode(callback:ActionMode.Callback?):ActionMode?=null
            override fun startActionMode(callback:ActionMode.Callback?,type:Int):ActionMode?=null
        }
        w.setBackgroundColor(Color.rgb(16,29,37))
        w.settings.apply {
            javaScriptEnabled=true; domStorageEnabled=true
            setSupportZoom(false); builtInZoomControls=false; displayZoomControls=false
            allowFileAccess=false; allowContentAccess=false; allowFileAccessFromFileURLs=false; allowUniversalAccessFromFileURLs=false
            javaScriptCanOpenWindowsAutomatically=false; setSupportMultipleWindows(false)
            mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture=true; cacheMode=WebSettings.LOAD_DEFAULT
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w,false)
        w.webChromeClient=object:WebChromeClient(){
            override fun onCreateWindow(view:WebView?,isDialog:Boolean,isUserGesture:Boolean,resultMsg:Message?)=false
            override fun onPermissionRequest(request:PermissionRequest){request.deny()}
            override fun onShowFileChooser(webView:WebView?,filePathCallback:ValueCallback<Array<Uri>>?,fileChooserParams:FileChooserParams?)=false
        }
        w.webViewClient=object:WebViewClient(){
            private fun allowed(url:String)=origin?.allows(url)==true
            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest)=!allowed(request.url.toString())
            override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse? {
                if(request.isForMainFrame && !allowed(request.url.toString())) return WebResourceResponse("text/plain","UTF-8",403,"Blocked",emptyMap(),ByteArrayInputStream("Navigation blocked".toByteArray()))
                return null
            }
            override fun onPageStarted(view:WebView,url:String?,favicon:android.graphics.Bitmap?){
                if(view!==web) return
                if(url!=null && !allowed(url)){ view.stopLoading(); failLoad("Navigation blocked"); return }
                dashboardLoaded=false; failed=false
            }
            override fun onPageFinished(view:WebView,url:String?){
                if(view!==web || failed || url==null || !allowed(url)) return
                // A successful HTML document may be HA login; we do not inspect credentials or DOM contents.
                dashboardLoaded=true; attempt=0; generation++
                overlay.visibility=View.GONE
                view.evaluateJavascript("""(function(){if(!document.getElementById('opk-select')){var s=document.createElement('style');s.id='opk-select';s.textContent='*:not(input):not(textarea){-webkit-user-select:none!important;user-select:none!important;-webkit-touch-callout:none!important}';document.head.appendChild(s)}})()""",null)
                CookieManager.getInstance().flush()
                if(!actualOn){ refreshingWhileOff=false; view.onPause() }
            }
            override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError){
                if(view===web && request.isForMainFrame) failLoad("Main page unavailable")
            }
            override fun onReceivedHttpError(view:WebView,request:WebResourceRequest,errorResponse:WebResourceResponse){
                if(view===web && request.isForMainFrame) failLoad("Main page HTTP error")
            }
            override fun onReceivedSslError(view:WebView,handler:SslErrorHandler,error:SslError){
                handler.cancel(); if(view===web && origin?.allows(error.url)==true) failLoad("TLS certificate rejected")
            }
            override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
                if(view!==web) return true
                SafeLog.add("WebView renderer exited")
                root.removeView(view); view.destroy(); web=null; dashboardLoaded=false
                createWeb(); failLoad("WebView restarted"); return true
            }
        }
        root.addView(w,0,FrameLayout.LayoutParams(-1,-1))
        web=w
        if(!actualOn) w.visibility=View.INVISIBLE
    }
    private fun showMessage(s:String){ message.text=s; overlay.visibility=View.VISIBLE }
    private fun loadDashboard(){
        if(!config.configured) return
        origin=Origin.parse(config.url)
        dashboardLoaded=false; failed=false; generation++
        val id=generation
        showMessage("Connecting to Home Assistant")
        web?.loadUrl(config.url)
        handler.postDelayed({ if(id==generation && !dashboardLoaded) failLoad("Page load timed out") },35_000)
    }
    private fun failLoad(reason:String){
        if(failed) return
        failed=true; dashboardLoaded=false
        SafeLog.add(reason)
        if(!actualOn){ refreshingWhileOff=false; web?.onPause() }
        showMessage("Connecting to Home Assistant")
        val id=++generation
        val delay=(2_000L shl attempt.coerceAtMost(5)).coerceAtMost(60_000)
        attempt++
        handler.postDelayed({ if(id==generation && !dashboardLoaded && !leaving) { web?.stopLoading(); loadDashboard() } },delay)
    }
    fun reloadDashboard(whileOff:Boolean=false){
        if(!config.configured) return
        if(whileOff){ refreshingWhileOff=true; web?.onResume() }
        attempt=0; loadDashboard()
    }
    private fun askPin(){
        if(!config.hasPin){ showSettings(true); return }
        if(pinDialog?.isShowing==true) return
        val input=EditText(this).apply { inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint="PIN" }
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(22),0,dp(22),0); addView(input) }
        val dialog=AlertDialog.Builder(this).setTitle("Unlock settings").setView(box).setNegativeButton("Cancel",null).setPositiveButton("Unlock",null).create()
        pinDialog=dialog
        dialog.setOnDismissListener { pinDialog=null; immersive() }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if(config.lockedMs()>0){input.error="Try again in 30 seconds";return@setOnClickListener}
            val candidate=input.text.toString()
            if(!candidate.matches(Regex("[0-9]{4,12}"))){input.error="Invalid PIN";return@setOnClickListener}
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=false
            worker.execute {
                val valid=runCatching { config.checkPin(candidate) }.getOrDefault(false)
                runOnUiThread {
                    if(!dialog.isShowing) return@runOnUiThread
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=true
                    if(valid){ dialog.dismiss(); showSettings(false) } else { input.text.clear(); input.error="Incorrect PIN" }
                }
            }
        }
    }
    private fun field(p:LinearLayout,label:String,value:String,hint:String="",type:Int=InputType.TYPE_CLASS_TEXT):EditText {
        p.addView(TextView(this).apply {text=label; textSize=14f; setTextColor(0xffb2cbd1.toInt()); setPadding(0,dp(10),0,0)})
        return EditText(this).apply { setText(value); this.hint=hint; inputType=type; isSingleLine=true; p.addView(this,LinearLayout.LayoutParams(-1,-2)) }
    }
    private fun button(p:LinearLayout,label:String,act:()->Unit):Button=Button(this).apply {text=label; isAllCaps=false; setOnClickListener { act() }; p.addView(this)}
    private fun note(p:LinearLayout,value:String)=TextView(this).apply { text=value; textSize=15f; setTextColor(0xffcad8da.toInt()); setPadding(0,dp(8),0,dp(8)); p.addView(this) }
    private fun showSettings(first:Boolean){
        if(settings!=null) return
        val scroll=ScrollView(this).apply { setBackgroundColor(0xff101d25.toInt()); isFillViewport=true }
        val p=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(26),dp(16),dp(26),dp(26)) }
        scroll.addView(p); root.addView(scroll,FrameLayout.LayoutParams(-1,-1)); settings=scroll
        note(p,if(first) "Office Panel Kiosk — first setup" else "Office Panel Kiosk — settings").textSize=24f
        if(!first) button(p,"Return to dashboard"){closeSettings()}
        val url=field(p,"Home Assistant dashboard URL",config.url,"http://your-ha.local:8123/dashboard/office",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val port=field(p,"Local API port",config.port.toString(),"2324",InputType.TYPE_CLASS_NUMBER)
        val pin=field(p,if(first) "Create PIN (4–12 digits)" else "New PIN (leave blank to keep)","","",InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        val confirm=field(p,"Confirm new PIN","","",InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        val refresh=field(p,"Daily refresh time (HH:mm)",config.refresh,"04:30")
        val bright=field(p,"Brightness (0–100)",config.brightness.toString(),"70",InputType.TYPE_CLASS_NUMBER)
        val result=note(p,"")
        button(p,"Save settings"){
            val target=url.text.toString().trim(); val newPort=port.text.toString().toIntOrNull()
            val newPin=pin.text.toString(); val check=confirm.text.toString()
            val r=refresh.text.toString().trim(); val b=bright.text.toString().toIntOrNull()
            if(Origin.parse(target)==null){url.error="Enter a valid http:// or https:// URL";return@button}
            if(newPort==null || newPort !in 1024..65535){port.error="Use port 1024–65535";return@button}
            if((first || newPin.isNotEmpty() || check.isNotEmpty()) && (!newPin.matches(Regex("[0-9]{4,12}")) || newPin!=check)){pin.error="PINs must match (4–12 digits)";return@button}
            if(!r.matches(Regex("([01][0-9]|2[0-3]):[0-5][0-9]"))){refresh.error="Use HH:mm";return@button}
            if(b==null || b !in 0..100){bright.error="Use 0–100";return@button}
            val previous=config.port
            if(newPin.isNotEmpty()) config.setPin(newPin)
            val changed=config.url!=target
            config.url=target; config.port=newPort; config.refresh=r; config.brightness=b; config.enabled=true; leaving=false
            if(KioskService.instance?.restartServer()==false){ config.port=previous; result.text="New port unavailable; previous port retained"; port.setText(previous.toString()); startControl(); if(changed) reloadDashboard(); return@button }
            startControl(); applyBrightness()
            if(changed || !dashboardLoaded) reloadDashboard()
            closeSettings()
        }
        if(first) return
        val tokenText=note(p,"API Bearer token\n"+config.token).apply { setTextIsSelectable(true) }
        button(p,"Rotate API token"){
            AlertDialog.Builder(this).setTitle("Rotate token?").setMessage("The old HA token will immediately stop working.").setNegativeButton("Cancel",null).setPositiveButton("Rotate"){_,_->tokenText.text="API Bearer token\n"+config.rotateToken()}.show()
        }
        val state=note(p,permissionText())
        button(p,"Refresh permission status"){state.text=permissionText()}
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) button(p,"Allow persistent notification"){requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),12)}
        if(!dpm.isAdminActive(admin)) button(p,"Enable screen-off permission (Device Admin)"){
            temporarilyUnlock()
            runCatching { startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN,admin).putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,"Required to turn the physical screen off.")) }
        }
        if(!pm.isIgnoringBatteryOptimizations(packageName)) button(p,"Allow unrestricted battery usage"){
            temporarilyUnlock()
            runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,Uri.parse("package:$packageName"))) }
        }
        if(owner && !config.managed) button(p,"Activate full Device Owner kiosk"){ activateKiosk(); state.text=permissionText() }
        button(p,"Test screen off for 5 seconds, then on"){
            val s=KioskService.instance
            if(s==null){result.text="Control service unavailable";return@button}
            closeSettings()
            worker.execute {
                val off=runCatching { s.screen(false) }.getOrNull()
                Thread.sleep(5000)
                val on=runCatching { s.screen(true) }.getOrNull()
                SafeLog.add("Screen test: off=${off?.code ?: 0}, on=${on?.code ?: 0}")
            }
        }
        button(p,"Release kiosk / Device Owner"){
            AlertDialog.Builder(this).setTitle("Release this device?").setMessage("Stops kiosk lock and local screen control, clears the persistent home app and removes Device Owner if active. Your HA login and app settings are kept.").setNegativeButton("Cancel",null).setPositiveButton("Release"){_,_->releaseDevice()}.show()
        }
        note(p,"Recent events\n"+SafeLog.text())
    }
    private fun permissionText():String {
        val lock=getSystemService(ActivityManager::class.java).lockTaskModeState
        return listOf("Device Owner: "+if(owner) "Active" else "Not active — full protection unavailable",
            "Device Admin (physical off): "+if(dpm.isAdminActive(admin)) "Allowed" else "Missing",
            "Lock Task: "+when(lock){ActivityManager.LOCK_TASK_MODE_LOCKED->"Locked";ActivityManager.LOCK_TASK_MODE_PINNED->"Screen pinning only";else->"Not locked"},
            "Battery exemption: "+if(pm.isIgnoringBatteryOptimizations(packageName)) "Allowed" else "Missing",
            "Local API: "+if(KioskService.instance?.isListening==true) "Listening (verify GET status)" else "Not listening",
            "Secure system lock: "+if(getSystemService(KeyguardManager::class.java).isDeviceSecure) "Present — can prevent immediate wake" else "None",
            "Notifications: "+if(getSystemService(NotificationManager::class.java).areNotificationsEnabled()) "Allowed" else "Disabled").joinToString("\n")
    }
    private fun closeSettings(){
        settings?.let { root.removeView(it) }; settings=null
        if(config.configured && config.managed && !leaving && isInForeground) ensureLock()
        immersive()
    }
    private fun temporarilyUnlock(){ if(getSystemService(ActivityManager::class.java).lockTaskModeState==ActivityManager.LOCK_TASK_MODE_LOCKED) runCatching { stopLockTask() } }
    private fun activateKiosk(){
        if(!owner || !config.configured) return
        try {
            if(!dpm.setKeyguardDisabled(admin,true)) throw IllegalStateException("Secure lock must be removed")
            packageManager.setComponentEnabledSetting(home,PackageManager.COMPONENT_ENABLED_STATE_ENABLED,PackageManager.DONT_KILL_APP)
            dpm.setLockTaskPackages(admin,arrayOf(packageName))
            dpm.setLockTaskFeatures(admin,DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
            val filter=IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT) }
            dpm.addPersistentPreferredActivity(admin,filter,home)
            config.managed=true; config.enabled=true; startControl(); closeSettings(); ensureLock()
            SafeLog.add("Full kiosk activated")
        } catch(_:Exception){
            temporarilyUnlock()
            runCatching { dpm.clearPackagePersistentPreferredActivities(admin,packageName); dpm.setLockTaskPackages(admin,emptyArray()); dpm.setKeyguardDisabled(admin,false) }
            runCatching { packageManager.setComponentEnabledSetting(home,PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP) }
            config.managed=false
            Toast.makeText(this,"Kiosk activation failed. Check screen lock and Device Owner.",Toast.LENGTH_LONG).show()
        }
    }
    private fun ensureLock(){
        if(owner && config.managed && config.enabled && dpm.isLockTaskPermitted(packageName) && getSystemService(ActivityManager::class.java).lockTaskModeState==ActivityManager.LOCK_TASK_MODE_NONE)
            runCatching { startLockTask() }.onFailure { SafeLog.add("Lock Task could not start") }
    }
    @Suppress("DEPRECATION") private fun releaseDevice(){
        leaving=true; temporarilyUnlock(); config.managed=false; config.enabled=false; config.desired=true
        stopService(Intent(this,KioskService::class.java))
        val issues=mutableListOf<String>()
        fun step(label:String, action:()->Unit){ runCatching { action() }.onFailure { issues.add(label) } }
        if(owner){
            step("Home preference"){ dpm.clearPackagePersistentPreferredActivities(admin,packageName) }
            step("Lock Task allowlist"){ dpm.setLockTaskPackages(admin,emptyArray()) }
            step("Keyguard policy"){ dpm.setKeyguardDisabled(admin,false) }
            step("Device Owner removal"){ dpm.clearDeviceOwnerApp(packageName); check(!owner) }
        }
        if(!owner && dpm.isAdminActive(admin)) step("Device Admin removal"){dpm.removeActiveAdmin(admin)}
        step("Home alias"){packageManager.setComponentEnabledSetting(home,PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP)}
        if(issues.isNotEmpty()){
            Toast.makeText(this,"Release incomplete: "+issues.joinToString(),Toast.LENGTH_LONG).show(); SafeLog.add("Release incomplete"); return
        }
        SafeLog.add("Device released")
        closeSettings()
        runCatching { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        finish()
    }
    companion object { @Volatile var current:MainActivity?=null; private set }
}
