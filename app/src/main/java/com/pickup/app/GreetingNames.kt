package com.pickup.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.provider.ContactsContract
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.Locale

/**
 * Lets the user choose how auto replies greet specific people (for example "Shetty Sir").
 * Anyone without a greeting name simply gets a plain "Hello,".
 */
object GreetingNames {
    private data class Person(val number: String, val name: String) { val key: String get() = Store.key(number) }

    fun show(a: Activity) {
        if (a.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(a, "Allow Contacts permission in Setup first.", Toast.LENGTH_LONG).show()
            return
        }
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d + 0.5f).toInt()
        val people = linkedMapOf<String, Person>()
        try {
            a.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC")?.use { cur ->
                while (cur.moveToNext()) {
                    val p = Person(cur.getString(1).orEmpty().trim(), cur.getString(0).orEmpty().ifBlank { "Contact" })
                    if (p.key.isNotBlank() && !people.containsKey(p.key)) people[p.key] = p
                }
            }
        } catch (_: Exception) {
            Toast.makeText(a, "Could not read contacts.", Toast.LENGTH_LONG).show()
            return
        }
        val all = people.values.toList()
        val visible = mutableListOf<Person>()
        val panel = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(8)) }
        panel.addView(TextView(a).apply {
            text = "Auto replies say plain \"Hello,\" to everyone. Tap a contact to give them a greeting name such as \"Shetty Sir\". Contacts with a greeting name are listed first."
            textSize = 12f; setTextColor(Color.parseColor("#8E8E93")); setPadding(0, 0, 0, dp(8))
        })
        val search = EditText(a).apply { hint = "Search by contact name or number"; setSingleLine(true) }
        panel.addView(search)
        val list = ListView(a)
        panel.addView(list, LinearLayout.LayoutParams(-1, dp(380)))
        val adapter = object : BaseAdapter() {
            override fun getCount() = visible.size
            override fun getItem(i: Int) = visible[i]
            override fun getItemId(i: Int) = visible[i].key.hashCode().toLong()
            override fun getView(i: Int, v: View?, parent: ViewGroup): View {
                val p = visible[i]
                val row = (v as? LinearLayout) ?: LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(9), dp(6), dp(9))
                    addView(TextView(a).apply { id = android.R.id.text1; textSize = 14f; setTextColor(Color.parseColor("#1C1C1E")) })
                    addView(TextView(a).apply { id = android.R.id.text2; textSize = 12f })
                }
                row.findViewById<TextView>(android.R.id.text1).text = p.name
                val g = Store.greetingFor(a, p.number)
                val sub = row.findViewById<TextView>(android.R.id.text2)
                sub.text = if (g != null) "Greets as: $g" else p.number
                sub.setTextColor(if (g != null) Color.parseColor("#00796B") else Color.parseColor("#8E8E93"))
                return row
            }
        }
        list.adapter = adapter
        fun refresh() {
            val q = search.text.toString().trim().lowercase(Locale.ROOT)
            visible.clear()
            visible.addAll(all.filter { q.isBlank() || it.name.lowercase(Locale.ROOT).contains(q) || it.number.contains(q) }
                .sortedBy { if (Store.greetingFor(a, it.number) != null) 0 else 1 })
            adapter.notifyDataSetChanged()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { refresh() }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        })
        list.setOnItemClickListener { _, _, pos, _ ->
            val p = visible[pos]
            val input = EditText(a).apply {
                hint = "e.g. Shetty Sir"; setSingleLine(true)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
                setText(Store.greetingFor(a, p.number).orEmpty())
                setSelection(text.length)
            }
            val box = FrameLayout(a).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
            AlertDialog.Builder(a).setTitle("Greeting name for ${p.name}").setView(box)
                .setPositiveButton("Save") { _, _ ->
                    Store.setGreeting(a, p.number, input.text.toString())
                    refresh()
                }
                .setNeutralButton("Remove") { _, _ -> Store.removeGreeting(a, p.key); refresh() }
                .setNegativeButton("Cancel", null).show()
        }
        refresh()
        AlertDialog.Builder(a).setTitle("Greeting names").setView(panel)
            .setPositiveButton("Done", null).show()
    }
}
