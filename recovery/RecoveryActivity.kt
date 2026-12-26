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
        val failures=DeviceManagement.release(this)
        if(failures.isNotEmpty()){Toast.makeText(this,"Incomplete: "+failures.joinToString(),Toast.LENGTH_LONG).show();return}
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
