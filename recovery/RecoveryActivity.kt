package com.officepanel.kiosk

import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast

/** ONLY compiled into an explicitly requested, separately signed recovery build. */
class RecoveryActivity:Activity(){
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        AlertDialog.Builder(this).setTitle("Emergency kiosk recovery")
            .setMessage("Release management and return to Android Home? App data and HA login are retained.")
            .setNegativeButton("Cancel"){_,_->finish()}
            .setPositiveButton("Release"){_,_->release()}
            .setCancelable(false).show()
    }
    @Suppress("DEPRECATION") private fun release(){
        val d=getSystemService(DevicePolicyManager::class.java)
        val admin=ComponentName(this,KioskAdmin::class.java)
        val c=Config(this)
        c.managed=false; c.enabled=false; c.desired=true
        stopService(Intent(this,KioskService::class.java))
        val failures=mutableListOf<String>()
        fun step(name:String,fn:()->Unit){runCatching { fn() }.onFailure { failures.add(name) }}
        if(d.isDeviceOwnerApp(packageName)){
            step("Lock Task"){d.setLockTaskPackages(admin,emptyArray())}
            step("Home"){d.clearPackagePersistentPreferredActivities(admin,packageName)}
            step("Keyguard"){d.setKeyguardDisabled(admin,false)}
            step("Device Owner"){d.clearDeviceOwnerApp(packageName);check(!d.isDeviceOwnerApp(packageName))}
        }
        if(!d.isDeviceOwnerApp(packageName) && d.isAdminActive(admin))step("Device Admin"){d.removeActiveAdmin(admin)}
        step("Home alias"){packageManager.setComponentEnabledSetting(ComponentName(packageName,"$packageName.KioskHome"),PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP)}
        if(failures.isNotEmpty()){Toast.makeText(this,"Incomplete: "+failures.joinToString(),Toast.LENGTH_LONG).show();return}
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
