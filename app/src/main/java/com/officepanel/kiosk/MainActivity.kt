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
import android.text.method.PasswordTransformationMethod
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
    private val updateWorker=Executors.newSingleThreadExecutor()
    private val probeWorker=Executors.newSingleThreadExecutor()
    private var probeBusy=false
    private var mqttStatusView:TextView?=null
    private var pendingLogExport:String?=null
    private val slideshowWorker=Executors.newSingleThreadExecutor()
    private var slideshow:LocalSlideshow?=null
    private var photoDraft:List<String> = emptyList()
    private var photoSelectionChanged:(()->Unit)?=null
    private var lockAuthPending=false
    private var panelUnlockPending=false
    private val lockedGesture=LockedGesture()
    private var deliveredTouch=false
    private var protectedWeb:WebView?=null
    private var protectedFocus=false
    private var protectedTouchFocus=false
    private var protectedAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private val blockedKeys=mutableSetOf<Int>()
    private fun panelInputBlocked()=::config.isInitialized && config.protectLockedPanel && blockLockedPanelInput(
        config.protectLockedPanel,config.showOverLock,keyguard.isDeviceSecure,keyguard.isKeyguardLocked,
        config.controlActive,config.desiredMode)
    private fun syncPanelInputProtection(){
        val w=web
        if(protectedWeb!=null && (protectedWeb!==w || !panelInputBlocked())){
            protectedWeb?.let{old->
                old.isFocusable=protectedFocus
                old.isFocusableInTouchMode=protectedTouchFocus
                old.importantForAccessibility=protectedAccessibility
            }
            protectedWeb=null
        }
        if(w!=null && protectedWeb!==w && panelInputBlocked()){
            protectedFocus=w.isFocusable
            protectedTouchFocus=w.isFocusableInTouchMode
            protectedAccessibility=w.importantForAccessibility
            w.clearFocus()
            getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(w.windowToken,0)
            w.isFocusableInTouchMode=false
            w.isFocusable=false
            w.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            protectedWeb=w
        }
    }
    private fun unlockPanel(){
        if(panelUnlockPending || !panelInputBlocked())return
        panelUnlockPending=true
        handler.removeCallbacks(cornerHold)
        runCatching{keyguard.requestDismissKeyguard(this,object:KeyguardManager.KeyguardDismissCallback(){
            override fun onDismissSucceeded(){panelUnlockPending=false;syncDisplaySurface()}
            override fun onDismissCancelled(){panelUnlockPending=false;syncDisplaySurface()}
            override fun onDismissError(){panelUnlockPending=false;syncDisplaySurface()}
        })}.onFailure{panelUnlockPending=false}
    }
    private var lastShowWhenLocked:Boolean?=null
    private var dashboardDeferred=false
    private fun applyLockSurface(show:Boolean){
        if(lastShowWhenLocked==show)return
        setShowWhenLocked(show)
        lastShowWhenLocked=show
    }
    private val keyguard get()=getSystemService(KeyguardManager::class.java)
    val lockedDisplayAllowed get()=allowLockedDisplay(config.showOverLock,config.controlActive,config.configured,config.managed,config.desiredMode,config.photoPackage,settingsOpen || leaving)
    val localSlideshowVisible get()=slideshow?.visible==true
    fun syncDisplaySurface(){
        if(!::config.isInitialized || !::root.isInitialized || leaving)return
        val locked=keyguard.isKeyguardLocked
        syncPanelInputProtection()
        if(locked && settings!=null && config.setupComplete)closeSettings()
        applyLockSurface(lockedDisplayAllowed || (wakingUntil!=0L && owner && !keyguard.isDeviceSecure && config.controlActive && !settingsOpen))
        if(dashboardDeferred && isInForeground && actualOn && config.controlActive &&
            config.desiredMode==DisplayMode.PANEL && !settingsOpen && config.dashboardConfigured && (!locked || lockedDisplayAllowed)){
            loadDashboard()
        }
        val photos=isInForeground && config.controlActive && config.desiredMode==DisplayMode.PHOTOS && config.photoPackage==LOCAL_PHOTOS && actualOn && !settingsOpen && (!locked || lockedDisplayAllowed)
        if(photos){
            if(slideshow==null)slideshow=LocalSlideshow(this,root,slideshowWorker)
            slideshow?.start(config.localPhotos)
        }else slideshow?.stop()
    }
    private var updateBusy=false
    private var web:WebView?=null
    private lateinit var overlay:LinearLayout
    private lateinit var message:TextView
    private var settings:View?=null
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
    private var refreshPermissionCards:(()->Unit)?=null
    private var restoreStatusView:TextView?=null
    private var lastStatusAt=0L
    val maintenanceActive get()=lockAuthPending || startup.blocksControl || pinDialog?.isShowing==true || (settings!=null && config.setupComplete && maintenance.active(SystemClock.elapsedRealtime()))
    val maintenanceRemaining get()=if(maintenanceActive)maintenance.remaining(SystemClock.elapsedRealtime()) else 0L
    val dashboardState get()=if(!config.dashboardConfigured)"not_configured" else recovery.phase.wire
    val dashboardReady get()=config.dashboardConfigured && recovery.phase==DashboardPhase.READY && dashboardLoaded
    private val idleCheck=object:Runnable{
        override fun run(){expireSettings();if(settings!=null)handler.postDelayed(this,1000)}
    }
    private var lastTouchAt=SystemClock.elapsedRealtime()
    private val dashboardCare=DashboardCare()
    private var careStep=0
    private var lastShiftAt=SystemClock.elapsedRealtime()
    private var checkGeneration=0
    private fun careAllowed()=DashboardCare.allowed(
        config.desiredMode==DisplayMode.PANEL,isInForeground,actualOn,dashboardReady,
        settingsOpen,config.controlActive && !leaving,SystemClock.elapsedRealtime()-lastTouchAt
    )
    private fun resetCare(){
        checkGeneration++;dashboardCare.reset();careStep=0;lastShiftAt=SystemClock.elapsedRealtime()
        web?.let{it.translationX=0f;it.translationY=0f}
    }
    private val careTick=object:Runnable{
        override fun run(){
            try{
                val view=web
                if(view==null || !careAllowed()){resetCare();return}
                val now=SystemClock.elapsedRealtime()
                if(config.pixelShift){
                    if(now-lastShiftAt>=60_000){
                        val (x,y)=DashboardCare.shift(++careStep)
                        view.translationX=dp(x).toFloat();view.translationY=dp(y).toFloat()
                        lastShiftAt=now
                    }
                }else{view.translationX=0f;view.translationY=0f;lastShiftAt=now}
                if(!config.dashboardWatchdog){dashboardCare.reset();return}
                val generation=++checkGeneration
                // Read only HA's explicitly reported connection state; unknown DOM/API versions do nothing.
                view.evaluateJavascript("""(function(){try{if(document.activeElement && (document.activeElement.matches('input,textarea,[contenteditable=true]') || document.activeElement.shadowRoot?.activeElement))return null;var h=document.querySelector('home-assistant');return h && h.hass && typeof h.hass.connected==='boolean' ? !h.hass.connected : null}catch(e){return null}})()"""){value->
                    if(generation!=checkGeneration || view!==web || !careAllowed())return@evaluateJavascript
                    val disconnected=when(value){"true"->true;"false"->false;else->null}
                    if(dashboardCare.observe(SystemClock.elapsedRealtime(),disconnected)){
                        SafeLog.add("Dashboard connection lost; recovering")
                        reloadDashboard()
                    }
                }
            }finally{if(!leaving)handler.postDelayed(this,30_000)}
        }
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
    private val startup=StartupRecovery()
    private var startupDialog:AlertDialog?=null
    private var startupTimer:Runnable?=null
    private val cornerHold=Runnable {
        if(isInForeground && !settingsOpen && !leaving){tapCount=0;askPin()}
    }
    @Volatile var dashboardLoaded=false; private set
    @Volatile var isInForeground=false; private set
    val settingsOpen get()=settings!=null || pinDialog?.isShowing==true || startup.blocksControl
    private val owner get()=dpm.isDeviceOwnerApp(packageName)

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        SafeLog.initialize(this)
        SafeLog.add("Application opened")
        current=this
        config=Config(this); dpm=getSystemService(DevicePolicyManager::class.java); pm=getSystemService(PowerManager::class.java)
        captureLaunch(intent)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        root=FrameLayout(this).apply { setBackgroundColor(Color.rgb(16,29,37)) }
        setContentView(root)
        actualOn=pm.isInteractive
        overlay=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; setBackgroundColor(Color.rgb(16,29,37)); setPadding(dp(20),dp(20),dp(20),dp(20)) }
        message=TextView(this).apply { textSize=22f; setTextColor(Color.WHITE); gravity=Gravity.CENTER }
        overlay.addView(message)
        overlay.addView(TextView(this).apply { text="Office Panel Kiosk  •  Tap top-right 5 times or hold for 2 seconds for settings"; textSize=14f; gravity=Gravity.CENTER; setTextColor(0xffa5bfc7.toInt()); setPadding(0,dp(12),0,0) })
        retryButton=Button(this).apply{text="Retry now";isAllCaps=false;visibility=View.GONE;setOnClickListener{if(recovery.phase==DashboardPhase.RETRY)loadDashboard()}}
        overlay.addView(retryButton)
        root.addView(overlay,FrameLayout.LayoutParams(-1,-1))
        syncDisplaySurface();immersive()
        if(config.configured){
            if(config.dashboardConfigured && config.desiredMode==DisplayMode.PANEL)loadDashboard()
            else {dashboardDeferred=config.dashboardConfigured;showPhotoReady()}
        }
        else if(config.setupComplete)showMessage("Configuration needs attention. Tap top-right five times or hold for 2 seconds to unlock settings.")
        else {showMessage("Set up Office Panel Kiosk");showSettings(first=true)}
        applyBrightness()
        handler.postDelayed(careTick,30_000)
        KioskService.instance?.attach(this)
        if(KioskService.instance?.consumeWake()==true) prepareWake()
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        setIntent(intent);captureLaunch(intent)
        if(isInForeground)handleLaunchRequest()
        if(KioskService.instance?.consumeWake()==true) prepareWake()
        syncDisplaySurface();immersive()
    }
    override fun onResume(){
        super.onResume(); isInForeground=true;permissionFlow=false
        syncDisplaySurface()
        handleLaunchRequest()
        if(!leaving && config.receiverNeeded && KioskService.instance==null)startControl()
        if(!leaving && !startup.blocksControl && config.controlActive){
            ensureLock()
            if(config.configured && KioskService.instance==null)startControl()
        }
        applyScreenState(pm.isInteractive,config.desired)
        statusView?.text=permissionText()
        refreshPermissionCards?.invoke()
        mqttStatusView?.text=mqttStatus()
        immersive()
    }
    private fun captureLaunch(intent:Intent){
        launchRequest=intent.action
        val manual=manualKioskEntry(intent.action,intent.hasCategory(Intent.CATEGORY_LAUNCHER),intent.hasCategory(Intent.CATEGORY_HOME))
        if(settings==null && pinDialog?.isShowing!=true && !keyguard.isKeyguardLocked)startup.arm(manual,config.configured)
    }
    private fun handleLaunchRequest(){
        val request=launchRequest;launchRequest=null
        if(startup.stage==StartupRecovery.Stage.PENDING && settings==null && pinDialog?.isShowing!=true){
            showStartupOffer();return
        }
        if(request==OPEN_SETTINGS && config.setupComplete)askPin()
        else if(request==Intent.ACTION_MAIN && config.controlActive && config.configured && !settingsOpen)KioskService.instance?.requestModeRestore()
    }
    override fun onPause(){
        isInForeground=false
        slideshow?.stop()
        resetCare()
        handler.removeCallbacks(cornerHold)
        clearStartupOffer()
        if(!refreshingWhileOff)web?.onPause()
        pinDialog?.dismiss();sensitiveDialog?.dismiss()
        if(!permissionFlow && config.setupComplete)closeSettings()
        if(web!=null)CookieFlush.request()
        super.onPause()
    }
    override fun onDestroy(){
        leaving=true;slideshow?.stop();slideshowWorker.shutdownNow();clearStartupOffer();handler.removeCallbacksAndMessages(null);pinDialog?.dismiss();sensitiveDialog?.dismiss();worker.shutdownNow();updateWorker.shutdownNow();probeWorker.shutdownNow()
        if(web!=null)CookieFlush.request()
        val old=web;web=null;old?.let{root.removeView(it);runCatching{it.stopLoading();it.destroy()}}
        if(current===this) current=null
        super.onDestroy()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        permissionFlow=false
        if(isInForeground && config.managed)ensureLock()
        statusView?.text=permissionText()
        refreshPermissionCards?.invoke()
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){ super.onWindowFocusChanged(hasFocus); if(hasFocus){syncDisplaySurface();immersive()};KioskService.instance?.telemetryChanged() }
    @Suppress("DEPRECATION") private fun immersive(){
        val show=config.paused || startup.blocksControl || settings!=null
        if(show){
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            if(Build.VERSION.SDK_INT>=30){
                window.setDecorFitsSystemWindows(true)
                window.insetsController?.show(WindowInsets.Type.systemBars())
            }else window.decorView.systemUiVisibility=0
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        if(Build.VERSION.SDK_INT>=30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { it.hide(WindowInsets.Type.systemBars()); it.systemBarsBehavior=WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }
        } else window.decorView.systemUiVisibility= (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
    }
    @Deprecated("Legacy back handling is intentional for kiosk")
    override fun onBackPressed(){
        if(pinDialog?.isShowing==true){pinDialog?.dismiss();return}
        if(settings!=null && config.setupComplete){closeSettings();return}
        if(config.paused){super.onBackPressed()}
    }
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        val action=event.actionMasked
        val down=action==MotionEvent.ACTION_DOWN
        val end=action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL
        val locked=panelInputBlocked()
        if(lockedGesture.shouldBlock(down,end,locked)){
            if(deliveredTouch && !down){
                val cancel=MotionEvent.obtain(event)
                try{cancel.action=MotionEvent.ACTION_CANCEL;super.dispatchTouchEvent(cancel)}finally{cancel.recycle()}
            }
            deliveredTouch=false
            handler.removeCallbacks(cornerHold);tapCount=0
            syncPanelInputProtection()
            if(down && locked)unlockPanel()
            return true
        }
        if(down && protectedWeb!=null)syncPanelInputProtection()
        if(down)deliveredTouch=true
        if(end)deliveredTouch=false
        if(settings!=null && config.setupComplete)maintenance.touch(SystemClock.elapsedRealtime())
        if(event.actionMasked==MotionEvent.ACTION_DOWN || event.actionMasked==MotionEvent.ACTION_MOVE || event.actionMasked==MotionEvent.ACTION_UP){
            lastTouchAt=SystemClock.elapsedRealtime()
            // Invalidate stale connection checks but leave translation stable during a touch.
            checkGeneration++;dashboardCare.reset()
        }
        if(event.actionMasked==MotionEvent.ACTION_DOWN) {
            downX=event.x; downY=event.y; KioskService.instance?.touched()
            handler.removeCallbacks(cornerHold)
            if(!settingsOpen && downX>=root.width-dp(96) && downY<=dp(96))handler.postDelayed(cornerHold,2200)
        }
        if(event.actionMasked==MotionEvent.ACTION_CANCEL || event.actionMasked==MotionEvent.ACTION_UP ||
            (event.actionMasked==MotionEvent.ACTION_MOVE && (kotlin.math.abs(event.x-downX)>dp(22) || kotlin.math.abs(event.y-downY)>dp(22))))handler.removeCallbacks(cornerHold)
        if(event.actionMasked==MotionEvent.ACTION_MOVE || event.actionMasked==MotionEvent.ACTION_UP) KioskService.instance?.touched()
        val result=super.dispatchTouchEvent(event)
        if(event.actionMasked==MotionEvent.ACTION_UP && !settingsOpen) {
            val corner=dp(96)
            val now=SystemClock.elapsedRealtime()
            if(downX>=root.width-corner && downY<=corner && event.x>=root.width-corner && event.y<=corner && (now-event.downTime)<350 &&
                kotlin.math.abs(event.x-downX)<dp(16) && kotlin.math.abs(event.y-downY)<dp(16)){
                tapCount=if(now-lastTap<=800) tapCount+1 else 1
                lastTap=now
                if(tapCount>=5){ tapCount=0; handler.post { askPin() } }
            } else tapCount=0
        }
        return result
    }
    override fun dispatchKeyEvent(event:KeyEvent):Boolean{
        if(panelInputBlocked()){
            syncPanelInputProtection()
            if(event.action==KeyEvent.ACTION_DOWN)blockedKeys.add(event.keyCode)
            else if(event.action==KeyEvent.ACTION_UP)blockedKeys.remove(event.keyCode)
            return true
        }
        if(event.action==KeyEvent.ACTION_UP && blockedKeys.remove(event.keyCode))return true
        return super.dispatchKeyEvent(event)
    }
    override fun dispatchKeyShortcutEvent(event:KeyEvent):Boolean=panelInputBlocked() || super.dispatchKeyShortcutEvent(event)
    override fun dispatchGenericMotionEvent(event:MotionEvent):Boolean=panelInputBlocked() || super.dispatchGenericMotionEvent(event)
    override fun dispatchTrackballEvent(event:MotionEvent):Boolean=panelInputBlocked() || super.dispatchTrackballEvent(event)
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun startControl(){
        if(config.receiverNeeded && (!startup.blocksControl || config.mqttSettings.enabled)) {
            runCatching { startForegroundService(Intent(this,KioskService::class.java)) }.onFailure { SafeLog.add("Unable to start receiver") }
        }
    }
    fun cancelWake(){wakingUntil=0;setTurnScreenOn(false);applyLockSurface(lockedDisplayAllowed)}
    fun expireWakeRequest(){if(wakingUntil!=0L && SystemClock.elapsedRealtime()>=wakingUntil)cancelWake()}
    fun expireSettings(){
        if(settings!=null && config.setupComplete && !savePending && !maintenanceActive)closeSettings()
        val now=SystemClock.elapsedRealtime()
        if(now-lastStatusAt>=2000){statusView?.text=permissionText();refreshPermissionCards?.invoke();mqttStatusView?.text=mqttStatus();restoreStatusView?.text=restoreStatusText();lastStatusAt=now}
    }
    fun prepareWake(){
        if(!config.configured || !config.controlActive || startup.blocksControl) return
        wakingUntil=SystemClock.elapsedRealtime()+5000
        setTurnScreenOn(true)
        if(lockedDisplayAllowed || (owner && !keyguard.isDeviceSecure)) applyLockSurface(true)
        pinDialog?.dismiss();sensitiveDialog?.dismiss();closeSettings(); immersive()
    }
    fun applyBrightness(){ window.attributes=window.attributes.apply { screenBrightness=if(config.paused || config.autoBrightness || Settings.System.canWrite(this@MainActivity))WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else (config.brightness.coerceAtLeast(1)/100f) } }
    fun applyScreenState(on:Boolean,desired:Boolean) {
        val changed=actualOn!=on
        actualOn=on
        if(!config.paused && (on || desired))window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if(!on){
            resetCare()
            expireWakeRequest()
            if(startup.blocksControl)clearStartupOffer()
            if(config.setupComplete){pinDialog?.dismiss();sensitiveDialog?.dismiss();closeSettings()}
            web?.visibility=View.INVISIBLE
            if(!refreshingWhileOff)web?.onPause()
        }else{
            cancelWake()
            web?.visibility=View.VISIBLE
            web?.onResume()
            if(changed && recovery.phase==DashboardPhase.RETRY)scheduleRetry(300)
            if(isInForeground)immersive()
        }
        syncDisplaySurface()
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
                KioskService.instance?.telemetryChanged()
                if(!wasLoading)scheduleTimeout(id)
            }
            override fun onPageFinished(view:WebView,url:String?){
                if(view!==web || leaving || url==null || !allowed(url) || !recovery.canFinish(url) || view.url!=url)return
                val allowedOrigin=origin ?: return
                recovery.ready(url,allowedOrigin);dashboardLoaded=true
                KioskService.instance?.telemetryChanged()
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
                val before=recovery.phase
                origin?.let{recovery.historyUpdated(url,it)}
                if(before!=recovery.phase)KioskService.instance?.telemetryChanged()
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
        syncPanelInputProtection()
        if(!actualOn)w.visibility=View.INVISIBLE
        }catch(e:Exception){root.removeView(w);runCatching{w.destroy()};if(web===w)web=null;throw e}
    }
    private fun showPhotoReady(){
        dashboardLoaded=false;origin=null;resetCare()
        showMessage("Photo frame configured.\nOpen settings or resume to launch your photo app.")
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
        if(!config.configured || !config.dashboardConfigured || leaving)return
        dashboardDeferred=false
        resetCare()
        clearLoadCallbacks()
        origin=Origin.parse(config.url)
        dashboardLoaded=false
        val id=recovery.begin()
        KioskService.instance?.telemetryChanged()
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
        KioskService.instance?.telemetryChanged()
        runCatching{web?.stopLoading()}
        SafeLog.add(reason)
        refreshingWhileOff=false
        if(!actualOn)web?.onPause()
        showMessage("Connecting to Home Assistant\n$reason",true)
        scheduleRetry(maxOf(delay,minimumDelay))
    }
    fun networkAvailable(){
        if(recovery.phase==DashboardPhase.RETRY && actualOn)scheduleRetry(300)
    }
    fun reloadDashboard(whileOff:Boolean=false):Boolean{
        if(!config.configured || !config.dashboardConfigured || leaving || recovery.phase==DashboardPhase.LOADING)return false
        if(whileOff){refreshingWhileOff=true;web?.onResume()}
        recovery.resetBackoff();loadDashboard();return true
    }
    private fun showStartupOffer(){
        if(startup.stage!=StartupRecovery.Stage.PENDING)return
        immersive()
        val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(24),dp(10),dp(24),dp(20))}
        val counter=TextView(this).apply{textSize=18f;setPadding(0,0,0,dp(14))}
        layout.addView(counter)
        val recover=Button(this).apply{text="Open settings / skip kiosk";textSize=20f;isAllCaps=false;minHeight=dp(68)}
        val go=Button(this).apply{text="Start kiosk now";isAllCaps=false;minHeight=dp(48)}
        layout.addView(recover);layout.addView(go)
        val dialog=AlertDialog.Builder(this).setTitle("Starting Office Panel Kiosk").setView(layout).setCancelable(false).create()
        startupDialog=dialog
        recover.setOnClickListener{
            if(!startup.choose(SystemClock.elapsedRealtime())){finishStartupOffer();return@setOnClickListener}
            dismissStartupDialog()
            askPin(fromStartup=true)
        }
        go.setOnClickListener{finishStartupOffer()}
        dialog.show()
        if(!startup.begin(SystemClock.elapsedRealtime())){dismissStartupDialog();return}
        val timer=object:Runnable{
            override fun run(){
                if(startupDialog!==dialog || !dialog.isShowing)return
                val now=SystemClock.elapsedRealtime()
                if(startup.expired(now)){finishStartupOffer();return}
                counter.text="Entering kiosk in ${startup.remaining(now)} seconds. Tap below to use Android or change settings."
                handler.postDelayed(this,100)
            }
        }
        startupTimer=timer;timer.run()
    }
    private fun dismissStartupDialog(){
        startupTimer?.let(handler::removeCallbacks);startupTimer=null
        startupDialog?.dismiss();startupDialog=null
    }
    private fun clearStartupOffer(){dismissStartupDialog();startup.clear()}
    private fun finishStartupOffer(){
        clearStartupOffer()
        if(isInForeground && !leaving)resumeKiosk()
    }
    private fun askPin(fromStartup:Boolean=false){
        // Settings, credentials and Android escape are never exposed by our lock-screen surface.
        if(keyguard.isKeyguardLocked && keyguard.isDeviceSecure){
            if(lockAuthPending)return
            clearStartupOffer()
            lockAuthPending=true
            syncDisplaySurface()
            keyguard.requestDismissKeyguard(this,object:KeyguardManager.KeyguardDismissCallback(){
                override fun onDismissSucceeded(){lockAuthPending=false;handler.post{if(!keyguard.isKeyguardLocked && !leaving)askPin(false)}}
                override fun onDismissCancelled(){lockAuthPending=false;syncDisplaySurface()}
                override fun onDismissError(){lockAuthPending=false;syncDisplaySurface()}
            })
            return
        }
        if(!config.hasPin){
            if(settings!=null || leaving)return
            if(fromStartup && !pauseControl()){finishStartupOffer();return}
            clearStartupOffer();showSettings(!config.setupComplete);return
        }
        if(pinDialog?.isShowing==true || settings!=null || leaving){
            if(fromStartup)finishStartupOffer()
            return
        }
        val input=EditText(this).apply { inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint="PIN";importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO }
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(22),0,dp(22),0); addPasswordField(this,input) }
        val dialog=AlertDialog.Builder(this).setTitle("Unlock settings").setView(box).setNegativeButton("Cancel",null).setPositiveButton("Unlock",null).create()
        var unlocked=false
        pinDialog=dialog
        dialog.setOnDismissListener{
            pinDialog=null
            if(fromStartup && !unlocked){
                val shouldResume=startup.stage==StartupRecovery.Stage.PIN && isInForeground && !leaving
                clearStartupOffer()
                if(shouldResume)resumeKiosk()
            }
            immersive();handler.post{if(!settingsOpen && config.controlActive)KioskService.instance?.requestModeRestore()}
        }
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
                    if(valid){
                        unlocked=true
                        // Persist the pause before clearing the startup guard: no MQTT command can slip through.
                        if(fromStartup){
                            if(!pauseControl()){
                                unlocked=false;input.error="Could not save pause; try again";return@runOnUiThread
                            }
                            clearStartupOffer()
                        }
                        dialog.dismiss();showSettings(false)
                    } else { input.text.clear(); input.error="Incorrect PIN" }
                }
            }
        }
    }

    private fun pauseControl():Boolean{
        if(!config.setPaused(true)){
            Toast.makeText(this,"Could not save paused state. Try again.",Toast.LENGTH_LONG).show()
            return false
        }
        cancelWake();slideshow?.stop();temporarilyUnlock()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyBrightness();immersive()
        CookieFlush.request()
        KioskService.instance?.onLocalPause()
        if(config.receiverNeeded)startControl() else runCatching{stopService(Intent(this,KioskService::class.java))}
        SafeLog.add("Kiosk paused locally (settings and HA login retained)")
        return true
    }
    private fun resumeKiosk(){
        if(!config.setPaused(false)){
            Toast.makeText(this,"Could not resume kiosk. It is still paused.",Toast.LENGTH_LONG).show()
            immersive();return
        }
        leaving=false
        SafeLog.add("Kiosk resumed locally: mode=${config.desiredMode.wire}; mqtt_enabled=${config.mqttSettings.enabled}")
        closeSettings()
        applyBrightness();applyScreenState(pm.isInteractive,config.desired)
        if(config.controlActive){startControl();ensureLock();KioskService.instance?.onLocalResume()}
        immersive()
    }
    /** Remote Enter changes the persisted pause in service; no launcher countdown. */
    fun remoteEnterKiosk(){
        leaving=false;clearStartupOffer()
        applyBrightness();applyScreenState(pm.isInteractive,config.desired)
        immersive()
        if(isInForeground && !settingsOpen)ensureLock()
    }
    /** Authenticated MQTT exit: never request local PIN or re-enter kiosk after a pending countdown. */
    fun remoteExitKiosk():Boolean{
        leaving=true
        clearStartupOffer()
        pinDialog?.dismiss();sensitiveDialog?.dismiss()
        cancelWake();slideshow?.stop();temporarilyUnlock()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        closeSettings();applyBrightness();immersive();CookieFlush.request()
        val released=getSystemService(ActivityManager::class.java).lockTaskModeState==ActivityManager.LOCK_TASK_MODE_NONE
        if(released && isInForeground && !(owner && config.managed)){
            if(!keyguard.isKeyguardLocked)runCatching{startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
            applyLockSurface(false);finish()
        }else leaving=false
        return released
    }
    private fun exitKiosk(){
        if(!pauseControl())return
        // Do not finish into an Android-managed lock if the system refuses stopLockTask.
        if(getSystemService(ActivityManager::class.java).lockTaskModeState!=ActivityManager.LOCK_TASK_MODE_NONE){
            Toast.makeText(this,"Control paused. Android screen pinning is still active; unpin using the system gesture.",Toast.LENGTH_LONG).show()
            closeSettings();showSettings(false)
            return
        }
        // Device Owner may still own the HOME alias; do not change ownership/default launcher in a temporary exit.
        if(owner && config.managed){
            Toast.makeText(this,"Kiosk paused. Android Home is still managed; use Open Android settings.",Toast.LENGTH_LONG).show()
            closeSettings();showSettings(false)
            return
        }
        leaving=true;closeSettings();immersive()
        val opened=runCatching{startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}.isSuccess
        if(opened || moveTaskToBack(true))finish()
        else{leaving=false;showSettings(false);Toast.makeText(this,"Kiosk paused. Use Android Home to leave.",Toast.LENGTH_LONG).show()}
    }
    private fun addPasswordField(parent:LinearLayout,input:EditText){
        input.transformationMethod=PasswordTransformationMethod.getInstance()
        input.background=null
        val row=LinearLayout(this).apply{
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            background=SettingsStyle.shape(this@MainActivity,SettingsStyle.field,9,SettingsStyle.line)
        }
        input.setTextColor(SettingsStyle.text);input.setHintTextColor(SettingsStyle.muted)
        input.minHeight=dp(48);input.setPadding(dp(12),dp(8),dp(4),dp(8))
        row.addView(input,LinearLayout.LayoutParams(0,-2,1f))
        val eye=ImageButton(this).apply{
            background=SettingsStyle.shape(this@MainActivity,SettingsStyle.field,9)
            setImageResource(R.drawable.ic_eye);contentDescription="Show password"
            scaleType=ImageView.ScaleType.CENTER
            setOnClickListener{
                if(!input.isEnabled)return@setOnClickListener
                val start=input.selectionStart.coerceIn(0,input.length())
                val end=input.selectionEnd.coerceIn(0,input.length())
                val reveal=input.transformationMethod is PasswordTransformationMethod
                input.transformationMethod=if(reveal)null else PasswordTransformationMethod.getInstance()
                input.setSelection(start,end)
                setImageResource(if(reveal)R.drawable.ic_eye_off else R.drawable.ic_eye)
                contentDescription=if(reveal)"Hide password" else "Show password"
            }
        }
        row.addView(eye,LinearLayout.LayoutParams(dp(48),dp(48)))
        parent.addView(row,LinearLayout.LayoutParams(-1,-2))
    }
    private fun field(p:LinearLayout,label:String,value:String,hint:String="",type:Int=InputType.TYPE_CLASS_TEXT):EditText {
        p.addView(SettingsStyle.label(this,label,14f,SettingsStyle.text,true).apply{setPadding(0,dp(12),0,dp(6))})
        val input=EditText(this).apply {
            setText(value);this.hint=hint;inputType=type;isSingleLine=true;importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            textSize=16f;setTextColor(SettingsStyle.text);setHintTextColor(SettingsStyle.muted)
            backgroundTintList=null;background=SettingsStyle.shape(this@MainActivity,SettingsStyle.field,9,SettingsStyle.line)
            minHeight=dp(48);setPadding(dp(12),dp(8),dp(12),dp(8))
        }
        val kind=type and InputType.TYPE_MASK_CLASS
        val variation=type and InputType.TYPE_MASK_VARIATION
        if((kind==InputType.TYPE_CLASS_TEXT && variation==InputType.TYPE_TEXT_VARIATION_PASSWORD) ||
          (kind==InputType.TYPE_CLASS_NUMBER && variation==InputType.TYPE_NUMBER_VARIATION_PASSWORD)){
            addPasswordField(p,input)
        }else p.addView(input,LinearLayout.LayoutParams(-1,-2))
        return input
    }
    private fun button(p:LinearLayout,label:String,act:()->Unit):Button=Button(this).apply {
        text=label;SettingsStyle.button(this@MainActivity,this,label=="Save settings" || label=="Check for updates" || label=="Install update" || label=="Resume kiosk")
        setOnClickListener { act() };p.addView(this)
    }
    private fun note(p:LinearLayout,value:String)=SettingsStyle.label(this,value,14f,SettingsStyle.muted).apply{setPadding(0,dp(6),0,dp(6));p.addView(this)}
    private fun heading(p:LinearLayout,title:String){p.addView(SettingsStyle.label(this,title,18f,SettingsStyle.text,true).apply{setPadding(0,dp(15),0,dp(5))})}
    private fun toggle(p:LinearLayout,label:String,checked:Boolean):Switch=Switch(this).apply{
        text=label;textSize=16f;setTextColor(SettingsStyle.text);isChecked=checked;minHeight=dp(52);setPadding(0,dp(8),0,dp(8));p.addView(this)
    }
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
        if(config.setupComplete)maintenance.begin(SystemClock.elapsedRealtime())
        permissionFlow=true;temporarilyUnlock()
        runCatching{startActivity(intent)}.onFailure{
            permissionFlow=false;ensureLock()
            Toast.makeText(this,"Permission screen unavailable",Toast.LENGTH_LONG).show()
        }
    }
    private fun mqttStatus():String=when{
        !config.mqttSettings.enabled->"MQTT: Disabled (saved settings)"
        !config.configured->"MQTT: Setup not saved. Test Connection works before saving."
        !config.receiverNeeded->"MQTT: Receiver disabled"
        else->"MQTT: "+(KioskService.instance?.mqttPhase ?: "Receiver not running")+(if(config.paused)" — kiosk paused, telemetry active" else "")
    }
    private fun diagnosticText():String{
        val version=runCatching{AppUpdater(applicationContext).versionLabel()}.getOrDefault("unknown")
        val m=config.mqttSettings
        val network=runCatching{
            val cm=getSystemService(android.net.ConnectivityManager::class.java)
            val caps=cm.getNetworkCapabilities(cm.activeNetwork)
            if(caps==null)"none" else listOfNotNull(
                "Wi-Fi".takeIf{caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)},
                "Ethernet".takeIf{caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)},
                "Cellular".takeIf{caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)},
                "VPN".takeIf{caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)}
            ).joinToString(", ").ifEmpty{"other"}
        }.getOrDefault("unknown")
        return listOf("Office Panel Kiosk $version",
            "Exported: ${java.time.OffsetDateTime.now()}",
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) / ${Build.MODEL}",
            "Network transport: $network",
            "Receiver running: ${KioskService.instance!=null}",
            "MQTT saved: enabled=${m.enabled}, endpoint=${if(m.host.isEmpty())"auto discovery" else "manual"}, port=${m.port}, tls=${m.tls}, preferred service set=${m.serviceName.isNotEmpty()}, credentials saved=${config.hasMqttCredentials}",
            "Configuration: setup complete=${config.setupComplete}, photo app selected=${config.photoPackage.isNotEmpty()}, dashboard configured=${config.dashboardConfigured}, PIN enabled=${config.hasPin}",
            "Screen: interactive=${pm.isInteractive}, desired on=${config.desired}, keep-awake=${KioskService.instance?.screenHoldActive==true}, brightness target=${config.brightness}%, adaptive requested=${config.autoBrightness}, adaptive actual=${DeviceBrightness.isAuto(this)}",
            "Dashboard care: pixel shift=${config.pixelShift}, watchdog=${config.dashboardWatchdog}",
            permissionText(),
            "", "Recent events (local time; up to ${SafeLog.LIMIT} entries)", SafeLog.text()).joinToString("\n")
    }
    private fun shareLogs(){
        runCatching{
            val uri=DiagnosticFileProvider.create(this,diagnosticText())
            val send=Intent(Intent.ACTION_SEND).apply{
                type="text/plain"
                putExtra(Intent.EXTRA_STREAM,uri)
                clipData=ClipData.newRawUri("Diagnostic log file",uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startPermission(Intent.createChooser(send,"Share diagnostic log file"))
        }.onFailure{
            Toast.makeText(this,"Could not create log file. Try Save log file.",Toast.LENGTH_LONG).show()
        }
    }
    private fun saveLogs(){
        pendingLogExport=diagnosticText()
        if(config.setupComplete)maintenance.begin(SystemClock.elapsedRealtime())
        permissionFlow=true;temporarilyUnlock()
        runCatching{
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain").putExtra(Intent.EXTRA_TITLE,DiagnosticFileProvider.filename()),23)
        }.onFailure{pendingLogExport=null;permissionFlow=false;Toast.makeText(this,"Could not open file picker",Toast.LENGTH_LONG).show()}
    }
    @Deprecated("Activity result used for Android document picker")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==24){
            if(resultCode==RESULT_OK && data!=null){
                val chosen=(data.clipData?.let{clip->(0 until minOf(clip.itemCount,200)).map{clip.getItemAt(it).uri}} ?: listOfNotNull(data.data)).distinct()
                val valid=chosen.filter{uri->uri.scheme=="content" && uri.toString().length<=4096 && runCatching{contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)}.isSuccess}.map{it.toString()}
                if(valid.isNotEmpty()){photoDraft=valid;photoSelectionChanged?.invoke()}
                else Toast.makeText(this,"No readable photos selected.",Toast.LENGTH_LONG).show()
            }
            return
        }
        if(requestCode!=23)return
        val report=pendingLogExport;pendingLogExport=null
        val uri=data?.data
        if(resultCode!=RESULT_OK || uri==null || report==null)return
        worker.execute{
            val saved=runCatching{contentResolver.openOutputStream(uri,"wt")?.use{it.write(report.toByteArray(Charsets.UTF_8))} ?: error("Unavailable")}.isSuccess
            runOnUiThread{Toast.makeText(this,if(saved)"Log file saved" else "Could not save log file",Toast.LENGTH_LONG).show()}
        }
    }
    private fun restoreStatusText():String=when{
        config.paused->"Kiosk paused — screen wake does not resume it."
        !config.configured->"Save your display configuration to activate kiosk."
        else->"Automatic restore on screen wake: enabled • ${KioskService.instance?.restoreStatus ?: "receiver not running"}"
    }
    private fun showSettings(first:Boolean,savedMessage:String=""){
        if(settings!=null || (keyguard.isKeyguardLocked && keyguard.isDeviceSecure))return
        resetCare()
        val scroll=SettingsScreen(this,first)
        var p=scroll.page("Overview",if(first)"Check for updates before connecting your tablet." else "Manage your kiosk and check the installed version.")
        root.addView(scroll,FrameLayout.LayoutParams(-1,-1));settings=scroll;syncDisplaySurface();immersive()
        if(!first)maintenance.begin(SystemClock.elapsedRealtime())
        handler.removeCallbacks(idleCheck);handler.post(idleCheck)
        addUpdateControls(p,scroll,first)
        restoreStatusView=note(p,restoreStatusText())
        val permissionSummary=note(p,"")
        button(p,"Open permission checklist"){scroll.select("Permissions")}
        if(!first){
            note(p,if(config.paused)"Kiosk paused. MQTT stays connected; screen and mode commands are suspended. Resume locally when ready." else "HA commands are paused while settings are open. Settings close after 5 minutes without touch.")
            button(p,if(config.paused)"Resume kiosk" else "Return to requested mode"){if(config.paused)resumeKiosk()else closeSettings()}
            button(p,"Exit Kiosk / Android Home"){exitKiosk()}
            button(p,"Open Android settings"){
                if(!config.paused){
                    if(!pauseControl())return@button
                    closeSettings();showSettings(false)
                }
                startPermission(Intent(Settings.ACTION_SETTINGS))
            }
            if(config.dashboardConfigured)button(p,"Reload dashboard"){
                // Stay paused if maintenance was selected; refresh the same WebView session.
                closeSettings()
                if(!reloadDashboard(!actualOn))Toast.makeText(this,"Dashboard is already loading",Toast.LENGTH_SHORT).show()
            }
        }
        p=scroll.page("Display","Configure the tablet, dashboard, and photo frame.")
        heading(p,"Tablet")
        val deviceName=field(p,"Device name",config.deviceName,"Office Panel or Photo Frame")
        val choices=listOf("" to "Not selected",LOCAL_PHOTOS to "Built-in photo frame (selected images)")+PhotoApps.available(this)
        photoDraft=config.localPhotos
        val selected=Spinner(this).apply{
            adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,choices.map{it.second})
            setSelection(choices.indexOfFirst{it.first==config.photoPackage}.coerceAtLeast(0))
            p.addView(this)
        }
        if(config.photoPackage.isNotEmpty() && choices.none{it.first==config.photoPackage})note(p,"Previously selected photo app is not installed or visible.")
        val photoCount=note(p,"Selected images: ${photoDraft.size}")
        photoSelectionChanged={photoCount.text="Selected images: ${photoDraft.size}";selected.setSelection(1)}
        button(p,"Choose images for built-in frame"){
            permissionFlow=true;temporarilyUnlock()
            runCatching{startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),24)}
                .onFailure{permissionFlow=false;Toast.makeText(this,"Could not open images.",Toast.LENGTH_LONG).show()}
        }
        note(p,"Choose an external slideshow app or up to 200 images for the built-in frame. External apps cannot be forced to appear over the Android lock screen.")
        val recoveryId=if(!config.hasMqttId)field(p,"Previous device ID (only if restoring an old installation)","","Optional 32-character ID")else null
        heading(p,"Dashboard")
        val url=field(p,"Home Assistant dashboard URL (optional for Photos)",config.url,"http://your-ha.local:8123/dashboard/office",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        note(p,"Leave blank for a photo-only tablet. Choose a photo app above, a dashboard URL, or both. HTTP is unencrypted; use HTTPS if supported.")
        val autoBrightness=toggle(p,"Automatic brightness (Android adaptive)",config.autoBrightness)
        note(p,"Uses Android’s ambient-light control when supported. System brightness permission is required. Manual HA brightness commands are ignored while automatic mode is enabled.")
        val brightLabel=note(p,"Brightness: ${config.brightness}%")
        val bright=SeekBar(this).apply{max=100;progress=config.brightness.coerceIn(0,100);p.addView(this)}
        bright.isEnabled=!autoBrightness.isChecked
        autoBrightness.setOnCheckedChangeListener{_,checked->bright.isEnabled=!checked}
        bright.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(seekBar:SeekBar?,progress:Int,fromUser:Boolean){brightLabel.text="Brightness: $progress%"}
            override fun onStartTrackingTouch(seekBar:SeekBar?){}
            override fun onStopTrackingTouch(seekBar:SeekBar?){}
        })
        heading(p,"Panel protection")
        val pixelShift=toggle(p,"Pixel shift every minute",config.pixelShift)
        note(p,"Moves the dashboard a few pixels to reduce static image persistence. Only while Panel is visible; Photos is unaffected. This does not guarantee burn-in prevention.")
        val watchdog=toggle(p,"Reconnect unresponsive dashboard",config.dashboardWatchdog)
        note(p,"Checks for a sustained Home Assistant disconnection, then reloads only when idle. Keeps the existing login. Does not refresh healthy pages.")
        p=scroll.page("Connections","MQTT receives Home Assistant commands; the web dashboard works independently.")
        heading(p,"Home Assistant MQTT")
        val mqttSaved=config.mqttSettings
        val mqttEnabled=toggle(p,"Enable MQTT control",mqttSaved.enabled)
        note(p,"Use the local IP of your MQTT broker (usually Home Assistant). Leave blank only to try automatic discovery.")
        val mqttHost=field(p,"Broker host (optional)",mqttSaved.host,"Automatic (mDNS / NSD)",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val mqttPort=field(p,"MQTT port",mqttSaved.port.toString(),"1883",InputType.TYPE_CLASS_NUMBER)
        val mqttName=field(p,"Preferred HA service name (optional)",mqttSaved.serviceName,"Automatically remember first unique instance")
        val mqttTls=toggle(p,"TLS encryption",mqttSaved.tls)
        val mqttSecurity=note(p,"")
        fun updateMqttSecurity(){
            mqttSecurity.text=if(mqttTls.isChecked)
                "TLS verifies the broker certificate and hostname. Use a trusted certificate and a matching manual hostname; do not disable validation."
            else "Unencrypted MQTT: credentials and commands are visible on the network. Automatic discovery does not authenticate the broker. Use only a trusted private LAN, unique credentials per tablet and topic ACLs; TLS is recommended when supported."
        }
        mqttTls.setOnCheckedChangeListener{_,_->updateMqttSecurity()};updateMqttSecurity()
        val mqttUser=field(p,"MQTT username (leave both credentials blank to keep)","","Dedicated account",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val mqttPassword=field(p,"MQTT password","","Password",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        note(p,if(config.hasMqttCredentials)"Encrypted MQTT credentials saved" else "No MQTT credentials saved")
        heading(p,"Connection status")
        mqttStatusView=note(p,mqttStatus())
        val testResult=note(p,"Test uses the entered values (or saved credentials if both fields are blank). No HA commands are sent.")
        lateinit var test:Button
        test=button(p,"Test MQTT connection"){
            if(probeBusy){testResult.text="A connection test is already running.";return@button}
            val draft=MqttSettings(true,mqttHost.text.toString().trim(),mqttPort.text.toString().trim().toIntOrNull() ?: 0,
                mqttTls.isChecked,mqttName.text.toString().trim())
            val user=mqttUser.text.toString()
            val password=mqttPassword.text.toString()
            val entered=user.isNotEmpty() || password.isNotEmpty()
            if(!draft.valid()){testResult.text="Invalid broker host/port or TLS requires a manual host.";return@button}
            if((entered && !MqttSettings.credentialsValid(user,password)) || (!entered && !config.hasMqttCredentials)){
                testResult.text="Enter both MQTT username and password (or use saved credentials).";return@button
            }
            probeBusy=true;test.isEnabled=false;testResult.text="Testing broker discovery, network and authentication…"
            SafeLog.add("MQTT test started: ${if(draft.host.isBlank())"auto discovery" else "manual host"}; port=${draft.port}; tls=${draft.tls}; credentials=${if(entered)"entered" else "saved"}")
            probeWorker.execute{
                val testStarted=SystemClock.elapsedRealtime()
                val code=try{
                    val uri=resolveMqttUri(applicationContext,draft)
                    SafeLog.add("MQTT test endpoint resolved in ${SystemClock.elapsedRealtime()-testStarted} ms; testing broker login")
                    val credentials=if(entered)MqttCredentials(user,password.toCharArray()) else
                        runCatching{config.mqttCredentials()}.getOrElse{throw MqttFailure("credentials_unavailable")}
                    credentials.use{MqttDiagnostics.probe(BrokerConnection(uri,it.user,it.password.copyOf()))}
                }catch(e:Exception){MqttDiagnostics.code(e)}
                SafeLog.add("MQTT test result: $code; elapsed_ms=${SystemClock.elapsedRealtime()-testStarted}")
                runOnUiThread{
                    probeBusy=false
                    if(settings!==scroll || leaving)return@runOnUiThread
                    test.isEnabled=true
                    testResult.setTextColor(if(code=="connected")SettingsStyle.accent else 0xffffbfad.toInt())
                    testResult.text=when(code){
                        "connected"->"Connected — broker accepted login. This does not test command/discovery topic permissions."
                        "authentication_failed"->"Login rejected — check MQTT username/password."
                        "broker_resolution_failed","ha_resolution_failed","ha_not_found","ha_instance_not_found","multiple_ha_instances","ha_resolution_timeout"->"Broker discovery/name lookup failed ($code). Try its local IP address."
                        "connection_timeout","connection_refused_or_unreachable","broker_unreachable"->"Broker unreachable ($code). Check Wi-Fi, broker address, port and Mosquitto."
                        "tls_failed"->"TLS certificate or connection failed. Check TLS configuration."
                        else->"Connection test failed: $code"
                    }
                }
            }
        }
        button(p,"Reconnect saved MQTT"){
            when{
                !config.configured || !config.mqttSettings.enabled->testResult.text="Save and enable MQTT first."
                !config.receiverNeeded->testResult.text="Receiver disabled. Enable MQTT and save first."
                KioskService.instance?.reconnectMqtt()==true->testResult.text="Reconnect requested with saved settings."
                KioskService.instance==null->{startControl();testResult.text="Requested receiver start. Watch status above."}
                else->testResult.text="Receiver is not ready. Try again."
            }
        }
        if(!first)button(p,"Copy MQTT device ID"){
            runCatching{copyText("Office Panel device ID",config.mqttId)}.onFailure{Toast.makeText(this,"Device ID unavailable",Toast.LENGTH_SHORT).show()}
        }
        p=scroll.page("Diagnostics","Optional local read-only status API and troubleshooting.")
        heading(p,"HTTP diagnostics (optional)")
        val httpEnabled=toggle(p,"Enable read-only HTTP status API",config.httpEnabled)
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
        heading(p,"Diagnostic logs")
        note(p,"Last ${SafeLog.LIMIT} local events are retained across ordinary app restarts. Share attaches a full text file. Export excludes credentials, addresses, tokens and device ID.")
        val log=note(p,SafeLog.text(25))
        button(p,"Refresh recent events"){log.text=SafeLog.text(25)}
        button(p,"Copy diagnostic logs"){copyText("Office Panel diagnostic logs",diagnosticText())}
        button(p,"Share diagnostic log file"){shareLogs()}
        button(p,"Save log file"){saveLogs()}
        p=scroll.page("Security","Choose whether a PIN is needed to access kiosk settings.")
        val showOverLock=toggle(p,"Show kiosk over Android lock screen",config.showOverLock)
        note(p,"Shows the dashboard or built-in photo frame above Android’s lock screen. Settings require Android unlock. External photo apps can be launched while locked, but only apps that support lock-screen display can appear there. After reboot, unlock Android once.")
        val protectLockedPanel=toggle(p,"Require Android unlock to interact with dashboard",config.protectLockedPanel)
        note(p,"Optional: when a secure Android lock screen is active, the dashboard remains visible but local touch and keyboard input are blocked. Tap to request Android unlock. MQTT remains active. Without this option, anyone holding the device can use the visible dashboard. This is local input protection, not Home Assistant read-only access.")
        val pinEnabled=toggle(p,"Require settings PIN",config.hasPin)
        note(p,"Turn off and save to remove the PIN. Anyone with physical access can then open settings and exit kiosk. This does not change Home Assistant login or MQTT credentials.")
        val pin=field(p,if(config.hasPin)"New PIN (leave blank to keep)" else "Create PIN (4–12 digits)","","",InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        val confirmPin=field(p,"Confirm new PIN","","",InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        fun syncPinFields(){pin.isEnabled=pinEnabled.isChecked;confirmPin.isEnabled=pinEnabled.isChecked}
        pinEnabled.setOnCheckedChangeListener{_,_->syncPinFields()};syncPinFields()
        if(!first){
            heading(p,"Access");note(p,"Open settings with five taps or a long press in the top-right corner. The five-second startup escape is also available.")
        }
        val result=note(scroll.footer,savedMessage).apply{setPadding(0,0,0,0);minHeight=0;if(savedMessage.isNotEmpty())setTextColor(SettingsStyle.accent)}
        lateinit var save:Button
        save=button(scroll.footer,"Save settings"){
            if(savePending)return@button
            val target=url.text.toString().trim();val newPort=port.text.toString().trim().toIntOrNull()
            val newPin=if(pinEnabled.isChecked)pin.text.toString() else "";val check=if(pinEnabled.isChecked)confirmPin.text.toString() else ""
            val r=config.refresh
            val photo=choices[selected.selectedItemPosition.coerceAtLeast(0)].first
            if(photo==LOCAL_PHOTOS && photoDraft.isEmpty()){scroll.select("Display");Toast.makeText(this,"Choose at least one image for the built-in frame.",Toast.LENGTH_LONG).show();return@button}
            if(!SettingsValidation.displayOk(target,photo)){
                scroll.select("Display");url.error=if(target.isEmpty())"Choose a photo app or enter a dashboard URL" else "Enter a valid HTTP(S) URL, or leave blank for Photos";return@button
            }
            if(!SettingsValidation.portOk(newPort)){scroll.select("Diagnostics");port.error="Use port 1024–65535";return@button}
            if(pinEnabled.isChecked && (!config.hasPin || newPin.isNotEmpty() || check.isNotEmpty()) && (!SettingsValidation.pinOk(newPin) || newPin!=check)){scroll.select("Security");pin.error="PINs must match (4–12 digits)";return@button}
            if(deviceName.text.toString().trim().isEmpty() || deviceName.text.toString().trim().length>64){scroll.select("Display");deviceName.error="Enter a name up to 64 characters";return@button}
            val restore=recoveryId?.text?.toString()?.trim() ?: ""
            if(restore.isNotEmpty() && !DeviceIdentity.valid(restore)){scroll.select("Display");recoveryId?.error="Use the previous 32-character device ID";return@button}
            val mqttDraft=MqttSettings(mqttEnabled.isChecked,mqttHost.text.toString().trim(),mqttPort.text.toString().trim().toIntOrNull() ?: 0,
                mqttTls.isChecked,mqttName.text.toString().trim())
            if(!mqttDraft.valid()){scroll.select("Connections");mqttPort.error="Check broker host and port; TLS requires manual host";return@button}
            val newMqttUser=mqttUser.text.toString();val newMqttPassword=mqttPassword.text.toString()
            val replaceMqtt=newMqttUser.isNotEmpty() || newMqttPassword.isNotEmpty()
            if((replaceMqtt && !MqttSettings.credentialsValid(newMqttUser,newMqttPassword)) ||
                (mqttDraft.enabled && !replaceMqtt && !config.hasMqttCredentials)){
                scroll.select("Connections");mqttPassword.error="Enter both dedicated MQTT username and password";return@button
            }
            val draft=SettingsDraft(target,newPort!!,r,bright.progress,false,httpEnabled.isChecked,mqttDraft,deviceName.text.toString().trim(),photo,restore,pinEnabled.isChecked,pixelShift.isChecked,watchdog.isChecked,autoBrightness.isChecked,showOverLock.isChecked,photoDraft,protectLockedPanel.isChecked)
            val oldUrl=config.url
            savePending=true;save.isEnabled=false;result.setTextColor(SettingsStyle.muted);result.text="Saving…"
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
                    if(settings!==scroll || leaving || !isInForeground)return@runOnUiThread
                    save.isEnabled=true
                    if(prepared.isFailure){result.text="Port, credential encryption or PIN unavailable. No settings changed.";return@runOnUiThread}
                    val (credential,encryptedMqtt)=prepared.getOrThrow()
                    val error=runCatching{
                        val service=KioskService.instance
                        if(service!=null)service.saveSettings(draft,credential,encryptedMqtt)
                        else if(config.save(draft,credential,encryptedMqtt))null else "Could not save settings."
                    }.getOrElse{"Could not save settings."}
                    if(error!=null){result.text=error;SafeLog.add("Settings save failed");return@runOnUiThread}
                    SafeLog.add("Settings saved: mode=${config.desiredMode.wire}; paused=${config.paused}; mqtt_enabled=${config.mqttSettings.enabled}; endpoint=${if(config.mqttSettings.host.isBlank())"auto" else "manual"}; port=${config.mqttSettings.port}; tls=${config.mqttSettings.tls}; credentials_replaced=$replaceMqtt")
                    // First setup becomes authenticated maintenance immediately after successful save.
                    maintenance.begin(SystemClock.elapsedRealtime())
                    pin.text.clear();confirmPin.text.clear();mqttUser.text.clear();mqttPassword.text.clear()
                    leaving=false
                    if(config.receiverNeeded)startControl() else runCatching{stopService(Intent(this,KioskService::class.java))}
                    if(Settings.System.canWrite(this))DeviceBrightness.applyMode(this,config.autoBrightness,config.brightness)?.let{SafeLog.add("Brightness setting: $it")}
                    applyBrightness()
                    if(oldUrl!=target){
                        // Isolate previous origin and callbacks while preserving the underlying cookie store.
                        clearLoadCallbacks();cancelRendererCheck()
                        CookieFlush.request()
                        web?.let{root.removeView(it);runCatching{it.stopLoading();it.destroy()}};web=null
                        recovery.invalidate();recovery.resetBackoff()
                        if(config.dashboardConfigured && config.desiredMode==DisplayMode.PANEL)loadDashboard()
                        else {dashboardDeferred=config.dashboardConfigured;showPhotoReady()}
                    }else if(config.dashboardConfigured && !dashboardLoaded && config.desiredMode==DisplayMode.PANEL)reloadDashboard(!actualOn)
                    else if(!config.dashboardConfigured)showPhotoReady()
                    // Rebuild from committed values without closing maintenance or requesting mode restore.
                    val page=scroll.selectedPage;val offset=scroll.scrollOffset()
                    root.removeView(scroll);settings=null;statusView=null;mqttStatusView=null;refreshPermissionCards=null;restoreStatusView=null
                    val stamp=java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
                    showSettings(false,"✓ Settings saved at $stamp")
                    (settings as? SettingsScreen)?.restorePage(page,offset)
                }
            }
        }
        p=scroll.page("Permissions","Android permissions make remote screen control and background switching possible.")
        val checks=mutableListOf<()->Boolean>()
        val updates=mutableListOf<()->Unit>()
        val summary=SettingsStyle.label(this,"",18f,SettingsStyle.text,true).also{p.addView(it)}
        val progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=6;progressTintList=android.content.res.ColorStateList.valueOf(SettingsStyle.accent);p.addView(this,LinearLayout.LayoutParams(-1,dp(12)))}
        fun permissionCard(title:String,why:String,granted:()->Boolean,action:()->Unit){
            checks.add(granted)
            val card=LinearLayout(this).apply{
                orientation=LinearLayout.VERTICAL
                background=SettingsStyle.shape(this@MainActivity,SettingsStyle.field,12,SettingsStyle.line)
                setPadding(dp(12),dp(9),dp(12),dp(9))
                p.addView(this,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)})
            }
            val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;card.addView(this)}
            row.addView(SettingsStyle.label(this,title,16f,SettingsStyle.text,true),LinearLayout.LayoutParams(0,-2,1f))
            val badge=SettingsStyle.label(this,"",13f,SettingsStyle.text,true).apply{setPadding(dp(10),dp(6),dp(10),dp(6));row.addView(this)}
            note(card,why)
            val control=button(card,"Grant permission"){action()}
            updates.add{
                val ok=runCatching{granted()}.getOrDefault(false)
                badge.text=if(ok)"✓ GRANTED" else "✗ MISSING"
                badge.setTextColor(if(ok)0xff8fe6bb.toInt() else 0xffffc2ba.toInt())
                badge.background=SettingsStyle.shape(this,if(ok)0xff20483a.toInt() else 0xff5b302e.toInt(),8)
                control.text=if(ok)"Granted" else "Grant permission"
                control.visibility=if(ok)View.GONE else View.VISIBLE
            }
        }
        permissionCard("Screen off","Device Admin: required for physical screen-off.",{dpm.isAdminActive(admin)}){
            startPermission(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN,admin).putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,"Required to turn the physical screen off."))
        }
        permissionCard("Screen wake & app switching","Allow display over other apps for Android 13+ background wake and switching.",{Settings.canDrawOverlays(this)}){
            startPermission(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName")))
        }
        permissionCard("Screen brightness","Allows Android adaptive or manual system brightness.",{Settings.System.canWrite(this)}){
            startPermission(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,Uri.parse("package:$packageName")))
        }
        permissionCard("Verify photo mode","Usage Access verifies which display app is active.",{ModeObserver(this).allowed()}){
            startPermission(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        permissionCard("Keep MQTT running","Exclude from battery optimization. Samsung may also require Never sleeping apps.",{pm.isIgnoringBatteryOptimizations(packageName)}){
            startPermission(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,Uri.parse("package:$packageName")))
        }
        if(Build.VERSION.SDK_INT>=33)permissionCard("Receiver notification","Shows the persistent receiver and provides quick access to settings.",{checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED}){
            permissionFlow=true;temporarilyUnlock()
            runCatching{requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),12)}.onFailure{permissionFlow=false;ensureLock()}
        }
        refreshPermissionCards={
            val count=checks.count{runCatching{it()}.getOrDefault(false)}
            summary.text="$count of ${checks.size} permissions granted"
            permissionSummary.text=if(count==checks.size)"Permissions: all ${checks.size} granted" else "Permissions: ${checks.size-count} missing • $count granted"
            permissionSummary.setTextColor(if(count==checks.size)SettingsStyle.accent else 0xffffc2ba.toInt())
            progress.max=checks.size;progress.progress=count
            updates.forEach{it()}
        }
        refreshPermissionCards?.invoke()
        note(p,"Device Owner is not required for everyday kiosk use. Android permissions are checked live; Samsung battery settings may require manual configuration.")
        if(first)return
        heading(p,"Screen test")
        note(p,"Test physical OFF then ON, even if kiosk is paused and the MQTT receiver is running. The saved HA screen target and pause state are unchanged. Keep the tablet nearby; if wake fails use the power button. A secure lock screen can still require manual unlock.")
        button(p,"Test screen off for 5 seconds, then on"){
            val s=KioskService.instance
            val issue=when{
                !dpm.isAdminActive(admin)->"Grant Device Admin (Screen off) before testing."
                Build.VERSION.SDK_INT>=33 && !owner && !Settings.canDrawOverlays(this)->"Grant Screen wake & app switching before testing."
                s==null->"Receiver not running. Enable MQTT and save, or resume kiosk before testing."
                else->null
            }
            if(issue!=null){result.text=issue;Toast.makeText(this,issue,Toast.LENGTH_LONG).show();return@button}
            if(s?.testScreen()!=true){Toast.makeText(this,"Screen command already running",Toast.LENGTH_SHORT).show();return@button}
            closeSettings()
        }
        heading(p,"Advanced device status")
        statusView=note(p,permissionText())
        if(owner && !config.managed && !config.paused)button(p,"Activate full Device Owner kiosk"){
            confirm("Activate kiosk?","This replaces Android Home and starts Lock Task. Verify recovery before using on a physical device.","Activate"){activateKiosk()}
        }
        button(p,"Release device (remove Device Admin / Owner)"){
            confirm("Release this device?","Stops local control, clears home preference and attempts Device Owner removal. HA login and app settings are kept.","Release"){releaseDevice()}
        }
    }
    private fun addUpdateControls(p:LinearLayout,scroll:View,first:Boolean){
        fun allowed()=UpdatePolicy.allowsLocalAction(
            firstSetup=first,
            setupComplete=config.setupComplete,
            authenticatedMaintenance=maintenance.active(SystemClock.elapsedRealtime()),
            activeScreen=settings===scroll && isInForeground && !leaving,
            savingSettings=savePending
        )
        heading(p,"App updates")
        val updater=AppUpdater(applicationContext)
        note(p,"Installed version: "+updater.versionLabel())
        val status=note(p,if(first)"You can update before setting up Home Assistant or creating a PIN. Installation needs your confirmation." else "Check GitHub for a signed stable release. Installation needs your confirmation.")
        var ready:UpdateResult.Ready?=null
        // A separate explicit install action; never launch the installer from a worker callback.
        val install=button(p,"Install update"){
            val candidate=ready ?: return@button
            if(!allowed())return@button
            if(!candidate.file.isFile){status.text="Download expired. Check for updates again.";return@button}
            if(!packageManager.canRequestPackageInstalls()){
                status.text="Allow installation from Office Panel Kiosk, then return and tap Install update again."
                startPermission(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")))
                return@button
            }
            val uri=Uri.parse("content://$packageName.updates/${candidate.file.name}")
            @Suppress("DEPRECATION")
            val intent=Intent(Intent.ACTION_INSTALL_PACKAGE).setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData=ClipData.newRawUri("Verified Office Panel Kiosk update",uri)
            if(config.setupComplete)maintenance.begin(SystemClock.elapsedRealtime())
            permissionFlow=true;temporarilyUnlock()
            status.text="Confirm the update in Android. If cancelled, you can try again."
            runCatching{startActivity(intent)}.onFailure{
                permissionFlow=false;ensureLock();status.text="Android installer unavailable. Check system settings."
            }
        }
        install.visibility=View.GONE
        lateinit var check:Button
        check=button(p,"Check for updates"){
            if(!allowed())return@button
            if(updateBusy){status.text="Another update check is finishing. Try again shortly.";return@button}
            ready?.file?.delete();ready=null;install.visibility=View.GONE
            updateBusy=true;check.isEnabled=false
            status.text="Checking GitHub and verifying the release…"
            updateWorker.execute{
                val result=runCatching{updater.check()}
                runOnUiThread{
                    updateBusy=false
                    if(!allowed()){
                        (result.getOrNull() as? UpdateResult.Ready)?.file?.delete()
                        if(settings===scroll) {check.isEnabled=true;status.text="Check interrupted. Try again."}
                        return@runOnUiThread
                    }
                    check.isEnabled=true
                    result.fold(onSuccess={value->
                        when(value){
                            is UpdateResult.Current -> status.text=value.message
                            is UpdateResult.Ready -> {
                                ready=value
                                status.text="Version ${value.version} (build ${value.code}) downloaded and verified. Ready to install."
                                install.visibility=View.VISIBLE
                            }
                        }
                    },onFailure={error->
                        status.text=if(error is UpdateProblem)error.message ?: "Update check failed." else
                            "Update check failed. Check your Internet connection or try again later."
                    })
                }
            }
        }
        p.removeView(install);p.addView(install)
    }
    private fun permissionText():String {
        val lock=getSystemService(ActivityManager::class.java).lockTaskModeState
        val webPackage=runCatching{WebView.getCurrentWebViewPackage()?.versionName}.getOrNull() ?: "Unavailable"
        return listOf(
            "Kiosk: "+if(config.paused)"Paused locally" else if(config.controlActive)"Active" else "Control disabled",
            "Dashboard: "+dashboardState,
            "Requested mode: "+config.desiredMode.wire,
            restoreStatusText(),
            "Background switching: "+if(Settings.canDrawOverlays(this))"Allowed" else "Missing",
            "Usage Access: "+if(ModeObserver(this).allowed())"Allowed" else "Missing",
            "System brightness: "+if(Settings.System.canWrite(this))"Allowed" else "Missing",

            "Device Owner: "+if(owner)"Active" else "Not active — full protection unavailable",
            "Device Admin (physical off): "+if(dpm.isAdminActive(admin))"Allowed" else "Missing",
            "Lock Task: "+when(lock){ActivityManager.LOCK_TASK_MODE_LOCKED->"Locked";ActivityManager.LOCK_TASK_MODE_PINNED->"Screen pinning only";else->"Not locked"},
            "Battery exemption: "+if(pm.isIgnoringBatteryOptimizations(packageName))"Allowed" else "Missing",
            "HTTP diagnostics: "+if(KioskService.instance?.isListening==true)"Listening (read-only)" else if(config.httpEnabled)"Not listening" else "Disabled",
            mqttStatus(),
            "Secure system lock: "+if(keyguard.isDeviceSecure)"Present — lock-screen display ${if(config.showOverLock)"enabled" else "disabled"}" else "None",
            "Notifications: "+if(getSystemService(NotificationManager::class.java).areNotificationsEnabled())"Allowed" else "Disabled",
            "Android WebView: $webPackage",
            "Settings timeout: ${maintenanceRemaining}s").joinToString("\n")
    }
    private fun closeSettings(){
        if(settings==null)return
        if(!config.setupComplete)return
        sensitiveDialog?.dismiss()
        settings?.let{root.removeView(it)};settings=null;statusView=null;mqttStatusView=null;refreshPermissionCards=null;restoreStatusView=null
        maintenance.end();photoSelectionChanged=null;handler.removeCallbacks(idleCheck)
        if(config.configured && config.managed && !leaving && isInForeground)ensureLock()
        if(recovery.phase==DashboardPhase.RETRY && actualOn)scheduleRetry(1000)
        syncDisplaySurface();immersive()
        if(!leaving && config.controlActive && !startup.blocksControl)KioskService.instance?.requestModeRestore()
    }
    private fun temporarilyUnlock(){ if(getSystemService(ActivityManager::class.java).lockTaskModeState!=ActivityManager.LOCK_TASK_MODE_NONE) runCatching { stopLockTask() } }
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
        if(owner && config.managed && config.controlActive && !startup.blocksControl && !settingsOpen && dpm.isLockTaskPermitted(packageName) && getSystemService(ActivityManager::class.java).lockTaskModeState==ActivityManager.LOCK_TASK_MODE_NONE)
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
