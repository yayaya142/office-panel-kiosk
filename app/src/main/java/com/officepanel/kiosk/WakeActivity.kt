package com.officepanel.kiosk

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View

/** Internal short-lived screen wake surface, with no dashboard or sensitive content. */
class WakeActivity:Activity(){
    private val handler=Handler(Looper.getMainLooper())
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        if(!Config(this).controlActive && KioskService.instance?.localScreenTestActive!=true){finish();return}
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        setContentView(View(this).apply{setBackgroundColor(android.graphics.Color.BLACK)})
    }
    override fun onResume(){
        super.onResume()
        if(!Config(this).controlActive && KioskService.instance?.localScreenTestActive!=true){finish();return}
        val keyguard=getSystemService(KeyguardManager::class.java)
        if(keyguard.isKeyguardLocked && !keyguard.isDeviceSecure){
            runCatching{keyguard.requestDismissKeyguard(this,object:KeyguardManager.KeyguardDismissCallback(){
                override fun onDismissSucceeded(){SafeLog.add("Wake: non-secure keyguard dismissed")}
                override fun onDismissError(){SafeLog.add("Wake: non-secure keyguard dismissal failed")}
                override fun onDismissCancelled(){SafeLog.add("Wake: non-secure keyguard dismissal cancelled")}
            })}
        }
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            val on=getSystemService(PowerManager::class.java).isInteractive
            SafeLog.add("Wake activity: interactive=$on")
            setTurnScreenOn(false);setShowWhenLocked(false);finish()
            if(Config(this).controlActive)KioskService.instance?.requestModeRestore()
        },1800)
    }
    override fun onDestroy(){handler.removeCallbacksAndMessages(null);super.onDestroy()}
}
