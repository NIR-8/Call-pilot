package com.pickup.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.*

/** Searchable contacts directory. Editing and creation are delegated to Android's secure contacts editor. */
class ContactDirectoryActivity : Activity() {
    private lateinit var search: EditText
    private lateinit var list: ListView
    private data class Entry(val id: Long, val name: String, val phone: String)
    private var entries = listOf<Entry>()
    private fun dp(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12)) }
        root.addView(TextView(this).apply { text = "Contacts"; textSize = 24f; setTypeface(null, 1) })
        search = EditText(this).apply { hint = "Search name or number"; setSingleLine(true) }
        root.addView(search)
        root.addView(Button(this).apply {
            text = "＋ Add contact"; isAllCaps = false
            setOnClickListener { startActivity(Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)) }
        })
        list = ListView(this)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        list.setOnItemClickListener { _, _, position, _ ->
            val e = entries[position]
            if (e.id >= 0) startActivity(Intent(Intent.ACTION_EDIT, Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, e.id.toString())))
            else if (e.phone.isNotBlank()) startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", e.phone, null)))
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            val e = entries.filter { it.name.lowercase().contains(search.text.toString().trim().lowercase()) || it.phone.contains(search.text.toString().trim()) }[position]
            if (e.id >= 0) android.app.AlertDialog.Builder(this).setTitle("Delete contact?")
                .setMessage("Delete ${e.name} using Android Contacts?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    try { startActivity(Intent(Intent.ACTION_DELETE, Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, e.id.toString()))) }
                    catch (_: Exception) { Toast.makeText(this, "Could not open contact deletion.", Toast.LENGTH_SHORT).show() }
                }.show()
            true
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { render(s?.toString().orEmpty()) }
            override fun afterTextChanged(s: Editable?) {}
        })
        setContentView(root)
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) load()
        else requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 61)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 61 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) load()
        else if (requestCode == 61) Toast.makeText(this, "Allow Contacts access to show your directory.", Toast.LENGTH_LONG).show()
    }

    private fun load() {
        val found = mutableListOf<Entry>()
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        try {
            contentResolver.query(uri, arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ), null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC")?.use { c ->
                while (c.moveToNext()) found.add(Entry(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty()))
            }
        } catch (_: SecurityException) {}
        entries = found.distinctBy { it.id to it.phone }
        render(search.text.toString())
    }

    private fun render(query: String) {
        val q = query.trim().lowercase()
        val filtered = entries.filter { it.name.lowercase().contains(q) || it.phone.contains(q) }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1,
            filtered.map { "${it.name}\n${it.phone}" })
        // Keep the displayed row and click target aligned after filtering.
        list.setOnItemClickListener { _, _, position, _ ->
            val e = filtered[position]
            if (e.id >= 0) startActivity(Intent(Intent.ACTION_EDIT, Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, e.id.toString())))
            else if (e.phone.isNotBlank()) startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", e.phone, null)))
        }
    }
}
