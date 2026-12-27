package com.officepanel.kiosk

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.util.concurrent.Executor

/** Selected read-only document URIs, never copied to shared storage. Decode off UI thread. */
internal class LocalSlideshow(private val activity:Activity,private val root:FrameLayout,private val executor:Executor){
    private val handler=Handler(Looper.getMainLooper())
    private val frame=FrameLayout(activity).apply{setBackgroundColor(Color.BLACK);visibility=View.GONE}
    private val image=ImageView(activity).apply{scaleType=ImageView.ScaleType.FIT_CENTER}
    private val message=TextView(activity).apply{gravity=Gravity.CENTER;setTextColor(Color.WHITE);textSize=18f}
    private var sources=emptyList<String>()
    private var active=false
    private var ready=false
    private var generation=0
    private var index=0
    private var bitmap:Bitmap?=null
    val visible get()=active && ready && frame.visibility==View.VISIBLE
    init{
        frame.addView(image,FrameLayout.LayoutParams(-1,-1))
        frame.addView(message,FrameLayout.LayoutParams(-1,-1))
        root.addView(frame,FrameLayout.LayoutParams(-1,-1))
    }
    fun start(uris:List<String>){
        if(active && sources==uris)return
        stop()
        sources=uris;active=true;index=0;frame.visibility=View.VISIBLE
        message.text="Loading photos…";message.visibility=View.VISIBLE
        if(sources.isEmpty()){message.text="No photos selected";return}
        next()
    }
    private fun next(){
        if(!active || sources.isEmpty())return
        val token=++generation
        val uri=Uri.parse(sources[index++ % sources.size])
        val maxW=activity.resources.displayMetrics.widthPixels.coerceIn(1,2560)
        val maxH=activity.resources.displayMetrics.heightPixels.coerceIn(1,2560)
        executor.execute{
            val decoded=runCatching{
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(activity.contentResolver,uri)){decoder,info,_->
                    val size=info.size
                    val scale=minOf(1f,maxW.toFloat()/size.width,maxH.toFloat()/size.height)
                    decoder.setTargetSize((size.width*scale).toInt().coerceAtLeast(1),(size.height*scale).toInt().coerceAtLeast(1))
                    decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            handler.post{
                if(!active || token!=generation){decoded?.recycle();return@post}
                if(decoded!=null){
                    image.setImageBitmap(decoded);bitmap?.recycle();bitmap=decoded;ready=true;message.visibility=View.GONE
                }else if(!ready){message.text="Photo unavailable. Choose readable images in settings.";message.visibility=View.VISIBLE;SafeLog.add("Built-in photo could not be decoded")}
                handler.postDelayed({next()},if(decoded==null)2500 else 15_000)
            }
        }
    }
    fun stop(){
        if(!active)return
        active=false;ready=false;generation++;handler.removeCallbacksAndMessages(null)
        frame.visibility=View.GONE;image.setImageDrawable(null);bitmap?.recycle();bitmap=null
    }
}
