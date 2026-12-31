package com.pickup.app

import java.util.concurrent.Executors

import android.app.role.RoleManager
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import android.location.LocationManager
import android.location.LocationListener
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.ContactsContract
import android.os.BatteryManager
import android.os.Bundle
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sends call events to your private Firestore, end-to-end encrypted (PBKDF2 + AES-256-GCM, same scheme as the vault).
 * Only the phone-account can add entries; only the admin account can read them, and only your passphrase can decrypt them.
 */
object CloudLog {
    private const val API_KEY = "AIzaSyAF1nxXeZhz7LvWpQFTnFYNifuZII_R-mE"   // public Firebase web key (same as vault.html)
    private const val PROJECT = "onekey-5067d"
    private const val EMAIL = "phone@calls.nir8.in"
    private const val ITER = 600_000
    private val lock = Any()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "PickupCloudLog").apply { isDaemon = true } }
    @Volatile private var token = ""
    @Volatile private var tokenExp = 0L
    private val pollLock = Any()
    @Volatile private var lastGetCode = 0
    private var lastLive = 0L
    private var lastPruneAt = 0L
    private val pruneLock = Any()
    private fun setVaultState(context:Context,state:String) { Store.sp(context).edit().putString("vault_sync_state",state).apply() }
    fun vaultConnectionStatus(context:Context):String = Store.sp(context).getString("vault_sync_state",if(Store.sp(context).getBoolean("cloud_log",false)) "connected" else "disconnected") ?: "disconnected"

    private var lastDiagMsg = ""
    private var lastDiagAt = 0L
    private var lastDiagSent = ""

    private fun setDiag(c: Context, s: String) { Store.sp(c).edit().putString("cmd_diag", s).apply() }

    /** Writes a problem to the call log at most once an hour, so you can read it on the website. */
    private fun diag(c: Context, msg: String) {
        val now = System.currentTimeMillis()
        if (msg == lastDiagMsg && now - lastDiagAt < 3_600_000L) return
        lastDiagMsg = msg; lastDiagAt = now
        Store.log(c, msg)
    }
    private val skip = listOf("Listening error", "Heard:", "Test:", "Foreground mode", "Call watching", "No speech",
        "Voice command", "Screening error", "SMS to ", "Call answered or ended")

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

    // Wrap local authentication and log-encryption keys with a non-exportable Android Keystore key.
    private const val LOCAL_KEY_ALIAS = "pickup_cloudlog_local_v1"

    private fun localSecretKey(): SecretKey {
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(LOCAL_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                LOCAL_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun sealLocalSecret(value: String): Pair<String, String> {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, localSecretKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return b64(encrypted) to b64(cipher.iv)
    }

    // Migrate old plaintext SharedPreferences values once, then keep only Keystore-encrypted data.
    private fun loadLocalSecret(c: Context, name: String): String? {
        val sp = Store.sp(c)
        val encrypted = sp.getString("${name}_enc", "") ?: ""
        val iv = sp.getString("${name}_iv", "") ?: ""
        if (encrypted.isNotEmpty() && iv.isNotEmpty()) {
            return try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, localSecretKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
                String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
            } catch (e: Exception) { null }
        }
        val legacy = sp.getString(name, "") ?: ""
        if (legacy.isEmpty()) return null
        return try {
            val sealed = sealLocalSecret(legacy)
            sp.edit().putString("${name}_enc", sealed.first).putString("${name}_iv", sealed.second).remove(name).apply()
            legacy
        } catch (e: Exception) { null }
    }


    /** Sign in to the phone service with the administrator's OneVault credentials. */
    fun setupVault(c: Context, userId: String, password: String, phoneServicePassword: String, vaultEmail: String = "", done: (Boolean, String) -> Unit) {
        val app = c.applicationContext
        setVaultState(app,"syncing")
        Thread {
            try {
                val u = userId.trim().lowercase()
                require(u.isNotBlank()) { "Enter your Vault ID." }
                require(password.isNotEmpty()) { "Enter your Vault password." }
                // Preserve an already saved account email. Otherwise use the explicit
                // email entered by the user, or the legacy synthetic Vault-ID address.
                val savedVaultEmail = Store.sp(app).getString("cl_vault_email", "").orEmpty()
                var email = vaultEmail.trim().ifBlank { savedVaultEmail }.ifBlank { u + "@vault.nir8.invalid" }
                var authPw = ""
                var v2Password = ""
                var authVersion = 0
                var auth: JSONObject? = null
                for (version in listOf(2, 1)) {
                    val label = if (version == 1) "nir8-vault-auth:" else "nir8-vault-auth2:"
                    val iter = if (version == 1) 310000 else ITER
                    val spec = PBEKeySpec(password.toCharArray(), (label + u).toByteArray(Charsets.UTF_8), iter, 256)
                    val candidate = b64(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)
                    spec.clearPassword()
                    if (version == 2) v2Password = candidate
                    val result = authRequest(email, candidate)
                    if (result.first == 200) { auth = JSONObject(result.second); authPw = candidate; authVersion = version; break }
                    if (result.first !in listOf(400, 401)) throw IllegalStateException("Vault sign-in failed (HTTP " + result.first + ").")
                }
                if (auth == null) {
                    // Legacy Vault accounts may use the entered email with the original
                    // un-derived password. This keeps that login path available without
                    // embedding a personal address in the app.
                    val result = authRequest(email, password)
                    if (result.first == 200) { auth = JSONObject(result.second); authPw = password }
                }
                var signed = auth ?: throw IllegalArgumentException(
                    "Vault ID, email or password is incorrect. If this account previously used an email login, enter that email and try again."
                )
                if (authVersion == 1 && v2Password.isNotBlank()) {
                    val updateBody = JSONObject().put("idToken", signed.getString("idToken"))
                        .put("password", v2Password).put("returnSecureToken", true).toString()
                    val upgraded = post("https://identitytoolkit.googleapis.com/v1/accounts:update?key=" + API_KEY, updateBody, null)
                    if (upgraded.first == 200) { signed = JSONObject(upgraded.second); authPw = v2Password }
                }
                val oldKeyText = loadLocalSecret(app, "cl_key")
                val oldSalt = Store.sp(app).getString("cl_salt", "") ?: ""
                val saltBytes = ("nir8-pickup-log-v1:" + u).toByteArray(Charsets.UTF_8)
                val salt = b64(saltBytes)
                val spec = PBEKeySpec(password.toCharArray(), saltBytes, ITER, 256)
                val key = b64(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)
                spec.clearPassword()
                val newKey = Base64.decode(key, Base64.NO_WRAP)
                val bearer = signed.getString("idToken")
                if (oldKeyText != null && oldSalt.isNotBlank() && (oldKeyText != key || oldSalt != salt)) {
                    if (oldSalt != salt) {
                        migrateLegacyCallLogs(app, bearer, Base64.decode(oldKeyText, Base64.NO_WRAP), newKey, salt)
                    }
                    migrateQueuedCallLogs(app, Base64.decode(oldKeyText, Base64.NO_WRAP), newKey, salt)
                }
                val hasLocalLegacyKey = oldKeyText != null && oldSalt.isNotBlank()
                val (listCode, listBody) = get("https://firestore.googleapis.com/v1/projects/" + PROJECT + "/databases/(default)/documents/calllogs?pageSize=1", bearer)
                if (listCode != 200) throw IllegalStateException("Could not check existing encrypted call logs (HTTP " + listCode + ").")
                val hasExistingLogs = (JSONObject(listBody).optJSONArray("documents")?.length() ?: 0) > 0
                if (hasLocalLegacyKey || !hasExistingLogs) {
                    val uid = signed.getString("localId")
                    val markerName = "projects/" + PROJECT + "/databases/(default)/documents/users/" + uid + "/apps/pickup/settings/main"
                    val marker = JSONObject().put("name", markerName).put("fields", JSONObject()
                        .put("encryptionVersion", JSONObject().put("integerValue", "1"))
                        .put("callLogsMigrated", JSONObject().put("booleanValue", true))
                        .put("updatedAt", JSONObject().put("integerValue", System.currentTimeMillis().toString())))
                    val markerCode = commit(JSONArray().put(JSONObject().put("update", marker)), bearer)
                    // This marker is bookkeeping only. A stale Firestore rules deployment may
                    // deny this optional metadata path even when Vault sign-in and call-log
                    // access are valid. Do not block local key migration or connection on it.
                    if (markerCode !in listOf(200, 201) && markerCode != 403) {
                        throw IllegalStateException("Could not save the Pickup Vault migration status (HTTP " + markerCode + ").")
                    }
                }
                // The administrator token is used only for the one-time migration above.
                // Existing installations reuse the phone-service credential already stored
                // encrypted in Android Keystore. Never reuse the Vault admin credential.
                val effectivePhonePassword = phoneServicePassword.ifBlank { loadLocalSecret(app, "cl_pw").orEmpty() }
                require(effectivePhonePassword.isNotBlank()) {
                    "This installation has no saved phone-service link. Secure one-time service provisioning is required; the Vault admin password is never reused."
                }
                val phoneSigned = phoneServiceAccount(effectivePhonePassword)
                val sealedKey = sealLocalSecret(key)
                Store.sp(app).edit().putString("cl_salt", salt).putString("cl_key_enc", sealedKey.first)
                    .putString("cl_key_iv", sealedKey.second).remove("cl_key").apply()
                val sealedPassword = sealLocalSecret(effectivePhonePassword)
                Store.sp(app).edit().putString("cl_pw_enc", sealedPassword.first)
                    .putString("cl_pw_iv", sealedPassword.second).putString("cl_auth_email", EMAIL)
                    .putString("cl_vault_user", u).putString("cl_vault_email", email).putBoolean("cloud_log", true).apply()
                token = phoneSigned.getString("idToken")
                tokenExp = System.currentTimeMillis() + phoneSigned.optLong("expiresIn", 3600) * 1000L
                enqueue(app, "Call log connected to OneVault")
                val sent = flush(app)
                Heartbeat.schedule(app)
                heartbeat(app)
                setVaultState(app,if(sent) "synced" else "error")
                done(sent, if (sent) "CallPilot connected using its limited phone service account." else "Vault sign-in succeeded, but Firestore rejected the call-log test. Publish the latest NIR8/firestore.rules to the ONEKEY Firebase project.")
            } catch (e: Exception) { setVaultState(app,"error"); done(false, e.message ?: "Vault connection failed.") }
        }.start()
    }


    private fun decryptWithKey(key: ByteArray, data: String): String {
        val raw = Base64.decode(data, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        return String(cipher.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    }
    private fun encryptWithKey(key: ByteArray, plain: String): String {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return b64(iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }
    private fun migrateQueuedCallLogs(c: Context, oldKey: ByteArray, newKey: ByteArray, salt: String) {
        val sp = Store.sp(c)
        val old = (sp.getString("cl_queue", "") ?: "").split("\n").filter { it.isNotBlank() }
        val next = old.map { line ->
            val p = line.split("|")
            if (p.size != 3) line
            else p[0] + "|" + salt + "|" + encryptWithKey(newKey, decryptWithKey(oldKey, p[2]))
        }
        sp.edit().putString("cl_queue", next.joinToString("\n")).apply()
    }
    private fun migrateLegacyCallLogs(c: Context, bearer: String, oldKey: ByteArray, newKey: ByteArray, salt: String) {
        for (collectionName in listOf("calllogs", "commands")) {
            var page = ""
            do {
                val url = "https://firestore.googleapis.com/v1/projects/" + PROJECT + "/databases/(default)/documents/" + collectionName + "?pageSize=300" +
                    (if (page.isBlank()) "" else "&pageToken=" + java.net.URLEncoder.encode(page, "UTF-8"))
                val (code, body) = get(url, bearer)
                if (code != 200) throw IllegalStateException("Could not read old encrypted " + collectionName + " (HTTP " + code + ").")
                val result = JSONObject(body)
                val docs = result.optJSONArray("documents") ?: JSONArray()
                val writes = JSONArray()
                for (i in 0 until docs.length()) {
                    val d = docs.getJSONObject(i)
                    val fields = d.optJSONObject("fields") ?: continue
                    val oldSalt = fields.optJSONObject("salt")?.optString("stringValue", "") ?: ""
                    val data = fields.optJSONObject("data")?.optString("stringValue", "") ?: ""
                    if (data.isBlank() || oldSalt == salt) continue
                    val plain = decryptWithKey(oldKey, data)
                    val typed = JSONObject()
                    fields.optJSONObject("ts")?.let { typed.put("ts", it) }
                    typed.put("salt", JSONObject().put("stringValue", salt))
                    typed.put("data", JSONObject().put("stringValue", encryptWithKey(newKey, plain)))
                    writes.put(JSONObject().put("update", JSONObject().put("name", d.getString("name")).put("fields", typed)))
                }
                if (writes.length() > 0) {
                    val resultCode = commit(writes, bearer)
                    if (resultCode !in listOf(200, 201)) throw IllegalStateException("Could not re-encrypt old " + collectionName + " (HTTP " + resultCode + ").")
                }
                page = result.optString("nextPageToken", "")
            } while (page.isNotBlank())
        }
        val (statusCode, statusBody) = get("https://firestore.googleapis.com/v1/projects/" + PROJECT + "/databases/(default)/documents/status/phone", bearer)
        if (statusCode == 200) {
            val statusDoc = JSONObject(statusBody)
            val fields = statusDoc.optJSONObject("fields")
            val oldStatusSalt = fields?.optJSONObject("salt")?.optString("stringValue", "") ?: ""
            val statusData = fields?.optJSONObject("data")?.optString("stringValue", "") ?: ""
            if (statusData.isNotBlank() && oldStatusSalt != salt) {
                val plain = decryptWithKey(oldKey, statusData)
                val update = JSONObject().put("name", "projects/" + PROJECT + "/databases/(default)/documents/status/phone")
                    .put("fields", JSONObject()
                        .put("ts", fields?.optJSONObject("ts") ?: JSONObject().put("integerValue", System.currentTimeMillis().toString()))
                        .put("salt", JSONObject().put("stringValue", salt))
                        .put("data", JSONObject().put("stringValue", encryptWithKey(newKey, plain))))
                val rc = commit(JSONArray().put(JSONObject().put("update", update)), bearer)
                if (rc !in listOf(200, 201)) throw IllegalStateException("Could not migrate encrypted Pickup status.")
            }
        }
    }

    private fun authRequest(email: String, password: String): Pair<Int, String> {
        val body = JSONObject().put("email", email).put("password", password).put("returnSecureToken", true).toString()
        return post("https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=" + API_KEY, body, null)
    }
    /** Sign in with the separately provisioned, least-privilege phone identity. */
    private fun phoneServiceAccount(servicePassword: String): JSONObject {
        require(servicePassword.length >= 6) { "Enter the password for Firebase account phone@calls.nir8.in." }
        val result = authRequest(EMAIL, servicePassword)
        if (result.first == 200) return JSONObject(result.second)

        // Firebase Identity Toolkit returns a structured error code in the response body.
        // Preserve that diagnostic so users can distinguish a wrong password from a
        // missing/disabled account, a blocked provider, or an invalid API key.
        val firebaseCode = try {
            JSONObject(result.second).optJSONObject("error")?.optString("message", "")?.substringBefore(" : ")
                ?.takeIf { it.isNotBlank() } ?: "UNKNOWN_ERROR"
        } catch (_: Exception) { "UNKNOWN_ERROR" }
        val reason = when (firebaseCode) {
            "EMAIL_NOT_FOUND" -> "Firebase Authentication has no account named phone@calls.nir8.in."
            "INVALID_PASSWORD", "INVALID_LOGIN_CREDENTIALS" -> "The password for phone@calls.nir8.in is incorrect."
            "USER_DISABLED" -> "The Firebase account phone@calls.nir8.in is disabled."
            "OPERATION_NOT_ALLOWED" -> "Email/password sign-in is disabled for this Firebase project."
            "API_KEY_INVALID", "INVALID_API_KEY" -> "The Firebase API key configured in CallPilot is invalid."
            "INVALID_EMAIL" -> "The configured phone-service email address is invalid."
            "TOO_MANY_ATTEMPTS_TRY_LATER" -> "Firebase temporarily blocked sign-in attempts. Wait before retrying."
            else -> "Firebase returned $firebaseCode."
        }
        throw IllegalStateException("Phone service sign-in failed (HTTP " + result.first + "): " + reason + " CallPilot will not use your Vault admin password for background sync.")
    }

    // Legacy passphrase-as-Firebase-password setup removed. New connections must use setupVault().

    /** Sync a bounded address book snapshot once per day, encrypted with the Vault key. */
    private fun syncContacts(c: Context, tk: String) {
        if (!Store.flag(c, "cloud_contacts", false)) return
        if (c.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val now = System.currentTimeMillis()
        if (now - Store.sp(c).getLong("vault_contacts_sync_at", 0L) < 24L * 60L * 60L * 1000L) return
        try {
            val rows = JSONArray()
            val seen = HashSet<String>()
            c.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC")?.use { cur ->
                val ni = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val pi = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cur.moveToNext() && rows.length() < 1500) {
                    val name = cur.getString(ni).orEmpty().trim().take(120)
                    val number = cur.getString(pi).orEmpty().trim().take(80)
                    val key = number.filter { it.isDigit() }
                    if (name.isNotBlank() && key.length >= 5 && seen.add(key)) rows.put(JSONObject().put("name", name).put("number", number))
                }
            }
            val payload = JSONObject().put("time", now).put("contacts", rows)
            val encrypted = encryptJson(c, payload) ?: return
            // Firestore's document limit is 1 MiB. Keep the encrypted snapshot
            // below the 700 KB rule cap so large address books never cause a 403.
            if (encrypted.third.length > 700000) {
                diag(c, "Encrypted contact sync skipped: snapshot exceeds the safe 700 KB limit.")
                return
            }
            val document = JSONObject().put("name", "projects/$PROJECT/databases/(default)/documents/contacts/phone")
                .put("fields", JSONObject()
                    .put("ts", JSONObject().put("integerValue", encrypted.first))
                    .put("salt", JSONObject().put("stringValue", encrypted.second))
                    .put("data", JSONObject().put("stringValue", encrypted.third)))
            val result = commit(JSONArray().put(JSONObject().put("update", document)), tk)
            if (result in listOf(200, 201)) Store.sp(c).edit().putLong("vault_contacts_sync_at", now).apply()
            else diag(c, "Encrypted contact sync failed (HTTP $result; encrypted payload ${encrypted.third.length} chars).")
        } catch (_: Exception) { }
    }

    /** Store an incoming SMS encrypted for the authenticated Vault owner. */
    fun recordIncomingSms(c: Context, address: String, body: String, receivedAt: Long) {
        if (!Store.flag(c, "cloud_sms", false) || address.isBlank() || body.isBlank()) return
        val app = c.applicationContext
        io.execute {
            try {
                val tk = signIn(app) ?: return@execute
                val id = java.util.UUID.randomUUID().toString()
                val payload = JSONObject().put("id", id).put("direction", "in")
                    .put("address", address.take(80)).put("body", body.take(4000))
                    .put("time", receivedAt).put("state", "received")
                val encrypted = encryptJson(app, payload) ?: return@execute
                val fields = JSONObject().put("ts", JSONObject().put("integerValue", encrypted.first))
                    .put("salt", JSONObject().put("stringValue", encrypted.second))
                    .put("data", JSONObject().put("stringValue", encrypted.third))
                val request = JSONObject().put("fields", fields).toString()
                val (code, responseBody) = post("https://firestore.googleapis.com/v1/projects/$PROJECT/databases/(default)/documents/sms", request, tk)
                if (code !in listOf(200, 201)) {
                    // Keep the Firestore rejection reason (not the SMS payload) so permission
                    // and schema failures can be diagnosed from the app log.
                    val detail = try {
                        val error = JSONObject(responseBody).optJSONObject("error")
                        listOf(error?.optString("status").orEmpty(), error?.optString("message").orEmpty())
                            .filter { it.isNotBlank() && it != "null" }.joinToString(": ").take(220)
                    } catch (_: Exception) { "" }
                    diag(app, "Incoming SMS could not sync (HTTP $code)" + if (detail.isNotBlank()) ": $detail" else ".")
                }
            } catch (_: Exception) { }
        }
    }

    /** Archive an SMS submitted from the phone so the Vault inbox shows both directions. */
    fun recordOutgoingSms(c: Context, address: String, body: String, sentAt: Long) {
        if (!Store.flag(c, "cloud_sms", false) || address.isBlank() || body.isBlank()) return
        val app = c.applicationContext
        io.execute {
            try {
                val tk = signIn(app) ?: return@execute
                val payload = JSONObject().put("id", java.util.UUID.randomUUID().toString())
                    .put("direction", "out").put("address", address.take(80))
                    .put("body", body.take(4000)).put("time", sentAt).put("state", "queued")
                val encrypted = encryptJson(app, payload) ?: return@execute
                val fields = JSONObject().put("ts", JSONObject().put("integerValue", encrypted.first))
                    .put("salt", JSONObject().put("stringValue", encrypted.second))
                    .put("data", JSONObject().put("stringValue", encrypted.third))
                val request = JSONObject().put("fields", fields).toString()
                val (code, responseBody) = post("https://firestore.googleapis.com/v1/projects/$PROJECT/databases/(default)/documents/sms", request, tk)
                if (code !in listOf(200, 201)) {
                    val detail = try {
                        val error = JSONObject(responseBody).optJSONObject("error")
                        listOf(error?.optString("status").orEmpty(), error?.optString("message").orEmpty())
                            .filter { it.isNotBlank() && it != "null" }.joinToString(": ").take(220)
                    } catch (_: Exception) { "" }
                    diag(app, "Outgoing SMS archive failed (HTTP $code)" + if (detail.isNotBlank()) ": $detail" else ".")
                }
            } catch (_: Exception) { }
        }
    }

    /** Offline mode just ended: send everything that was kept on the phone. */
    fun sendQueued(c: Context) {
        if (!Store.flag(c, "cloud_log", false)) return
        val app = c.applicationContext
        io.execute { try { if (Net.usable(app)) flush(app) } catch (e: Exception) { } }
    }

    /** Called from Store.log for every event. Runs in the background; failed sends are kept and retried later. */
    fun push(c: Context, line: String) {
        if (!Store.flag(c, "cloud_log", false)) return
        if (skip.any { line.startsWith(it) }) return
        val app = c.applicationContext
        io.execute { try { enqueue(app, line); if (Net.usable(app)) flush(app) } catch (e: Exception) { } }
    }

    private fun encrypt(c: Context, line: String): Triple<String, String, String>? =
        encryptJson(c, JSONObject().put("t", System.currentTimeMillis()).put("l", line))

    private fun encryptJson(c: Context, obj: JSONObject): Triple<String, String, String>? {
        val sp = Store.sp(c)
        val ks = loadLocalSecret(c, "cl_key") ?: ""
        val salt = sp.getString("cl_salt", "") ?: ""
        if (ks.isEmpty() || salt.isEmpty()) return null
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.ENCRYPT_MODE, SecretKeySpec(Base64.decode(ks, Base64.NO_WRAP), "AES"), GCMParameterSpec(128, iv))
        val ts = System.currentTimeMillis()
        val ct = ci.doFinal(obj.toString().toByteArray(Charsets.UTF_8))
        return Triple(ts.toString(), salt, b64(iv + ct))
    }

    private fun decryptStr(c: Context, b64: String): String {
        val raw = Base64.decode(b64, Base64.NO_WRAP)
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        val keyText = loadLocalSecret(c, "cl_key") ?: throw IllegalStateException("Local encryption key unavailable")
        val key = Base64.decode(keyText, Base64.NO_WRAP)
        ci.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        return String(ci.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    }

    private fun enqueue(c: Context, line: String) {
        val e = encrypt(c, line) ?: return
        synchronized(lock) {
            val q = (Store.sp(c).getString("cl_queue", "") ?: "").split("\n").filter { it.isNotBlank() } + "${e.first}|${e.second}|${e.third}"
            Store.sp(c).edit().putString("cl_queue", q.takeLast(100).joinToString("\n")).apply()
        }
    }

    /** Sends everything waiting. Returns true when every entry was accepted. */
    private fun flush(c: Context): Boolean {
        synchronized(lock) {
            val q = (Store.sp(c).getString("cl_queue", "") ?: "").split("\n").filter { it.isNotBlank() }.toMutableList()
            if (q.isEmpty()) return true
            val tk = signIn(c) ?: return false
            var allOk = true
            while (q.isNotEmpty()) {
                val p = q.first().split("|")
                if (p.size != 3) { q.removeAt(0); continue }
                val body = JSONObject().put("fields", JSONObject()
                    .put("ts", JSONObject().put("integerValue", p[0]))
                    .put("salt", JSONObject().put("stringValue", p[1]))
                    .put("data", JSONObject().put("stringValue", p[2]))).toString()
                val (code, _) = post("https://firestore.googleapis.com/v1/projects/$PROJECT/databases/(default)/documents/calllogs", body, tk)
                if (code in 200..299) { q.removeAt(0); continue }
                allOk = false
                if (code == 401) synchronized(lock) { token = ""; tokenExp = 0L }
                // Preserve every failed entry, including 403/rules errors. A backend
                // misconfiguration must never silently erase the user's queued history.
                if (code != -1) diag(c, "Call-log sync deferred (HTTP $code); queued data retained for retry.")
                break
            }
            Store.sp(c).edit().putString("cl_queue", q.joinToString("\n")).apply()
            if(allOk) setVaultState(c,"synced") else setVaultState(c,"error")
            return allOk
        }
    }

    /** Every ~2 minutes (see Heartbeat): retry unsent logs, report phone status, run commands sent from the website. */
    fun heartbeat(c: Context) {
        if (!Net.usable(c)) return
        flush(c)
        val tk = signIn(c) ?: run { setVaultState(c,"error"); return }
        if(Store.sp(c).getString("vault_sync_state","")!="synced") setVaultState(c,"connected")
        trimOldLogs(c, tk)
        syncContacts(c, tk)
        sendStatus(c, tk)
        if (synchronized(pollLock) { pollCommands(c, tk) }) sendStatus(c, tk)
        applyPending(c)
    }

    /** "Go offline" from the website: switch only after the answer has been reported. */
    private fun applyPending(c: Context) {
        if (!Store.flag(c, "offline_pending", false)) return
        Store.sp(c).edit().putBoolean("offline_pending", false).apply()
        Net.set(c, true)
    }

/** Called every ~10 s by LiveService: runs website commands almost at once. False means the network or login failed, so the caller backs off. */
fun fastPoll(c: Context): Boolean {
    if (!Net.usable(c)) return false
    val tk = signIn(c) ?: run { setDiag(c, "login failed or no internet"); return false }
    lastGetCode = 0
    val applied = synchronized(pollLock) { pollCommands(c, tk) }
    val dg = Store.sp(c).getString("cmd_diag", "") ?: ""
    if (applied || dg != lastDiagSent) { lastDiagSent = dg; sendStatus(c, tk) }   // also report when the check result changes
    val now = System.currentTimeMillis()
    if (now - lastLive > 15 * 60_000L) { lastLive = now; flush(c); sendStatus(c, tk) }   // keeps "last seen" fresh without waiting for the alarm
    val okCode = lastGetCode == 200
    applyPending(c)
    return okCode
}

    private fun sendStatus(c: Context, tk: String) {
        val bi = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bi?.let {
            val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val sc = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (l >= 0 && sc > 0) l * 100 / sc else -1
        } ?: -1
        val st = bi?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val screening = try { c.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_SCREENING) } catch (e: Exception) { false }
        val queued = (Store.sp(c).getString("cl_queue", "") ?: "").split("\n").count { it.isNotBlank() }
        val hasLocationPermission = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasBackgroundLocationPermission = android.os.Build.VERSION.SDK_INT < 29 ||
            c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasTorchPermission = c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val locationManager = c.getSystemService(LocationManager::class.java)
        val locationEnabled = try { locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) || locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) } catch (_: Exception) { false }
        val deviceLocation: Location? = if (hasLocationPermission) try {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
                .mapNotNull { provider -> try { locationManager.getLastKnownLocation(provider) } catch (_: Exception) { null } }
                .maxByOrNull { it.time }
        } catch (_: Exception) { null } else null
        val savedLocationTime = Store.sp(c).getLong("remote_location_time", 0L)
        val savedLat = Store.sp(c).getString("remote_location_lat", null)?.toDoubleOrNull()
        val savedLon = Store.sp(c).getString("remote_location_lon", null)?.toDoubleOrNull()
        val useSavedLocation = savedLat != null && savedLon != null && savedLocationTime > (deviceLocation?.time ?: 0L)
        val lastLat = if (useSavedLocation) savedLat else deviceLocation?.latitude
        val lastLon = if (useSavedLocation) savedLon else deviceLocation?.longitude
        val lastLocationTime = if (useSavedLocation) savedLocationTime else (deviceLocation?.time ?: 0L)
        val torchOn = Store.sp(c).getBoolean("remote_torch_on", false)
        val batteryTempC = bi?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)?.takeIf { it >= 0 }?.div(10.0) ?: -1.0
        val networkLabel = try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            when {
                caps == null -> "Offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
                else -> "Connected"
            }
        } catch (_: Exception) { "Unknown" }
        val storage = try {
            val fs = StatFs(c.filesDir.absolutePath)
            val gib = 1024.0 * 1024.0 * 1024.0
            Pair(fs.availableBytes / gib, fs.totalBytes / gib)
        } catch (_: Exception) { Pair(-1.0, -1.0) }
        val obj = JSONObject().put("t", System.currentTimeMillis()).put("bat", level).put("chg", charging)
            .put("tempC", batteryTempC).put("net", networkLabel)
            .put("freeGb", storage.first).put("totalGb", storage.second)
            .put("busy", Store.busyUntil(c)).put("on", Store.flag(c, "enabled", true)).put("scr", screening)
            .put("q", queued).put("ver", Updater.installedName(c)).put("off", Net.offline(c) || Store.flag(c, "offline_pending", false)).put("rg", try { c.getSystemService(android.media.AudioManager::class.java).ringerMode } catch (e: Exception) { -1 }).put("sch", (1..5).firstOrNull { Store.flag(c, "s${it}_on", false) } ?: 0).put("live", Store.flag(c, "live_cmds", false)).put("pd", Store.sp(c).getString("cmd_diag", "") ?: "")
            .put("locPerm", hasLocationPermission).put("locBgPerm", hasBackgroundLocationPermission).put("locOn", locationEnabled)
            .put("torchPerm", hasTorchPermission).put("torch", torchOn)
            .put("lat", lastLat ?: JSONObject.NULL).put("lon", lastLon ?: JSONObject.NULL)
            .put("lt", lastLocationTime)
            .put("lc", Store.sp(c).getLong("cmd_last_t", 0L)).put("lcm", Store.sp(c).getString("cmd_last", "") ?: "")
            .put("cmdHistory", try { JSONArray(Store.sp(c).getString("cmd_history", "[]") ?: "[]") } catch (_: Exception) { JSONArray() })
        val schedules = JSONArray()
        for (i in 1..5) {
            schedules.put(JSONObject()
                .put("i", i)
                .put("on", Store.flag(c, "s${i}_on", false))
                .put("days", Store.sp(c).getInt("s${i}_days", 127))
                .put("start", Store.sp(c).getInt("s${i}_start", Store.defStart[i]))
                .put("end", Store.sp(c).getInt("s${i}_end", Store.defEnd[i]))
                .put("msg", (Store.sp(c).getString("s${i}_msg", "") ?: "").take(300)))
        }
        obj.put("schedules", schedules)
        val e = encryptJson(c, obj) ?: return
        val doc = JSONObject().put("name", "projects/$PROJECT/databases/(default)/documents/status/phone").put("fields", JSONObject()
            .put("ts", JSONObject().put("integerValue", e.first))
            .put("salt", JSONObject().put("stringValue", e.second))
            .put("data", JSONObject().put("stringValue", e.third)))
        val resultCode = commit(JSONArray().put(JSONObject().put("update", doc)), tk)
        if (resultCode !in listOf(200, 201)) {
            val message = "Phone status sync failed (HTTP $resultCode; encrypted payload ${e.third.length} chars)."
            setDiag(c, message)
            if (resultCode != -1) diag(c, message)
        }
    }

    /** Reads commands the website left for us, runs the ones that decrypt with our key, then deletes them all. */
    private fun pollCommands(c: Context, tk: String): Boolean {
        val (code, txt) = get("https://firestore.googleapis.com/v1/projects/$PROJECT/databases/(default)/documents/commands?pageSize=20", tk)
        lastGetCode = code
        if (code == 401) token = ""
        if (code != 200) {
            setDiag(c, "HTTP $code" + (if (code == 403) " (Firestore rules refuse the phone)" else if (code == -1) " (no internet)" else ""))
            if (code == 403 || code == 401) diag(c, "Command check failed: HTTP $code. Publish the latest Firestore rules and check the website password.")
            return false
        }
        val docs = JSONObject(txt).optJSONArray("documents")
        setDiag(c, "HTTP 200, " + (docs?.length() ?: 0) + " waiting")
        if (docs == null) return false
        val mySalt = Store.sp(c).getString("cl_salt", "") ?: ""
        var applied = false
        val dels = JSONArray()
        val items = ArrayList<Pair<Long, JSONObject>>()
        for (i in 0 until docs.length()) {
            val d = docs.getJSONObject(i)
            dels.put(JSONObject().put("delete", d.getString("name")))
            try {
                val f = d.getJSONObject("fields")
                if (f.getJSONObject("salt").getString("stringValue") != mySalt) { diag(c, "Command ignored: the website used a different key salt. Unlock the Calls page again, or set the call log up again in the app."); continue }
                val j = JSONObject(decryptStr(c, f.getJSONObject("data").getString("stringValue")))
                items.add(j.optLong("t", 0L) to j)
            } catch (e: Exception) { diag(c, "Command ignored: could not decrypt it. The website passphrase must be the same as in the app.") }
        }
        // Delete the fetched command documents successfully BEFORE executing them.
        // This is at-most-once delivery: a failed delete never executes the command twice
        // on the next poll. A process death after deletion can drop that command, which is
        // safer than replaying SMS/call actions.
        if (dels.length() > 0) {
            val deleteCode = commit(dels, tk)
            if (deleteCode !in listOf(200, 201)) {
                setDiag(c, "Could not claim commands (HTTP $deleteCode); nothing was executed")
                diag(c, "Remote commands were not run because their one-time claim failed (HTTP $deleteCode).")
                return false
            }
        }
        items.sortBy { it.first }   // "30 min" then "I'm back" must run in that order
        for ((_, j) in items) {
            try { if (runCommand(c, j)) applied = true } catch (e: Exception) { }
        }
        return applied
    }

    fun recordCommandResult(c: Context, sent: Long, what: String) = ack(c, sent, what)

    private fun ack(c: Context, sent: Long, what: String) {
        val sp = Store.sp(c)
        try {
            val history = JSONArray(sp.getString("cmd_history", "[]") ?: "[]")
            history.put(JSONObject().put("t", sent).put("message", what.take(120)))
            while (history.length() > 20) history.remove(0)
            sp.edit().putString("cmd_history", history.toString()).apply()
        } catch (_: Exception) { }
        if (sent >= sp.getLong("cmd_last_t", 0L)) sp.edit().putLong("cmd_last_t", sent).putString("cmd_last", what.take(120)).apply()
    }

    private fun requestFreshLocation(c: Context) {
        val manager = c.getSystemService(LocationManager::class.java)
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { provider -> try { manager.isProviderEnabled(provider) } catch (_: Exception) { false } }
        if (providers.isEmpty()) return
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                Store.sp(c).edit()
                    .putString("remote_location_lat", location.latitude.toString())
                    .putString("remote_location_lon", location.longitude.toString())
                    .putLong("remote_location_time", location.time)
                    .apply()
                io.execute { try { signIn(c)?.let { sendStatus(c, it) } } catch (_: Exception) { } }
            }
            override fun onProviderEnabled(provider: String) { }
            override fun onProviderDisabled(provider: String) { }
            @Suppress("DEPRECATION")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) { }
        }
        for (provider in providers) {
            try { manager.requestSingleUpdate(provider, listener, Looper.getMainLooper()) } catch (_: Exception) { }
        }
    }

    private fun postLocationSettingsNotice(c: Context, mode: String): Boolean {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
            val manager = c.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return false
            val channel = "callpilot_location_settings"
            if (android.os.Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
                NotificationChannel(channel, "Location settings requests", NotificationManager.IMPORTANCE_DEFAULT)
            )
            val title = if (mode == "on") "Turn on device location" else "Turn off device location"
            val intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pending = PendingIntent.getActivity(c, 781, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notice = NotificationCompat.Builder(c, channel)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle(title)
                .setContentText("Tap to open Android Location settings, then confirm the change.")
                .setContentIntent(pending).setAutoCancel(true).build()
            manager.notify(781, notice)
            return true
        } catch (_: Exception) { return false }
    }

    private fun runCommand(c: Context, j: JSONObject): Boolean {
        val sent = j.optLong("t", 0L)
        val age = System.currentTimeMillis() - sent
        val lasting = j.optString("c") in listOf("app_enabled", "busy", "stop", "offline", "ringer", "schedule", "schedule_config")
        val limit = if (lasting) 12 * 3_600_000L else 30 * 60_000L
        if (age > limit || age < -10 * 60_000L) { ack(c, sent, "Ignored (too old, or the clocks differ)"); return true }
        when (j.optString("c")) {
            "app_enabled" -> {
                val enabled = j.optBoolean("on", true)
                Store.sp(c).edit().putBoolean("enabled", enabled).apply()
                val msg = if (enabled) "CallPilot enabled" else "CallPilot disabled"
                Store.log(c, "Remote command: $msg")
                ack(c, sent, msg)
            }
            "busy" -> {
                val asked = j.optInt("m", 0).coerceIn(5, 720)
                val left = asked - (maxOf(age, 0L) / 60_000L).toInt()   // time already spent waiting for this phone check-in counts
                if (left < 1) { ack(c, sent, "Ignored (the time had already passed)"); return true }
                Store.startBusy(c, left); PickupWidget.refresh(c)
                val msg = j.optString("msg", "").trim().take(300)
                if (msg.isNotEmpty()) Store.sp(c).edit().putString("busy_custom", msg).apply()
                Store.log(c, "Remote command: handle calls for ${Actions.human(left)}" + if (msg.isNotEmpty()) " (custom reply)" else "")
                ack(c, sent, "Handling calls for ${Actions.human(left)}")
            }
            "stop" -> {
                Store.stopBusy(c); PickupWidget.refresh(c)
                Store.log(c, "Remote command: back to normal")
                ack(c, sent, "Back to normal")
            }
            "sms" -> {
                val to = j.optString("to", "").filter { it.isDigit() || it == '+' }
                val text = j.optString("text", "").trim().take(480)
                val digits = to.filter { it.isDigit() }
                val prefs = Store.sp(c)
                val today = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.ROOT).format(java.util.Date())
                val count = if (prefs.getString("remote_sms_day", "") == today) prefs.getInt("remote_sms_count", 0) else 0
                if (!Store.flag(c, "remote_sms_enabled", false)) {
                    ack(c, sent, "Text refused: remote SMS is disabled on the phone"); return true
                }
                if (digits.length < 5 || text.isEmpty()) {
                    ack(c, sent, "Text refused: enter a valid phone number and message"); return true
                }
                if (count >= 10) {
                    ack(c, sent, "Text refused: daily remote SMS limit reached"); return true
                }
                val queued = Actions.sms(c, to, text, true, false)
                if (queued) {
                    prefs.edit().putString("remote_sms_day", today).putInt("remote_sms_count", count + 1).apply()
                    Notifier.remoteSmsQueued(c, to)
                    Store.log(c, "Remote SMS queued for $to")
                    ack(c, sent, "Text queued for $to (10/day limit)")
                } else {
                    Store.log(c, "Remote SMS failed to queue for $to")
                    ack(c, sent, "Text could not be queued")
                }
            }
            "offline" -> {
                // applied right after the status is sent, so the website still sees the answer; coming back online is done on the phone
                Store.sp(c).edit().putBoolean("offline_pending", true).apply()
                Store.log(c, "Remote command: going offline")
                ack(c, sent, "Going offline (switch it back on the phone)")
            }
            "schedule_config" -> {
                val selected = j.optInt("i", -1)
                val days = j.optInt("days", -1)
                val start = j.optInt("start", -1)
                val end = j.optInt("end", -1)
                if (selected !in 1..5 || days !in 1..127 || start !in 0..1439 || end !in 0..1439 || start == end) {
                    ack(c, sent, "Schedule update refused (choose at least one day and a valid, non-empty time range)")
                    return true
                }
                Store.sp(c).edit()
                    .putInt("s${selected}_days", days)
                    .putInt("s${selected}_start", start)
                    .putInt("s${selected}_end", end)
                    .apply()
                if (j.has("msg")) {
                    val text = j.optString("msg").trim().take(300)
                    val edit = Store.sp(c).edit()
                    if (text.isEmpty()) edit.remove("s${selected}_msg") else edit.putString("s${selected}_msg", text)
                    edit.apply()
                }
                PickupWidget.refresh(c)
                val name = Store.scheduleName(c, selected)
                Store.log(c, "Remote command: updated $name days and times")
                ack(c, sent, "$name schedule updated on phone")
            }
            "schedule" -> {
                val selected = j.optInt("i", -1)
                if (selected !in 0..5) {
                    ack(c, sent, "Schedule refused (unknown selection)")
                    return true
                }
                val edit = Store.sp(c).edit()
                for (i in 1..5) edit.putBoolean("s${i}_on", i == selected && selected != 0)
                edit.apply()
                PickupWidget.refresh(c)
                val name = if (selected == 0) "No schedule" else Store.scheduleName(c, selected)
                Store.log(c, "Remote command: schedule set to $name")
                ack(c, sent, "Schedule set to $name")
            }
            "ring_device" -> {
                try {
                    val intent = Intent(c, FindDeviceService::class.java)
                        .setAction(FindDeviceService.ACTION_START)
                        .putExtra("command_sent", sent)
                    if (android.os.Build.VERSION.SDK_INT >= 26) c.startForegroundService(intent) else c.startService(intent)
                    Store.log(c, "Remote command: starting find-device ring")
                } catch (e: Exception) {
                    ack(c, sent, "Find my device ring failed: " + (e.message ?: "Android refused playback").take(80))
                }
            }
            "stop_ring_device" -> {
                try {
                    c.stopService(Intent(c, FindDeviceService::class.java))
                    ack(c, sent, "Find my device: ringing stopped")
                } catch (e: Exception) { ack(c, sent, "Could not stop device ringing") }
            }
            "torch" -> {
                val enabled = j.optBoolean("on", false)
                if (c.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    ack(c, sent, "Torch unavailable: grant Camera permission in CallPilot setup")
                    return true
                }
                try {
                    val manager = c.getSystemService(CameraManager::class.java)
                    val cameraId = manager.cameraIdList.firstOrNull { id ->
                        manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    } ?: throw IllegalStateException("No flash unit")
                    manager.setTorchMode(cameraId, enabled)
                    Store.sp(c).edit().putBoolean("remote_torch_on", enabled).apply()
                    val msg = if (enabled) "Torch turned on" else "Torch turned off"
                    Store.log(c, "Remote command: $msg")
                    ack(c, sent, msg)
                } catch (e: Exception) { ack(c, sent, "Torch change failed: " + (e.message ?: "device refused the request").take(90)) }
            }
            "location_find" -> {
                val permitted = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                    c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                val backgroundAllowed = android.os.Build.VERSION.SDK_INT < 29 ||
                    c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
                if (!permitted) ack(c, sent, "Find device unavailable: grant Location permission in CallPilot setup")
                else if (!backgroundAllowed) ack(c, sent, "Find device needs Location access set to Allow all the time in Android App permissions when the phone is locked or CallPilot is closed")
                else {
                    val enabled = try {
                        val lm = c.getSystemService(LocationManager::class.java)
                        lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
                    } catch (_: Exception) { false }
                    if (enabled) requestFreshLocation(c)
                    ack(c, sent, if (enabled) "Fresh location requested; phone will report the position when Android provides a fix" else "Location is off; turn it on in Android settings first")
                }
            }
            "location_settings" -> {
                val mode = if (j.optString("mode") == "off") "off" else "on"
                val shown = postLocationSettingsNotice(c, mode)
                ack(c, sent, if (shown) "Location settings notification sent; tap it and confirm the change"
                    else "Could not show Location settings prompt: enable CallPilot notifications and open the app")
            }
            "ringer" -> {
                val am = c.getSystemService(android.media.AudioManager::class.java)
                val want = when (j.optString("mode")) {
                    "normal" -> android.media.AudioManager.RINGER_MODE_NORMAL
                    "vibrate" -> android.media.AudioManager.RINGER_MODE_VIBRATE
                    "silent" -> android.media.AudioManager.RINGER_MODE_SILENT
                    else -> -1
                }
                if (want < 0) { ack(c, sent, "Ringer refused (unknown mode)"); return true }
                var got = want
                try {
                    if (want == android.media.AudioManager.RINGER_MODE_SILENT && !c.getSystemService(android.app.NotificationManager::class.java).isNotificationPolicyAccessGranted)
                        got = android.media.AudioManager.RINGER_MODE_VIBRATE
                    am.ringerMode = got
                } catch (e: Exception) { ack(c, sent, "Ringer change refused by the phone"); return true }
                val name = when (got) { android.media.AudioManager.RINGER_MODE_NORMAL -> "normal"; android.media.AudioManager.RINGER_MODE_VIBRATE -> "vibrate"; else -> "silent" }
                val msg = "Ringer set to $name" + if (got != want) " (silent needs Do Not Disturb access for Pickup)" else ""
                Store.log(c, "Remote command: $msg")
                ack(c, sent, msg)
            }
            else -> { ack(c, sent, "Unknown command"); }
        }
        return true
    }

    private fun commit(writes: JSONArray, tk: String): Int =
        post("https://firestore.googleapis.com/v1/projects/$PROJECT/databases/(default)/documents:commit",
            JSONObject().put("writes", writes).toString(), tk).first

    private fun signIn(c: Context): String? = synchronized(lock) {
        if (token.isNotEmpty() && System.currentTimeMillis() < tokenExp - 60_000) return@synchronized token
        val pw = loadLocalSecret(c, "cl_pw") ?: return@synchronized null
        val email = Store.sp(c).getString("cl_auth_email", EMAIL) ?: EMAIL
        val body = JSONObject().put("email", email).put("password", pw).put("returnSecureToken", true).toString()
        val (code, txt) = post("https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=$API_KEY", body, null)
        if (code != 200) return@synchronized null
        val j = JSONObject(txt)
        val nextToken = j.getString("idToken")
        val nextExpiry = System.currentTimeMillis() + (j.optString("expiresIn", "3600").toLongOrNull() ?: 3600L) * 1000
        tokenExp = nextExpiry
        token = nextToken
        nextToken
    }

    /**
     * Expire call-log documents older than six days. The phone account
     * sees only encrypted payloads and non-sensitive timestamps.
     */
    private fun trimOldLogs(c: Context, bearer: String) = synchronized(pruneLock) {
        val now = System.currentTimeMillis()
        if (now - lastPruneAt < 6 * 60 * 60 * 1000L) return@synchronized
        val cutoff = now - 6L * 24L * 60L * 60L * 1000L - 15L * 60L * 1000L
        try {
            // Query only expired records. Firestore rules can then permit the phone
            // service identity to list/delete records older than six days, without
            // granting it access to current call or message history.
            for (collection in listOf("calllogs", "sms")) {
                val query = JSONObject().put("structuredQuery", JSONObject()
                    .put("from", JSONArray().put(JSONObject().put("collectionId", collection)))
                    .put("where", JSONObject().put("fieldFilter", JSONObject()
                        .put("field", JSONObject().put("fieldPath", "ts"))
                        .put("op", "LESS_THAN")
                        .put("value", JSONObject().put("integerValue", cutoff.toString()))))
                    .put("limit", 1000))
                val endpoint = "https://firestore.googleapis.com/v1/projects/" + PROJECT + "/databases/(default)/documents:runQuery"
                val (code, body) = post(endpoint, query.toString(), bearer)
                if (code != 200) return@synchronized
                val results = JSONArray(body)
                for (i in 0 until results.length()) {
                    val item = results.optJSONObject(i)?.optJSONObject("document") ?: continue
                    val name = item.optString("name")
                    val prefix = "projects/" + PROJECT + "/databases/(default)/documents/" + collection + "/"
                    if (name.startsWith(prefix)) {
                        val (deleteCode, _) = delete("https://firestore.googleapis.com/v1/" + name, bearer)
                        if (deleteCode !in listOf(200, 204, 404)) return@synchronized
                    }
                }
            }
            lastPruneAt = now
        } catch (_: Exception) {
            // Best-effort cleanup; a failed pass is retried on the next heartbeat.
        }
    }

    private fun delete(url: String, bearer: String): Pair<Int, String> {
        return try {
            val cn = URL(url).openConnection() as HttpURLConnection
            cn.requestMethod = "DELETE"; cn.connectTimeout = 10_000; cn.readTimeout = 15_000
            cn.setRequestProperty("Authorization", "Bearer " + bearer)
            val code = cn.responseCode
            val txt = (if (code in 200..299) cn.inputStream else cn.errorStream)?.bufferedReader()?.readText() ?: ""
            cn.disconnect()
            code to txt
        } catch (e: Exception) { -1 to "" }
    }
    private fun post(url: String, body: String, bearer: String?): Pair<Int, String> {
        return try {
            val cn = URL(url).openConnection() as HttpURLConnection
            cn.requestMethod = "POST"; cn.connectTimeout = 10_000; cn.readTimeout = 15_000; cn.doOutput = true
            cn.setRequestProperty("Content-Type", "application/json")
            if (bearer != null) cn.setRequestProperty("Authorization", "Bearer $bearer")
            cn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = cn.responseCode
            val txt = (if (code in 200..299) cn.inputStream else cn.errorStream)?.bufferedReader()?.readText() ?: ""
            cn.disconnect()
            code to txt
        } catch (e: Exception) { -1 to "" }
    }

    private fun get(url: String, bearer: String): Pair<Int, String> {
        return try {
            val cn = URL(url).openConnection() as HttpURLConnection
            cn.requestMethod = "GET"; cn.connectTimeout = 10_000; cn.readTimeout = 15_000
            cn.setRequestProperty("Authorization", "Bearer $bearer")
            val code = cn.responseCode
            val txt = (if (code in 200..299) cn.inputStream else cn.errorStream)?.bufferedReader()?.readText() ?: ""
            cn.disconnect()
            code to txt
        } catch (e: Exception) { -1 to "" }
    }
}
