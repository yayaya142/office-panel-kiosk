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
import java.util.concurrent.atomic.AtomicBoolean
import java.net.NetworkInterface
import java.net.Inet4Address
import java.net.ServerSocket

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
    private val recovery=DashboardRecovery()
    private val rendererBackoff=Backoff(2000,60_000)
    private var retryRunnable:Runnable?=null
    private var timeoutRunnable:Runnable?=null
    private var rendererCheck:Runnable?=null
    private var rendererHealthyAt=0L
    private lateinit var retryButton:Button
    private val maintenance=MaintenanceLease()
    private var permissionFlow=false
    private var sensitiveDialog:AlertDialog?=null
    private var savePending=false
    private var statusView:TextView?=null
    private var lastStatusAt=0L
    val maintenanceActive get()=settings!=null && config.hasPin && maintenance.active(SystemClock.elapsedRealtime())
    val maintenanceRemaining get()=if(maintenanceActive)maintenance.remaining(SystemClock.elapsedRealtime()) else 0L
    val dashboardState get()=recovery.phase.wire
    val dashboardReady get()=recovery.phase==DashboardPhase.READY && dashboardLoaded
    private val idleCheck=object:Runnable{
        override fun run(){expireSettings();if(settings!=null && config.hasPin)handler.postDelayed(this,1000)}
    }
    private var lastTap=0L
    private var tapCount=0
    private var downX=0f
    private var downY=0f
    private var actualOn=true
    private var wakingUntil=0L
    private var refreshingWhileOff=false
    private var leaving=false
    private var launchRequest:String?=null
    @Volatile var dashboardLoaded=false; private set
    @Volatile var isInForeground=false; private set
    val settingsOpen get()=settings!=null || pinDialog?.isShowing==true
    private val owner get()=dpm.isDeviceOwnerApp(packageName)

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        launchRequest=intent.action
        SafeLog.initialize(this)
        current=this
        config=Config(this); dpm=getSystemService(DevicePolicyManager::class.java); pm=getSystemService(PowerManager::class.java)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        root=FrameLayout(this).apply { setBackgroundColor(Color.rgb(16,29,37)) }
        setContentView(root)
        actualOn=pm.isInteractive
        overlay=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; setBackgroundColor(Color.rgb(16,29,37)); setPadding(dp(20),dp(20),dp(20),dp(20)) }
        message=TextView(this).apply { textSize=22f; setTextColor(Color.WHITE); gravity=Gravity.CENTER }
        overlay.addView(message)
        overlay.addView(TextView(this).apply { text="Office Panel Kiosk  •  Tap top-right corner 5 times for settings"; textSize=14f; gravity=Gravity.CENTER; setTextColor(0xffa5bfc7.toInt()); setPadding(0,dp(12),0,0) })
        retryButton=Button(this).apply{text="Retry now";isAllCaps=false;visibility=View.GONE;setOnClickListener{if(recovery.phase==DashboardPhase.RETRY)loadDashboard()}}
        overlay.addView(retryButton)
        root.addView(overlay,FrameLayout.LayoutParams(-1,-1))
        immersive()
        if(config.configured) { loadDashboard(); if(config.enabled) startControl() }
        else if(config.hasPin)showMessage("Configuration needs attention. Tap top-right five times to unlock settings.")
        else {showMessage("Set up Office Panel Kiosk");showSettings(first=true)}
        applyBrightness()
        if(config.managed && config.configured && config.enabled) ensureLock()
        KioskService.instance?.attach(this)
        if(KioskService.instance?.consumeWake()==true) prepareWake()
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        launchRequest=intent.action
        if(isInForeground)handleLaunchRequest()
        if(KioskService.instance?.consumeWake()==true) prepareWake()
        immersive()
    }
    override fun onResume(){
        super.onResume(); isInForeground=true;permissionFlow=false;immersive()
        if(!leaving && config.managed && config.enabled)ensureLock()
        if(config.configured && config.enabled && KioskService.instance==null)startControl()
        applyScreenState(pm.isInteractive,config.desired)
        statusView?.text=permissionText()
        handleLaunchRequest()
    }
    private fun handleLaunchRequest(){
        val request=launchRequest;launchRequest=null
        if(request==OPEN_SETTINGS && config.hasPin)askPin()
        else if(request==Intent.ACTION_MAIN && config.configured && !settingsOpen)KioskService.instance?.requestModeRestore()
    }
    override fun onPause(){
        isInForeground=false
        if(!refreshingWhileOff)web?.onPause()
        pinDialog?.dismiss();sensitiveDialog?.dismiss()
        if(!permissionFlow && config.hasPin)closeSettings()
        if(web!=null)CookieFlush.request()
        super.onPause()
    }
    override fun onDestroy(){
        leaving=true;handler.removeCallbacksAndMessages(null);pinDialog?.dismiss();sensitiveDialog?.dismiss();worker.shutdownNow()
        val old=web;web=null;old?.let{root.removeView(it);runCatching{it.stopLoading();it.destroy()}}
        if(current===this) current=null
        super.onDestroy()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        permissionFlow=false
        if(isInForeground && config.managed)ensureLock()
        statusView?.text=permissionText()
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){ super.onWindowFocusChanged(hasFocus); if(hasFocus) immersive() }
    @Suppress("DEPRECATION") private fun immersive(){
        if(Build.VERSION.SDK_INT>=30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { it.hide(WindowInsets.Type.systemBars()); it.systemBarsBehavior=WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }
        } else window.decorView.systemUiVisibility= (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
    }
    @Deprecated("Legacy back handling is intentional for kiosk")
    override fun onBackPressed(){
        if(pinDialog?.isShowing==true){pinDialog?.dismiss();return}
        if(settingsOpen && config.hasPin)closeSettings()
    }
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        if(settings!=null && config.hasPin)maintenance.touch(SystemClock.elapsedRealtime())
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
    fun cancelWake(){wakingUntil=0;setTurnScreenOn(false);setShowWhenLocked(false)}
    fun expireWakeRequest(){if(wakingUntil!=0L && SystemClock.elapsedRealtime()>=wakingUntil)cancelWake()}
    fun expireSettings(){
        if(settings!=null && config.hasPin && !savePending && !maintenanceActive)closeSettings()
        val now=SystemClock.elapsedRealtime()
        if(statusView!=null && now-lastStatusAt>=3000){statusView?.text=permissionText();lastStatusAt=now}
    }
    fun prepareWake(){
        if(!config.configured) return
        wakingUntil=SystemClock.elapsedRealtime()+5000
        setTurnScreenOn(true)
        if(owner) setShowWhenLocked(true)
        pinDialog?.dismiss();sensitiveDialog?.dismiss();closeSettings(); immersive()
    }
    fun applyBrightness(){ window.attributes=window.attributes.apply { screenBrightness=if(Settings.System.canWrite(this@MainActivity))WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else (config.brightness.coerceAtLeast(1)/100f) } }
    fun applyScreenState(on:Boolean,desired:Boolean) {
        val changed=actualOn!=on
        actualOn=on
        if(on || desired)window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if(!on){
            expireWakeRequest()
            if(config.hasPin){pinDialog?.dismiss();sensitiveDialog?.dismiss();closeSettings()}
            web?.visibility=View.INVISIBLE
            if(!refreshingWhileOff)web?.onPause()
        }else{
            cancelWake()
            web?.visibility=View.VISIBLE
            web?.onResume()
            if(changed && recovery.phase==DashboardPhase.RETRY)scheduleRetry(300)
            if(isInForeground)immersive()
        }
    }
    @Suppress("DEPRECATION")
    private fun createWeb(){
        WebView.setWebContentsDebuggingEnabled(false)
        val w=object:WebView(this){
            override fun startActionMode(callback:ActionMode.Callback?):ActionMode?=null
            override fun startActionMode(callback:ActionMode.Callback?,type:Int):ActionMode?=null
        }
        try{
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
                if(view!==web || url==null || leaving)return
                if(!allowed(url)){view.stopLoading();failLoad("Navigation blocked");return}
                // A delayed callback from a failed request must not cancel its pending retry.
                if(recovery.phase==DashboardPhase.RETRY)return
                val wasLoading=recovery.phase==DashboardPhase.LOADING
                dashboardLoaded=false
                val id=recovery.started(url)
                if(!wasLoading)scheduleTimeout(id)
            }
            override fun onPageFinished(view:WebView,url:String?){
                if(view!==web || leaving || url==null || !allowed(url) || !recovery.canFinish(url) || view.url!=url)return
                val allowedOrigin=origin ?: return
                recovery.ready(url,allowedOrigin);dashboardLoaded=true
                clearLoadCallbacks()
                rendererHealthyAt=SystemClock.elapsedRealtime()
                overlay.visibility=View.GONE
                view.evaluateJavascript("""(function(){if(!document.getElementById('opk-select')){var s=document.createElement('style');s.id='opk-select';s.textContent='*:not(input):not(textarea){-webkit-user-select:none!important;user-select:none!important;-webkit-touch-callout:none!important}';document.head.appendChild(s)}})()""",null)
                CookieFlush.request()
                refreshingWhileOff=false
                if(!actualOn || !isInForeground)view.onPause()
            }
            override fun doUpdateVisitedHistory(view:WebView,url:String?,isReload:Boolean){
                if(view!==web || leaving || url==null || url!=view.url || isReload)return
                origin?.let{recovery.historyUpdated(url,it)}
            }
            override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError){
                if(view===web && request.isForMainFrame && recovery.phase==DashboardPhase.LOADING)failLoad("Main page unavailable")
            }
            override fun onReceivedHttpError(view:WebView,request:WebResourceRequest,errorResponse:WebResourceResponse){
                if(view===web && request.isForMainFrame && recovery.phase==DashboardPhase.LOADING)failLoad("Main page HTTP error")
            }
            override fun onReceivedSslError(view:WebView,handler:SslErrorHandler,error:SslError){
                handler.cancel()
                if(view===web && origin?.allows(error.url)==true && recovery.phase==DashboardPhase.LOADING)failLoad("TLS certificate rejected")
            }
            override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
                if(view!==web)return true
                SafeLog.add("WebView renderer exited")
                clearLoadCallbacks();cancelRendererCheck()
                root.removeView(view);web=null;runCatching{view.destroy()};dashboardLoaded=false
                if(leaving)return true
                if(rendererHealthyAt>0 && SystemClock.elapsedRealtime()-rendererHealthyAt>60_000)rendererBackoff.reset()
                recovery.invalidate()
                failLoad("WebView restarted",rendererBackoff.take())
                return true
            }
        }
        if(Build.VERSION.SDK_INT>=29) w.webViewRenderProcessClient=object:WebViewRenderProcessClient(){
            override fun onRenderProcessUnresponsive(view:WebView,renderer:WebViewRenderProcess?){
                if(view!==web || rendererCheck!=null || !actualOn || leaving)return
                SafeLog.add("WebView renderer not responding")
                val check=Runnable{
                    rendererCheck=null
                    if(view===web && actualOn && !leaving){
                        if(renderer?.terminate()!=true){recovery.invalidate();failLoad("WebView not responding")}
                    }
                }
                rendererCheck=check
                handler.postDelayed(check,20_000)
            }
            override fun onRenderProcessResponsive(view:WebView,renderer:WebViewRenderProcess?){
                if(view===web)cancelRendererCheck()
            }
        }
        root.addView(w,0,FrameLayout.LayoutParams(-1,-1))
        web=w
        if(!actualOn)w.visibility=View.INVISIBLE
        }catch(e:Exception){root.removeView(w);runCatching{w.destroy()};if(web===w)web=null;throw e}
    }
    private fun showMessage(s:String, retry:Boolean=false){message.text=s;retryButton.visibility=if(retry)View.VISIBLE else View.GONE;overlay.visibility=View.VISIBLE}
    private fun clearLoadCallbacks(){retryRunnable?.let(handler::removeCallbacks);retryRunnable=null;timeoutRunnable?.let(handler::removeCallbacks);timeoutRunnable=null}
    private fun cancelRendererCheck(){rendererCheck?.let(handler::removeCallbacks);rendererCheck=null}
    private fun scheduleTimeout(id:Int){
        timeoutRunnable?.let(handler::removeCallbacks)
        val t=Runnable{if(recovery.current(id) && recovery.phase==DashboardPhase.LOADING)failLoad("Page load timed out")}
        timeoutRunnable=t;handler.postDelayed(t,35_000)
    }
    private fun loadDashboard(){
        if(!config.configured || leaving)return
        clearLoadCallbacks()
        origin=Origin.parse(config.url)
        dashboardLoaded=false
        val id=recovery.begin()
        showMessage("Connecting to Home Assistant")
        try {
            if(web==null)createWeb()
            web?.stopLoading()
            if(!actualOn){refreshingWhileOff=true;web?.onResume()}
            web?.loadUrl(config.url)
            scheduleTimeout(id)
        }catch(_:Exception){failLoad("WebView unavailable")}
    }
    private fun scheduleRetry(delay:Long){
        retryRunnable?.let(handler::removeCallbacks);retryRunnable=null
        if(!actualOn || leaving || recovery.phase!=DashboardPhase.RETRY)return
        val id=recovery.generation
        val task=Runnable{
            retryRunnable=null
            if(recovery.current(id) && recovery.phase==DashboardPhase.RETRY && actualOn && !leaving){
                if(settingsOpen){scheduleRetry(2000)}else loadDashboard()
            }
        }
        retryRunnable=task;handler.postDelayed(task,delay)
    }
    private fun failLoad(reason:String,minimumDelay:Long=0){
        val delay=recovery.fail() ?: return
        dashboardLoaded=false;clearLoadCallbacks()
        runCatching{web?.stopLoading()}
        SafeLog.add(reason)
        refreshingWhileOff=false
        if(!actualOn)web?.onPause()
        showMessage("Connecting to Home Assistant\n$reason",true)
        scheduleRetry(maxOf(delay,minimumDelay))
    }
    fun networkAvailable(){
        if(recovery.phase==DashboardPhase.RETRY && actualOn)scheduleRetry(1500)
    }
    fun reloadDashboard(whileOff:Boolean=false):Boolean{
        if(!config.configured || leaving || recovery.phase==DashboardPhase.LOADING)return false
        if(whileOff){refreshingWhileOff=true;web?.onResume()}
        recovery.resetBackoff();loadDashboard();return true
    }
    private fun askPin(){
        if(!config.hasPin){ showSettings(true); return }
        if(pinDialog?.isShowing==true || settings!=null || leaving) return
        val input=EditText(this).apply { inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint="PIN";importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO }
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(22),0,dp(22),0); addView(input) }
        val dialog=AlertDialog.Builder(this).setTitle("Unlock settings").setView(box).setNegativeButton("Cancel",null).setPositiveButton("Unlock",null).create()
        pinDialog=dialog
        dialog.setOnDismissListener { pinDialog=null; immersive();handler.post{if(!settingsOpen)KioskService.instance?.requestModeRestore()} }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if(config.lockedMs()>0){input.error="Try again in "+((config.lockedMs()+999)/1000)+" seconds";return@setOnClickListener}
            val candidate=input.text.toString()
            if(!SettingsValidation.pinOk(candidate)){input.error="Invalid PIN";return@setOnClickListener}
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
        return EditText(this).apply { setText(value); this.hint=hint; inputType=type; isSingleLine=true; importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO; p.addView(this,LinearLayout.LayoutParams(-1,-2)) }
    }
    private fun button(p:LinearLayout,label:String,act:()->Unit):Button=Button(this).apply {text=label; isAllCaps=false; setOnClickListener { act() }; p.addView(this)}
    private fun note(p:LinearLayout,value:String)=TextView(this).apply { text=value; textSize=15f; setTextColor(0xffcad8da.toInt()); setPadding(0,dp(8),0,dp(8)); p.addView(this) }
    private fun heading(p:LinearLayout,title:String){note(p,title).apply{textSize=19f;setTextColor(0xff8fdecf.toInt());setPadding(0,dp(20),0,dp(4))}}
    private fun confirm(title:String,body:String,positive:String,act:()->Unit){
        sensitiveDialog?.dismiss()
        val d=AlertDialog.Builder(this).setTitle(title).setMessage(body).setNegativeButton("Cancel",null)
            .setPositiveButton(positive){_,_->if(settings!=null && maintenanceActive)act()}.create()
        sensitiveDialog=d;d.setOnDismissListener{if(sensitiveDialog===d)sensitiveDialog=null};d.show()
    }
    private fun copyText(label:String,value:String,sensitive:Boolean=false){
        val clip=ClipData.newPlainText(label,value)
        if(sensitive)clip.description.extras=PersistableBundle().apply{putBoolean("android.content.extra.IS_SENSITIVE",true)}
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        Toast.makeText(this,if(sensitive)"Token copied — clear clipboard after use" else "Copied",Toast.LENGTH_SHORT).show()
    }
    private fun apiAddress():String?=runCatching{
        NetworkInterface.getNetworkInterfaces().toList().filter{it.isUp && !it.isLoopback && !it.name.startsWith("tun") && !it.name.startsWith("ppp")}
            .flatMap{it.inetAddresses.toList()}.filterIsInstance<Inet4Address>().firstOrNull{it.isSiteLocalAddress}
            ?.let{"http://${it.hostAddress}:${config.port}/api/v1"}
    }.getOrNull()
    private fun startPermission(intent:Intent){
        maintenance.begin(SystemClock.elapsedRealtime())
        permissionFlow=true;temporarilyUnlock()
        runCatching{startActivity(intent)}.onFailure{
            permissionFlow=false;ensureLock()
            Toast.makeText(this,"Permission screen unavailable",Toast.LENGTH_LONG).show()
        }
    }
    private fun showSettings(first:Boolean){
        if(settings!=null)return
        val scroll=ScrollView(this).apply{setBackgroundColor(0xff101d25.toInt());isFillViewport=true}
        val p=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(26),dp(16),dp(26),dp(26))}
        scroll.addView(p);root.addView(scroll,FrameLayout.LayoutParams(-1,-1));settings=scroll
        if(!first){
            maintenance.begin(SystemClock.elapsedRealtime())
            handler.removeCallbacks(idleCheck);handler.post(idleCheck)
        }
        note(p,if(first)"Office Panel Kiosk — first setup" else "Office Panel Kiosk — settings").textSize=24f
        if(!first){
            note(p,"HA commands are paused while settings are open. Settings close after 5 minutes without touch.")
            button(p,"Return to requested mode"){closeSettings()}
            heading(p,"Device status")
            statusView=note(p,permissionText())
            button(p,"Refresh permission status"){statusView?.text=permissionText()}
        }
        heading(p,"Tablet")
        val deviceName=field(p,"Device name",config.deviceName,"Office Panel or Photo Frame")
        val choices=listOf("" to "Not selected")+PhotoApps.available(this)
        val selected=Spinner(this).apply{
            adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,choices.map{it.second})
            setSelection(choices.indexOfFirst{it.first==config.photoPackage}.coerceAtLeast(0))
            p.addView(this)
        }
        if(config.photoPackage.isNotEmpty() && choices.none{it.first==config.photoPackage})note(p,"Previously selected photo app is not installed or visible.")
        note(p,"Choose the photo slideshow app. Photos mode opens it without changing the screen power.")
        val recoveryId=if(!config.hasMqttId)field(p,"Previous device ID (only if restoring an old installation)","","Optional 32-character ID")else null
        heading(p,"Dashboard")
        val url=field(p,"Home Assistant dashboard URL",config.url,"http://your-ha.local:8123/dashboard/office",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        note(p,"HTTP is unencrypted. Use HTTPS if your Home Assistant supports it.")
        val brightLabel=note(p,"Brightness: ${config.brightness}%")
        val bright=SeekBar(this).apply{max=100;progress=config.brightness.coerceIn(0,100);p.addView(this)}
        bright.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(seekBar:SeekBar?,progress:Int,fromUser:Boolean){brightLabel.text="Brightness: $progress%"}
            override fun onStartTrackingTouch(seekBar:SeekBar?){}
            override fun onStopTrackingTouch(seekBar:SeekBar?){}
        })
        heading(p,"Home Assistant MQTT")
        val mqttSaved=config.mqttSettings
        val mqttEnabled=CheckBox(this).apply{text="Enable MQTT control";isChecked=mqttSaved.enabled;p.addView(this)}
        note(p,"Auto discovery uses Home Assistant's local advertisement. Leave broker host blank for automatic discovery.")
        val mqttHost=field(p,"Broker host (optional)",mqttSaved.host,"Automatic (mDNS / NSD)",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val mqttPort=field(p,"MQTT port",mqttSaved.port.toString(),"1883",InputType.TYPE_CLASS_NUMBER)
        val mqttName=field(p,"Preferred HA service name (optional)",mqttSaved.serviceName,"Automatically remember first unique instance")
        val mqttTls=CheckBox(this).apply{text="TLS (manual hostname and trusted certificate required)";isChecked=mqttSaved.tls;p.addView(this)}
        note(p,"Plain MQTT on port 1883 is unencrypted in transit. Only use a trusted LAN. Use a dedicated MQTT account.")
        val mqttUser=field(p,"MQTT username (leave both credentials blank to keep)","","Dedicated account",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val mqttPassword=field(p,"MQTT password","","Password",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        note(p,if(config.hasMqttCredentials)"Encrypted MQTT credentials saved" else "No MQTT credentials saved")
        if(!first){
            val mqttInfo=note(p,"MQTT: "+(KioskService.instance?.mqttPhase ?: "Unavailable"))
            button(p,"Copy MQTT device ID"){
                runCatching{copyText("Office Panel device ID",config.mqttId)}.onFailure{Toast.makeText(this,"Device ID unavailable",Toast.LENGTH_SHORT).show()}
            }
            button(p,"Refresh MQTT status"){mqttInfo.text="MQTT: "+(KioskService.instance?.mqttPhase ?: "Unavailable")}
        }
        heading(p,"HTTP diagnostics (optional)")
        val httpEnabled=CheckBox(this).apply{text="Enable read-only HTTP status API";isChecked=config.httpEnabled;p.addView(this)}
        note(p,"Disabled by default. Screen and brightness commands use MQTT.")
        val port=field(p,"Diagnostic API port",config.port.toString(),"2324",InputType.TYPE_CLASS_NUMBER)
        if(!first){
            val address=note(p,apiAddress() ?: "No private IPv4 address detected")
            button(p,"Copy API address"){val a=apiAddress();address.text=a ?: "No private IPv4 address detected";if(a!=null)copyText("Office Panel API",a)}
            val tokenText=note(p,"API Bearer token: hidden")
            button(p,"Reveal / hide token"){
                if(tokenText.text=="API Bearer token: hidden")runCatching{tokenText.text="API Bearer token\n"+config.token}
                    .onFailure{tokenText.text="Token unavailable"}
                else tokenText.text="API Bearer token: hidden"
            }
            button(p,"Copy token"){
                confirm("Copy secret?","Clipboard content may be visible to other apps, especially on older Android. Clear it after use.","Copy"){
                    runCatching{copyText("Office Panel token",config.token,true)}.onFailure{Toast.makeText(this,"Could not copy token",Toast.LENGTH_SHORT).show()}
                }
            }
            button(p,"Rotate API token"){
                confirm("Rotate token?","The old diagnostic token will immediately stop working.","Rotate"){
                    runCatching{config.rotateToken()}.onSuccess{tokenText.text="API Bearer token: hidden";Toast.makeText(this,"Token rotated",Toast.LENGTH_SHORT).show()}
                        .onFailure{Toast.makeText(this,"Token could not be saved",Toast.LENGTH_LONG).show()}
                }
            }
        }
        heading(p,"Settings PIN")
        val pin=field(p,if(first)"Create PIN (4–12 digits)" else "New PIN (leave blank to keep)","","",InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        val confirmPin=field(p,"Confirm new PIN","","",InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        val result=note(p,"")
        lateinit var save:Button
        save=button(p,"Save settings"){
            if(savePending)return@button
            val target=url.text.toString().trim();val newPort=port.text.toString().trim().toIntOrNull()
            val newPin=pin.text.toString();val check=confirmPin.text.toString()
            val r=config.refresh
            if(!SettingsValidation.urlOk(target)){url.error="Enter a valid HTTP(S) URL";return@button}
            if(!SettingsValidation.portOk(newPort)){port.error="Use port 1024–65535";return@button}
            if((!config.hasPin || newPin.isNotEmpty() || check.isNotEmpty()) && (!SettingsValidation.pinOk(newPin) || newPin!=check)){pin.error="PINs must match (4–12 digits)";return@button}
            if(deviceName.text.toString().trim().isEmpty() || deviceName.text.toString().trim().length>64){deviceName.error="Enter a name up to 64 characters";return@button}
            val restore=recoveryId?.text?.toString()?.trim() ?: ""
            if(restore.isNotEmpty() && !DeviceIdentity.valid(restore)){recoveryId?.error="Use the previous 32-character device ID";return@button}
            val mqttDraft=MqttSettings(mqttEnabled.isChecked,mqttHost.text.toString().trim(),mqttPort.text.toString().trim().toIntOrNull() ?: 0,
                mqttTls.isChecked,mqttName.text.toString().trim())
            if(!mqttDraft.valid()){mqttPort.error="Check broker host and port; TLS requires manual host";return@button}
            val newMqttUser=mqttUser.text.toString();val newMqttPassword=mqttPassword.text.toString()
            val replaceMqtt=newMqttUser.isNotEmpty() || newMqttPassword.isNotEmpty()
            if((replaceMqtt && !MqttSettings.credentialsValid(newMqttUser,newMqttPassword)) ||
                (mqttDraft.enabled && !replaceMqtt && !config.hasMqttCredentials)){
                mqttPassword.error="Enter both dedicated MQTT username and password";return@button
            }
            val draft=SettingsDraft(target,newPort!!,r,bright.progress,false,httpEnabled.isChecked,mqttDraft,deviceName.text.toString().trim(),choices[selected.selectedItemPosition.coerceAtLeast(0)].first,restore)
            val oldUrl=config.url
            savePending=true;save.isEnabled=false;result.text="Saving…"
            worker.execute{
                val prepared=runCatching{
                    // Only probe if service isn't available; running service binds candidate itself.
                    if(draft.httpEnabled && KioskService.instance==null)ServerSocket(draft.port).use{}
                    val pinCredential=if(newPin.isNotEmpty())PinCredential.create(newPin)else null
                    val sealed=if(replaceMqtt)MqttVault.seal(newMqttUser,newMqttPassword)else null
                    Pair(pinCredential,sealed)
                }
                runOnUiThread{
                    savePending=false
                    if(settings!==scroll || leaving)return@runOnUiThread
                    save.isEnabled=true
                    if(prepared.isFailure){result.text="Port, credential encryption or PIN unavailable. No settings changed.";return@runOnUiThread}
                    val (credential,encryptedMqtt)=prepared.getOrThrow()
                    val error=runCatching{
                        val service=KioskService.instance
                        if(service!=null)service.saveSettings(draft,credential,encryptedMqtt)
                        else if(config.save(draft,credential,encryptedMqtt))null else "Could not save settings."
                    }.getOrElse{"Could not save settings."}
                    if(error!=null){result.text=error;return@runOnUiThread}
                    pin.text.clear();confirmPin.text.clear();mqttUser.text.clear();mqttPassword.text.clear()
                    leaving=false
                    startControl();applyBrightness()
                    if(oldUrl!=target){
                        // Isolate previous origin and callbacks while preserving the underlying cookie store.
                        clearLoadCallbacks();cancelRendererCheck()
                        web?.let{root.removeView(it);runCatching{it.stopLoading();it.destroy()}};web=null
                        recovery.invalidate();recovery.resetBackoff();loadDashboard()
                    }else if(!dashboardLoaded)reloadDashboard(!actualOn)
                    closeSettings()
                }
            }
        }
        if(first)return
        heading(p,"Permissions & testing")
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            button(p,"Allow persistent notification"){
                permissionFlow=true;temporarilyUnlock()
                runCatching{requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),12)}
                    .onFailure{permissionFlow=false;ensureLock()}
            }
        button(p,"Allow background app switching"){
            if(Settings.canDrawOverlays(this))Toast.makeText(this,"Already allowed",Toast.LENGTH_SHORT).show()
            else startPermission(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName")))
        }
        button(p,"Allow Usage Access (verify Photos)"){
            startPermission(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        button(p,"Allow system brightness changes"){
            if(Settings.System.canWrite(this))Toast.makeText(this,"Already allowed",Toast.LENGTH_SHORT).show()
            else startPermission(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,Uri.parse("package:$packageName")))
        }
        button(p,"Enable screen-off permission (Device Admin)"){
            if(dpm.isAdminActive(admin))Toast.makeText(this,"Already allowed",Toast.LENGTH_SHORT).show()
            else startPermission(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN,admin).putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,"Required to turn the physical screen off."))
        }
        button(p,"Allow unrestricted battery usage"){
            if(pm.isIgnoringBatteryOptimizations(packageName))Toast.makeText(this,"Already allowed",Toast.LENGTH_SHORT).show()
            else startPermission(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,Uri.parse("package:$packageName")))
        }
        button(p,"Reload dashboard"){closeSettings();if(!reloadDashboard(!actualOn))Toast.makeText(this,"Dashboard is already loading",Toast.LENGTH_SHORT).show()}
        button(p,"Test screen off for 5 seconds, then on"){
            val s=KioskService.instance
            if(s==null || !dpm.isAdminActive(admin)){result.text="Control service or Device Admin unavailable";Toast.makeText(this,result.text,Toast.LENGTH_LONG).show();return@button}
            if(!s.testScreen()){Toast.makeText(this,"Screen command already running",Toast.LENGTH_SHORT).show();return@button}
            closeSettings()
        }
        if(owner && !config.managed)button(p,"Activate full Device Owner kiosk"){
            confirm("Activate kiosk?","This replaces Android Home and starts Lock Task. Verify recovery before using on a physical device.","Activate"){activateKiosk()}
        }
        button(p,"Release kiosk / Device Owner"){
            confirm("Release this device?","Stops local control, clears home preference and attempts Device Owner removal. HA login and app settings are kept.","Release"){releaseDevice()}
        }
        heading(p,"Diagnostics")
        val log=note(p,SafeLog.text())
        button(p,"Refresh recent events"){log.text=SafeLog.text()}
        button(p,"Copy recent events"){copyText("Office Panel diagnostic events",SafeLog.text())}
    }
    private fun permissionText():String {
        val lock=getSystemService(ActivityManager::class.java).lockTaskModeState
        val webPackage=runCatching{WebView.getCurrentWebViewPackage()?.versionName}.getOrNull() ?: "Unavailable"
        return listOf(
            "Dashboard: "+dashboardState,
            "Requested mode: "+config.desiredMode.wire,
            "Background switching: "+if(Settings.canDrawOverlays(this))"Allowed" else "Missing",
            "Usage Access: "+if(ModeObserver(this).allowed())"Allowed" else "Missing",
            "System brightness: "+if(Settings.System.canWrite(this))"Allowed" else "Missing",

            "Device Owner: "+if(owner)"Active" else "Not active — full protection unavailable",
            "Device Admin (physical off): "+if(dpm.isAdminActive(admin))"Allowed" else "Missing",
            "Lock Task: "+when(lock){ActivityManager.LOCK_TASK_MODE_LOCKED->"Locked";ActivityManager.LOCK_TASK_MODE_PINNED->"Screen pinning only";else->"Not locked"},
            "Battery exemption: "+if(pm.isIgnoringBatteryOptimizations(packageName))"Allowed" else "Missing",
            "HTTP diagnostics: "+if(KioskService.instance?.isListening==true)"Listening (read-only)" else if(config.httpEnabled)"Not listening" else "Disabled",
            "MQTT: "+(KioskService.instance?.mqttPhase ?: "Unavailable"),
            "Secure system lock: "+if(getSystemService(KeyguardManager::class.java).isDeviceSecure)"Present — can prevent immediate wake" else "None",
            "Notifications: "+if(getSystemService(NotificationManager::class.java).areNotificationsEnabled())"Allowed" else "Disabled",
            "Android WebView: $webPackage",
            "Settings timeout: ${maintenanceRemaining}s").joinToString("\n")
    }
    private fun closeSettings(){
        if(settings==null)return
        if(!config.hasPin)return
        sensitiveDialog?.dismiss()
        settings?.let{root.removeView(it)};settings=null;statusView=null
        maintenance.end();handler.removeCallbacks(idleCheck)
        if(config.configured && config.managed && !leaving && isInForeground)ensureLock()
        if(recovery.phase==DashboardPhase.RETRY && actualOn)scheduleRetry(1000)
        immersive()
        if(!leaving)KioskService.instance?.requestModeRestore()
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
            handler.postDelayed({
                if(config.managed && !leaving && getSystemService(ActivityManager::class.java).lockTaskModeState!=ActivityManager.LOCK_TASK_MODE_LOCKED){
                    SafeLog.add("Lock Task activation not confirmed")
                    Toast.makeText(this,"Lock Task not confirmed — open settings and review permissions",Toast.LENGTH_LONG).show()
                }else if(config.managed)SafeLog.add("Full kiosk activated")
            },1500)
        } catch(_:Exception){
            temporarilyUnlock()
            runCatching { dpm.clearPackagePersistentPreferredActivities(admin,packageName) }
            runCatching { dpm.setLockTaskPackages(admin,emptyArray()) }
            runCatching { dpm.setKeyguardDisabled(admin,false) }
            runCatching { packageManager.setComponentEnabledSetting(home,PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP) }
            config.managed=false
            Toast.makeText(this,"Kiosk activation failed. Check screen lock and Device Owner.",Toast.LENGTH_LONG).show()
        }
    }
    private fun ensureLock(){
        if(owner && config.managed && config.enabled && dpm.isLockTaskPermitted(packageName) && getSystemService(ActivityManager::class.java).lockTaskModeState==ActivityManager.LOCK_TASK_MODE_NONE)
            runCatching { startLockTask() }.onFailure { SafeLog.add("Lock Task could not start") }
    }
    private fun releaseDevice(){
        leaving=true;temporarilyUnlock()
        val issues=DeviceManagement.release(this)
        if(issues.isNotEmpty()){
            leaving=false
            Toast.makeText(this,"Release incomplete: "+issues.joinToString(),Toast.LENGTH_LONG).show()
            SafeLog.add("Release incomplete");statusView?.text=permissionText();return
        }
        SafeLog.add("Device released")
        closeSettings()
        runCatching{startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
        finish()
    }
    companion object { const val OPEN_SETTINGS="com.officepanel.kiosk.OPEN_SETTINGS"; @Volatile var current:MainActivity?=null; private set }
}

/** Cookie flush may perform I/O; coalesce it off the Android UI thread. */
private object CookieFlush{
    private val running=AtomicBoolean(false)
    private val worker=Executors.newSingleThreadExecutor{r->Thread(r,"kiosk-cookie-flush").apply{isDaemon=true}}
    fun request(){
        if(!running.compareAndSet(false,true))return
        worker.execute{try{CookieManager.getInstance().flush()}catch(_:Exception){}finally{running.set(false)}}
    }
}
