package com.pickup.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.view.Gravity
import android.view.View
import android.widget.*
import android.Manifest
import android.content.pm.PackageManager

/** Native dial pad and recent-call entry point for Android's default dialer role. */
class DialerActivity : Activity() {
    private lateinit var number: EditText
    private fun dp(v:Int)=(v*resources.displayMetrics.density+.5f).toInt()
    private fun btn(t:String, f:()->Unit)=Button(this).apply{text=t;isAllCaps=false;setOnClickListener{f()}}
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        number=EditText(this).apply{hint="Enter number";inputType=android.text.InputType.TYPE_CLASS_PHONE;setSingleLine(true);textSize=24f}
        intent.data?.schemeSpecificPart?.let{number.setText(it)}
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(16))}
        root.addView(TextView(this).apply{text="Phone";textSize=24f;setTypeface(null,1)})
        root.addView(number,LinearLayout.LayoutParams(-1,dp(64)))
        val grid=GridLayout(this).apply{columnCount=3}
        listOf("1","2","3","4","5","6","7","8","9","*","0","#").forEach{digit->
            grid.addView(btn(digit){number.append(digit)},GridLayout.LayoutParams().apply{width=0;height=dp(54);columnSpec=GridLayout.spec(GridLayout.UNDEFINED,1f);setMargins(dp(3),dp(3),dp(3),dp(3))})
        }
        root.addView(grid)
        root.addView(btn("Call"){placeCall()})
        root.addView(btn("Contacts"){openContacts()})
        root.addView(TextView(this).apply{text="Recent calls";textSize=18f;setPadding(0,dp(12),0,dp(6))})
        val recents=ListView(this);root.addView(recents,LinearLayout.LayoutParams(-1,0,1f))
        val rows=loadRecents()
        recents.adapter=ArrayAdapter(this,android.R.layout.simple_list_item_2,android.R.id.text1,rows.map{"${it.first}\n${it.second}"})
        recents.setOnItemClickListener{_,_,p,_->number.setText(rows[p].first);number.setSelection(number.text.length)}
        setContentView(root)
    }
    private fun placeCall(){
        val n=number.text.toString().trim()
        if(n.none{it.isDigit()}){Toast.makeText(this,"Enter a valid number.",Toast.LENGTH_SHORT).show();return}
        try{
            if(checkSelfPermission(Manifest.permission.CALL_PHONE)==PackageManager.PERMISSION_GRANTED) startActivity(Intent(Intent.ACTION_CALL,Uri.fromParts("tel",n,null)))
            else requestPermissions(arrayOf(Manifest.permission.CALL_PHONE),91)
        }catch(e:Exception){Toast.makeText(this,"Could not start call: ${e.message}",Toast.LENGTH_LONG).show()}
    }
    private fun openContacts(){
        if(checkSelfPermission(Manifest.permission.READ_CONTACTS)!=PackageManager.PERMISSION_GRANTED){requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS),92);return}
        try{startActivity(Intent(Intent.ACTION_PICK,ContactsContract.CommonDataKinds.Phone.CONTENT_URI))}catch(_:Exception){Toast.makeText(this,"Contacts app is unavailable.",Toast.LENGTH_SHORT).show()}
    }
    private fun loadRecents():List<Pair<String,String>>{
        val out= mutableListOf<Pair<String,String>>()
        if(checkSelfPermission(Manifest.permission.READ_CALL_LOG)!=PackageManager.PERMISSION_GRANTED)return out
        try{contentResolver.query(CallLog.Calls.CONTENT_URI,arrayOf(CallLog.Calls.NUMBER,CallLog.Calls.CACHED_NAME,CallLog.Calls.DATE),null,null,CallLog.Calls.DATE+" DESC")?.use{c->
            while(c.moveToNext()&&out.size<50){val n=c.getString(0).orEmpty();if(n.isNotBlank())out.add(n to (c.getString(1).orEmpty().ifBlank{"Unknown"}))}
        }}catch(_:Exception){}
        return out
    }
}
