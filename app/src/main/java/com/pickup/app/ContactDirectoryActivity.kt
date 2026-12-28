package com.pickup.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Searchable contacts directory with fast call and message actions. */
class ContactDirectoryActivity : Activity() {
    private lateinit var search: EditText
    private lateinit var list: ListView
    private data class Entry(val id: Long, val name: String, val phone: String)
    private var entries = listOf<Entry>()
    private var visible = listOf<Entry>()
    private val ink=Color.rgb(28,28,30); private val muted=Color.rgb(142,142,147); private val teal=Color.rgb(0,122,255)
    private fun dp(v:Int)=(v*resources.displayMetrics.density+.5f).toInt()
    private fun surface(color:Int,radius:Int=16,stroke:Int=0)=GradientDrawable().apply{setColor(color);cornerRadius=dp(radius).toFloat();if(stroke!=0)setStroke(dp(1),stroke)}
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        window.statusBarColor=Color.rgb(242,242,247);window.navigationBarColor=Color.rgb(242,242,247)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(16),dp(18),dp(12));setBackgroundColor(Color.rgb(242,242,247))}
        val heading=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        heading.addView(TextView(this).apply{text="Contacts";textSize=28f;setTextColor(ink);setTypeface(null,Typeface.BOLD)},LinearLayout.LayoutParams(0,-2,1f))
        val add=ImageView(this).apply{setImageResource(android.R.drawable.ic_input_add);imageTintList=android.content.res.ColorStateList.valueOf(Color.WHITE);background=surface(teal,24);setPadding(dp(13),dp(13),dp(13),dp(13));contentDescription="Add contact";isClickable=true;setOnClickListener{showEditor(null)}}
        heading.addView(add,LinearLayout.LayoutParams(dp(48),dp(48)))
        root.addView(heading)
        root.addView(TextView(this).apply{text="Your people, one tap away";textSize=12f;setTextColor(muted)},LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(14)})
        search=EditText(this).apply{hint="Search name or number";setSingleLine(true);textSize=15f;setTextColor(ink);setHintTextColor(Color.rgb(142,142,147));background=surface(Color.WHITE,20,Color.rgb(229,229,234));setPadding(dp(16),dp(12),dp(16),dp(12))}
        root.addView(search,LinearLayout.LayoutParams(-1,dp(52)).apply{bottomMargin=dp(8)})
        list=ListView(this).apply{divider=null;dividerHeight=dp(7);setSelector(android.R.color.transparent)}
        val empty=TextView(this).apply{text="No contacts found. Add a contact to get started.";textSize=14f;setTextColor(muted);gravity=Gravity.CENTER;setPadding(dp(24),dp(24),dp(24),dp(24))}
        root.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        root.addView(empty,LinearLayout.LayoutParams(-1,0,1f))
        list.emptyView=empty
        list.setOnItemClickListener{_,_,position,_->showActions(visible[position])}
        search.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){render(s?.toString().orEmpty())}
            override fun afterTextChanged(s:Editable?){}
        })
        val dock=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;setPadding(dp(8),dp(7),dp(8),dp(7));background=surface(Color.WHITE,24,Color.rgb(229,229,234));elevation=dp(8).toFloat()}
        fun tab(icon:Int,title:String,selected:Boolean=false,click:()->Unit){
            val item=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER;isClickable=true;isFocusable=true;contentDescription=title;setOnClickListener{click()}}
            item.addView(ImageView(this).apply{setImageResource(icon);imageTintList=android.content.res.ColorStateList.valueOf(if(selected)teal else muted)},LinearLayout.LayoutParams(dp(24),dp(24)))
            item.addView(TextView(this).apply{text=title;textSize=10f;gravity=Gravity.CENTER;setTextColor(if(selected)teal else muted)})
            dock.addView(item,LinearLayout.LayoutParams(0,dp(48),1f))
        }
        tab(android.R.drawable.sym_action_call,"Phone"){startActivity(Intent(this,DialerActivity::class.java));finish()}
        tab(android.R.drawable.ic_dialog_email,"Messages"){startActivity(Intent(this,SmsAppActivity::class.java));finish()}
        tab(android.R.drawable.ic_menu_manage,"Profile"){startActivity(Intent(this,MainActivity::class.java).putExtra("show_profile",true));finish()}
        root.addView(dock,LinearLayout.LayoutParams(-1,dp(58)).apply{topMargin=dp(6)})
        setContentView(root)
        intent.getStringExtra("prefill_phone")?.takeIf { it.isNotBlank() }?.let {
            showEditor(null, intent.getStringExtra("prefill_name").orEmpty(), it)
        }
        if(checkSelfPermission(Manifest.permission.READ_CONTACTS)==PackageManager.PERMISSION_GRANTED)load()
        else requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS),61)
    }
    override fun onResume(){super.onResume();if(::search.isInitialized&&checkSelfPermission(Manifest.permission.READ_CONTACTS)==PackageManager.PERMISSION_GRANTED)load()}
    private fun showActions(e:Entry){
        val actions= arrayOf("Call","Send message","Edit contact","Delete contact")
        android.app.AlertDialog.Builder(this).setTitle(e.name).setItems(actions){_,which->
            when(which){
                0->if(e.phone.isNotBlank())startActivity(Intent(this,DialerActivity::class.java).putExtra("number",e.phone))
                1->if(e.phone.isNotBlank())startActivity(Intent(this,SmsAppActivity::class.java).putExtra("address",e.phone))
                2->showEditor(e)
                3->if(e.id>=0)android.app.AlertDialog.Builder(this).setTitle("Delete contact?").setMessage("This removes the contact from your device address book and may sync to its account.").setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->try{contentResolver.delete(ContactsContract.Contacts.CONTENT_URI,ContactsContract.Contacts._ID+"=?",arrayOf(e.id.toString()));load()}catch(ex:Exception){Toast.makeText(this,"Contact could not be deleted: "+ex.message,Toast.LENGTH_LONG).show()}}.show()
            }
        }.setNegativeButton("Cancel",null).show()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==61&&grantResults.firstOrNull()==PackageManager.PERMISSION_GRANTED)load()
        else if(requestCode==61) {
            Toast.makeText(this,"Contacts permission is off. Enable it in Android settings to view your address book.",Toast.LENGTH_LONG).show()
        }
    }

    /** Add or edit a contact directly in CallPilot; never hand the user to another editor app. */
    private fun showEditor(entry: Entry?, initialName: String = "", initialPhone: String = "") {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val name = EditText(this).apply { hint = "Name"; setSingleLine(true); setText(entry?.name ?: initialName) }
        val phone = EditText(this).apply { hint = "Phone number"; setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_PHONE; setText(entry?.phone ?: initialPhone) }
        box.addView(name)
        box.addView(phone)
        val dialog = android.app.AlertDialog.Builder(this).setTitle(if (entry == null) "New contact" else "Edit contact")
            .setView(box).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val displayName = name.text.toString().trim()
                val number = phone.text.toString().trim()
                if (displayName.isBlank() || number.isBlank()) {
                    Toast.makeText(this, "Enter both a name and phone number.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                try {
                    if (entry == null) {
                        val ops = ArrayList<ContentProviderOperation>()
                        ops.add(ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                            .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build())
                        ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                            .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, displayName).build())
                        ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                            .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                            .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE).build())
                        contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
                    } else {
                        val nameValues = ContentValues().apply {
                            put(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, displayName)
                        }
                        contentResolver.update(ContactsContract.Data.CONTENT_URI, nameValues,
                            ContactsContract.Data.CONTACT_ID+"=? AND "+ContactsContract.Data.MIMETYPE+"=?",
                            arrayOf(entry.id.toString(), ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE))
                        val phoneCursor = contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                            arrayOf(ContactsContract.Data._ID), ContactsContract.Data.CONTACT_ID+"=?",
                            arrayOf(entry.id.toString()), ContactsContract.CommonDataKinds.Phone.IS_PRIMARY+" DESC")
                        val phoneId = phoneCursor?.use { if (it.moveToFirst()) it.getLong(0) else -1L } ?: -1L
                        val phoneValues = ContentValues().apply { put(ContactsContract.CommonDataKinds.Phone.NUMBER, number) }
                        if (phoneId >= 0) contentResolver.update(ContactsContract.Data.CONTENT_URI, phoneValues,
                            ContactsContract.Data._ID+"=?", arrayOf(phoneId.toString()))
                        else {
                            val rawCursor = contentResolver.query(ContactsContract.RawContacts.CONTENT_URI,
                                arrayOf(ContactsContract.RawContacts._ID), ContactsContract.RawContacts.CONTACT_ID+"=?",
                                arrayOf(entry.id.toString()), null)
                            val rawId = rawCursor?.use { if (it.moveToFirst()) it.getLong(0) else -1L } ?: -1L
                            if (rawId >= 0) {
                                val values = ContentValues().apply {
                                    put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                                    put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                                    put(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                                    put(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                                }
                                contentResolver.insert(ContactsContract.Data.CONTENT_URI, values)
                            }
                        }
                    }
                    dialog.dismiss()
                    load()
                    Toast.makeText(this, "Contact saved.", Toast.LENGTH_SHORT).show()
                } catch (ex: Exception) {
                    Toast.makeText(this, "Contact could not be saved: "+ex.message, Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.show()
    }

    private fun load(){
        val found=mutableListOf<Entry>()
        try{contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,ContactsContract.CommonDataKinds.Phone.NUMBER
        ),null,null,ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME+" COLLATE NOCASE ASC")?.use{c->
            while(c.moveToNext())found.add(Entry(c.getLong(0),c.getString(1).orEmpty(),c.getString(2).orEmpty()))
        }}catch(_:SecurityException){}
        entries=found.distinctBy{it.id to it.phone};render(search.text.toString())
    }
    private fun render(query:String){
        val q=query.trim().lowercase()
        val digits=q.filter{it.isDigit()}
        visible=entries.filter{it.name.lowercase().contains(q)||(digits.isNotEmpty()&&it.phone.filter{ch->ch.isDigit()}.contains(digits))}
        list.adapter=object:BaseAdapter(){
            override fun getCount()=visible.size
            override fun getItem(position:Int)=visible[position]
            override fun getItemId(position:Int)=visible[position].id
            override fun getView(position:Int,convertView:View?,parent:ViewGroup):View{
                val e=visible[position]
                val row=LinearLayout(this@ContactDirectoryActivity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(12),dp(10),dp(12),dp(10));background=surface(Color.WHITE,16)}
                val avatar=TextView(this@ContactDirectoryActivity).apply{text=e.name.trim().firstOrNull()?.uppercase()?: "#";gravity=Gravity.CENTER;textSize=17f;setTextColor(teal);setTypeface(null,Typeface.BOLD);background=surface(Color.rgb(224,244,240),30)}
                row.addView(avatar,LinearLayout.LayoutParams(dp(42),dp(42)))
                val info=LinearLayout(this@ContactDirectoryActivity).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(11),0,0,0)}
                info.addView(TextView(this@ContactDirectoryActivity).apply{text=e.name;textSize=14f;setTextColor(ink);setTypeface(null,Typeface.BOLD)})
                info.addView(TextView(this@ContactDirectoryActivity).apply{text=e.phone;textSize=12f;setTextColor(muted)})
                row.addView(info,LinearLayout.LayoutParams(0,-2,1f))
                row.addView(TextView(this@ContactDirectoryActivity).apply{text="›";textSize=25f;setTextColor(teal)})
                return row
            }
        }
    }
}
