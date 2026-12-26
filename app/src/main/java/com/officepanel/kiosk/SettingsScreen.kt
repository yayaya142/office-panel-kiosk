package com.officepanel.kiosk

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*

/** Native two-pane tablet settings; all drafts remain mounted until Save. */
internal object SettingsStyle {
    val background=0xff101720.toInt()
    val surface=0xff192530.toInt()
    val field=0xff101b25.toInt()
    val line=0xff304452.toInt()
    val accent=0xff83e1cc.toInt()
    val text=0xffeff6f8.toInt()
    val muted=0xffafc3ce.toInt()
    fun dp(c:Context,n:Int)=(n*c.resources.displayMetrics.density).toInt()
    fun shape(c:Context,color:Int,r:Int=12,stroke:Int?=null)=GradientDrawable().apply{
        setColor(color);cornerRadius=dp(c,r).toFloat()
        stroke?.let{setStroke(dp(c,1),it)}
    }
    fun label(c:Context,value:String,size:Float=15f,color:Int=text,bold:Boolean=false)=TextView(c).apply{
        text=value;textSize=size;setTextColor(color)
        if(bold)typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    fun button(c:Context,v:Button,primary:Boolean=false){
        v.isAllCaps=false;v.textSize=15f;v.minHeight=dp(c,48);v.minimumHeight=dp(c,48)
        v.setTextColor(if(primary)background else text)
        v.backgroundTintList=null
        v.background=shape(c,if(primary)accent else 0xff253744.toInt(),10,if(primary)null else line)
        v.setPadding(dp(c,14),dp(c,8),dp(c,14),dp(c,8))
        v.layoutParams=LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(c,8)}
    }
}
internal class SettingsScreen(c:Context, first:Boolean):LinearLayout(c){
    private val rail=LinearLayout(c).apply{orientation=VERTICAL;setPadding(d(12),d(12),d(12),d(12))}
    private val pages=FrameLayout(c)
    val footer=LinearLayout(c).apply{orientation=VERTICAL;setPadding(d(20),d(8),d(20),d(12));setBackgroundColor(SettingsStyle.surface)}
    var selectedPage="Overview";private set
    fun scrollOffset()=tabs[selectedPage]?.first?.scrollY ?: 0
    fun restorePage(name:String,offset:Int){
        if(name !in tabs)return
        select(name);tabs[name]?.first?.post{tabs[name]?.first?.scrollTo(0,offset)}
    }
    private val tabs=linkedMapOf<String,Pair<ScrollView,TextView>>()
    private fun d(n:Int)=SettingsStyle.dp(context,n)
    init{
        orientation=VERTICAL;setBackgroundColor(SettingsStyle.background)
        val header=LinearLayout(c).apply{
            orientation=HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(d(20),d(12),d(20),d(12));setBackgroundColor(SettingsStyle.surface)
            val title=LinearLayout(c).apply{orientation=VERTICAL}
            title.addView(SettingsStyle.label(c,"Office Panel",23f,SettingsStyle.text,true))
            title.addView(SettingsStyle.label(c,if(first)"First setup" else "Device settings",13f,SettingsStyle.muted))
            addView(title,LayoutParams(0,-2,1f))
            addView(SettingsStyle.label(c,"KIOSK",12f,SettingsStyle.accent,true))
        }
        addView(header,LayoutParams(-1,-2))
        val body=LinearLayout(c).apply{orientation=HORIZONTAL}
        val navScroll=ScrollView(c).apply{isFillViewport=true;addView(rail);setBackgroundColor(0xff14202a.toInt())}
        body.addView(navScroll,LayoutParams(d(185),-1))
        body.addView(LinearLayout(c).apply{
            orientation=VERTICAL;addView(pages,LayoutParams(-1,0,1f));addView(footer,LayoutParams(-1,-2))
        },LayoutParams(0,-1,1f))
        addView(body,LayoutParams(-1,0,1f))
    }
    fun page(name:String,description:String):LinearLayout{
        val sc=ScrollView(context).apply{isFillViewport=false;visibility=View.GONE}
        val wrapper=LinearLayout(context).apply{orientation=VERTICAL;setPadding(d(20),d(16),d(20),d(22))}
        wrapper.addView(SettingsStyle.label(context,name,25f,SettingsStyle.text,true))
        wrapper.addView(SettingsStyle.label(context,description,14f,SettingsStyle.muted).apply{setPadding(0,d(5),0,d(15))})
        val card=LinearLayout(context).apply{
            orientation=VERTICAL;setPadding(d(16),d(12),d(16),d(16));background=SettingsStyle.shape(context,SettingsStyle.surface,16,SettingsStyle.line)
        }
        wrapper.addView(card,LayoutParams(-1,-2));sc.addView(wrapper)
        pages.addView(sc,FrameLayout.LayoutParams(-1,-1))
        val nav=SettingsStyle.label(context,name,15f,SettingsStyle.muted,true).apply{
            gravity=Gravity.CENTER_VERTICAL;minHeight=d(48);setPadding(d(12),d(8),d(8),d(8));isClickable=true
            setOnClickListener{select(name)}
        }
        rail.addView(nav,LayoutParams(-1,-2).apply{bottomMargin=d(5)})
        tabs[name]=sc to nav
        if(tabs.size==1)select(name)
        return card
    }
    fun select(name:String){
        if(name !in tabs)return
        selectedPage=name
        tabs.forEach{(key,pair)->
            val active=key==name
            pair.first.visibility=if(active)View.VISIBLE else View.GONE
            pair.second.background=SettingsStyle.shape(context,if(active)0xff294b4a.toInt() else Color.TRANSPARENT,10)
            pair.second.setTextColor(if(active)SettingsStyle.accent else SettingsStyle.muted)
            pair.second.isSelected=active
        }
    }
}
