package com.pickup.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.Manifest
import android.content.pm.PackageManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Native dial pad and recent-call entry point for Android's default dialer role. */
class DialerActivity : Activity() {
    private lateinit var number: EditText
    private fun dp(v:Int)=(v*resources.displayMetrics.density+.5f).toInt()
    private val ink = Color.rgb(28, 28, 30)
    private val muted = Color.rgb(142, 142, 147)
    private val teal = Color.rgb(0, 122, 255)
    private fun surface(color:Int, radius:Int=18, stroke:Int=0): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius=dp(radius).toFloat(); if(stroke!=0) setStroke(dp(1),stroke) }
    private fun label(text:String,size:Float,color:Int,bold:Boolean=false)=TextView(this).apply {
        this.text=text; textSize=size; setTextColor(color); if(bold) setTypeface(typeface,Typeface.BOLD)
    }
    private fun action(text:String, primary:Boolean=false, onClick:()->Unit)=TextView(this).apply {
        this.text=text; textSize=15f; gravity=Gravity.CENTER; setTypeface(typeface,Typeface.BOLD)
        setTextColor(if(primary) Color.WHITE else teal); background=surface(if(primary) teal else Color.WHITE,24,if(primary) 0 else Color.rgb(229,229,234))
        isClickable=true; isFocusable=true; setPadding(dp(18),dp(13),dp(18),dp(13)); setOnClickListener{onClick()}
    }
    private fun iconAction(iconRes:Int, description:String, onClick:()->Unit)=ImageView(this).apply {
        setImageResource(iconRes); imageTintList=android.content.res.ColorStateList.valueOf(teal)
        contentDescription=description; background=surface(Color.WHITE,24,Color.rgb(229,229,234))
        setPadding(dp(13),dp(13),dp(13),dp(13)); isClickable=true; isFocusable=true; setOnClickListener{onClick()}
    }
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        window.statusBarColor=Color.rgb(242,242,247); window.navigationBarColor=Color.rgb(242,242,247)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        number=EditText(this).apply {
            hint="Enter a name or number"; inputType=android.text.InputType.TYPE_CLASS_PHONE
            setSingleLine(true); textSize=27f; gravity=Gravity.CENTER
            setTextColor(ink); setHintTextColor(Color.rgb(142,142,147)); background=surface(Color.WHITE,20,Color.rgb(229,229,234))
            setPadding(dp(14),dp(10),dp(14),dp(10)); showSoftInputOnFocus=true
        }
        intent.data?.schemeSpecificPart?.let{number.setText(it)}
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(16),dp(18),dp(12));setBackgroundColor(Color.rgb(242,242,247))}
        val header=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        header.addView(LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}.also{
            it.addView(label("Phone",27f,ink,true)); it.addView(label("Calls, recents and dialpad",12f,muted))
        },LinearLayout.LayoutParams(0,-2,1f))
        header.addView(iconAction(android.R.drawable.ic_menu_myplaces,"Open contacts"){openContacts()},LinearLayout.LayoutParams(dp(48),dp(48)))
        root.addView(header)
        root.addView(number,LinearLayout.LayoutParams(-1,dp(68)).apply{topMargin=dp(18);bottomMargin=dp(12)})
        val controls=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        controls.addView(iconAction(android.R.drawable.ic_menu_close_clear_cancel,"Clear number"){number.text.clear()},LinearLayout.LayoutParams(dp(46),dp(46)).apply{rightMargin=dp(8)})
        controls.addView(iconAction(android.R.drawable.ic_input_delete,"Delete last digit"){if(number.text.isNotEmpty()) number.text.delete(number.text.length-1,number.text.length)},LinearLayout.LayoutParams(dp(46),dp(46)))
        root.addView(controls)
        val grid=GridLayout(this).apply{columnCount=3;useDefaultMargins=false}
        val keys=listOf("1","2","3","4","5","6","7","8","9","*","0","#")
        keys.forEach{digit->
            val key=TextView(this).apply{
                text=digit;gravity=Gravity.CENTER;textSize=25f;setTextColor(ink);background=surface(Color.WHITE,18,Color.rgb(228,236,236))
                isClickable=true;isFocusable=true;setOnClickListener{number.append(digit)}
            }
            grid.addView(key,GridLayout.LayoutParams().apply{width=0;height=dp(54);columnSpec=GridLayout.spec(GridLayout.UNDEFINED,1f);setMargins(dp(4),dp(4),dp(4),dp(4))})
        }
        root.addView(grid,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
        val callButton=ImageView(this).apply {
            setImageResource(android.R.drawable.sym_action_call)
            imageTintList=android.content.res.ColorStateList.valueOf(Color.WHITE)
            background=GradientDrawable().apply{shape=GradientDrawable.OVAL;setColor(Color.rgb(48,190,105))}
            setPadding(dp(17),dp(17),dp(17),dp(17)); contentDescription="Place call"
            isClickable=true; isFocusable=true; setOnClickListener{placeCall()}
        }
        root.addView(callButton,LinearLayout.LayoutParams(dp(64),dp(64)).apply{gravity=Gravity.CENTER_HORIZONTAL;topMargin=dp(12)})
        root.addView(label("RECENT CALLS",11f,muted,true).apply{letterSpacing=.12f},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(18);bottomMargin=dp(5)})
        val recents=ListView(this).apply{divider=null;dividerHeight=0;setSelector(android.R.color.transparent)}
        root.addView(recents,LinearLayout.LayoutParams(-1,0,1f))
        val rows=loadRecents()
        recents.adapter=object:BaseAdapter(){
            override fun getCount()=rows.size
            override fun getItem(position:Int)=rows[position]
            override fun getItemId(position:Int)=position.toLong()
            override fun getView(position:Int,convertView:View?,parent:ViewGroup):View{
                val row=LinearLayout(this@DialerActivity).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(12),dp(9),dp(12),dp(9));background=surface(Color.WHITE,14)}
                val info=LinearLayout(this@DialerActivity).apply{orientation=LinearLayout.VERTICAL}
                info.addView(label(rows[position].second,14f,ink,true));info.addView(label(rows[position].first,12f,muted))
                row.addView(info,LinearLayout.LayoutParams(0,-2,1f));row.addView(iconAction(android.R.drawable.sym_action_call,"Call ${rows[position].second}"){number.setText(rows[position].first);placeCall()},LinearLayout.LayoutParams(dp(40),dp(40)))
                return row
            }
        }
        recents.setOnItemClickListener{_,_,p,_->number.setText(rows[p].first);number.setSelection(number.text.length)}
        if(rows.isEmpty()) root.addView(label("Your recent calls will appear here.",12f,muted))
        val dock = LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER
            setPadding(dp(8),dp(7),dp(8),dp(7)); background=surface(Color.WHITE,24,Color.rgb(229,229,234)); elevation=dp(8).toFloat()
        }
        fun tab(icon:Int,title:String,selected:Boolean=false,click:()->Unit) {
            val item=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; isClickable=true; isFocusable=true; contentDescription=title; setOnClickListener{click()} }
            item.addView(ImageView(this).apply { setImageResource(icon); imageTintList=android.content.res.ColorStateList.valueOf(if(selected) teal else muted) },LinearLayout.LayoutParams(dp(25),dp(25)))
            item.addView(label(title,10f,if(selected) teal else muted,selected),LinearLayout.LayoutParams(-2,-2))
            dock.addView(item,LinearLayout.LayoutParams(0,dp(48),1f))
        }
        tab(android.R.drawable.sym_action_call,"Phone",true) {}
        tab(android.R.drawable.ic_dialog_email,"Messages") { startActivity(Intent(this,SmsAppActivity::class.java)); finish() }
        tab(android.R.drawable.ic_menu_manage,"Profile") { startActivity(Intent(this,MainActivity::class.java).putExtra("show_profile",true)); finish() }
        root.addView(dock,LinearLayout.LayoutParams(-1,dp(58)).apply{topMargin=dp(6)})
        setContentView(root)
    }
    private fun placeCall(){
        val n=number.text.toString().trim()
        if(n.none{it.isDigit()}){Toast.makeText(this,"Enter a valid number.",Toast.LENGTH_SHORT).show();return}
        try{
            if(checkSelfPermission(Manifest.permission.CALL_PHONE)==PackageManager.PERMISSION_GRANTED) startActivity(Intent(Intent.ACTION_CALL,Uri.fromParts("tel",n,null)))
            else { pendingNumber=n; requestPermissions(arrayOf(Manifest.permission.CALL_PHONE),91) }
        }catch(e:Exception){Toast.makeText(this,"Could not start call: ${e.message}",Toast.LENGTH_LONG).show()}
    }
    private var pendingNumber:String?=null
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==91 && grantResults.firstOrNull()==PackageManager.PERMISSION_GRANTED) pendingNumber?.let{startActivity(Intent(Intent.ACTION_CALL,Uri.fromParts("tel",it,null)))}
        pendingNumber=null
    }
    private fun openContacts(){try{startActivity(Intent(this,ContactDirectoryActivity::class.java))}catch(e:Exception){Toast.makeText(this,"Could not open contacts: ${e.message}",Toast.LENGTH_SHORT).show()}}
    private fun loadRecents():List<Pair<String,String>>{
        val out=mutableListOf<Pair<String,String>>()
        if(checkSelfPermission(Manifest.permission.READ_CALL_LOG)!=PackageManager.PERMISSION_GRANTED)return out
        try{contentResolver.query(CallLog.Calls.CONTENT_URI,arrayOf(CallLog.Calls.NUMBER,CallLog.Calls.CACHED_NAME,CallLog.Calls.DATE),null,null,CallLog.Calls.DATE+" DESC")?.use{c->
            while(c.moveToNext()&&out.size<20){val n=c.getString(0).orEmpty();if(n.isNotBlank())out.add(n to (c.getString(1).orEmpty().ifBlank{"Unknown"}))}
        }}catch(_:Exception){}
        return out
    }
}
