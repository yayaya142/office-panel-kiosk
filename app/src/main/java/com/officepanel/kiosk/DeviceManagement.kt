package com.officepanel.kiosk

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** Keep owner privileges if cleanup fails, so an authorized user can retry safely. */
object DeviceManagement {
    @Suppress("DEPRECATION")
    fun release(context:Context):List<String>{
        val config=Config(context)
        val d=context.getSystemService(DevicePolicyManager::class.java)
        val admin=ComponentName(context,KioskAdmin::class.java)
        val home=ComponentName(context.packageName,"${context.packageName}.KioskHome")
        val issues=mutableListOf<String>()
        fun step(label:String,fn:()->Unit){runCatching{fn()}.onFailure{issues.add(label)}}
        if(!config.suspendControl())issues.add("Save disabled state")
        step("Control service"){context.stopService(Intent(context,KioskService::class.java))}
        if(d.isDeviceOwnerApp(context.packageName)){
            step("Lock Task allowlist"){d.setLockTaskPackages(admin,emptyArray())}
            step("Home preference"){d.clearPackagePersistentPreferredActivities(admin,context.packageName)}
            step("Keyguard policy"){check(d.setKeyguardDisabled(admin,false))}
            step("Home alias"){context.packageManager.setComponentEnabledSetting(home,PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP)}
            if(issues.isEmpty())step("Device Owner removal"){d.clearDeviceOwnerApp(context.packageName);check(!d.isDeviceOwnerApp(context.packageName))}
            else issues.add("Owner retained for cleanup retry")
        }else step("Home alias"){context.packageManager.setComponentEnabledSetting(home,PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP)}
        if(!d.isDeviceOwnerApp(context.packageName) && d.isAdminActive(admin))step("Device Admin removal"){d.removeActiveAdmin(admin)}
        return issues
    }
}
