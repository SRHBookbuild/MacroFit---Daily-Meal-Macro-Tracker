package au.com.macrofit.sync

import android.app.Activity
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.time.*
import java.util.concurrent.TimeUnit

private const val API = "https://srkmqaprzqgvwsnzofhi.supabase.co"
private const val ANON = "sb_publishable_-27XgckckbIlYF5gCEcnJA_XKw1kvNA"
private const val PREFS = "macrofit_auth"
private const val SYNC_STATE = "macrofit_sync_state"
private const val LEGACY_APPROVAL = "positional_cleanup_approved_owner"
private const val LEGACY_COMPLETE = "positional_cleanup_complete_owner"
private const val PRE_14_FIRST_SYNC = "pre14_first_sync_owner"
internal enum class LegacyAction { MIGRATE, START_WITHOUT_MIGRATION }
internal data class LegacyApproval(val account: String, val action: LegacyAction)
private class LegacyActionRequired(message: String) : IllegalStateException(message)

private object TokenStore {
    private const val ALIAS = "macrofit_refresh_key"
    private fun key(): javax.crypto.SecretKey {
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? javax.crypto.SecretKey)?.let { return it }
        return javax.crypto.KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(android.security.keystore.KeyGenParameterSpec.Builder(ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
        }.generateKey()
    }
    fun save(context: android.content.Context, token: String) {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
        val encoded = android.util.Base64.encodeToString(cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8)), android.util.Base64.NO_WRAP)
        check(context.getSharedPreferences(PREFS, 0).edit().putString("encrypted_refresh", encoded).remove("refresh").commit())
    }
    fun read(context: android.content.Context): String? {
        val p = context.getSharedPreferences(PREFS, 0)
        val encoded = p.getString("encrypted_refresh", null)
        if (encoded == null) {
            val old = p.getString("refresh", null) ?: return null
            save(context, old)
            return old
        }
        val bytes = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }
    fun clear(context: android.content.Context) {
        check(context.getSharedPreferences(PREFS, 0).edit().remove("refresh").remove("encrypted_refresh").remove("last_sync").commit())
    }
}
class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var status: TextView
    private lateinit var email: EditText
    private lateinit var otp: EditText
    private val permission = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        status.text = if (granted.contains(HealthPermission.getWritePermission(NutritionRecord::class))) "Nutrition permission granted" else "Nutrition permission not granted"
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(36, 48, 36, 36) }
        layout.addView(TextView(this).apply { text = "MacroFit Health Sync"; textSize = 24f })
        email = EditText(this).apply { hint = "MacroFit account email"; inputType = 33 }
        otp = EditText(this).apply { hint = "Paste the sign-in link from your email"; inputType = 17 }
        status = TextView(this).apply { text = "Sign in to the same account as your MacroFit website." }
        layout.addView(email); layout.addView(otp)
        fun button(label: String, onClick: () -> Unit) {
            layout.addView(Button(this).apply { text = label; setOnClickListener { onClick() } })
        }
        fun run(label: String, task: suspend () -> String) {
            status.text = label
            scope.launch {
                status.text = try { withContext(Dispatchers.IO) { task() } } catch (e: CancellationException) { throw e } catch (e: LegacyActionRequired) { e.message.orEmpty() } catch (e: Exception) { "Sync or account operation failed. Check sign-in, permissions and network." }
            }
        }
        button("Email me a sign-in link") { val address = email.text.toString().trim(); run("Requesting link...") { Api.sendCode(address) } }
        button("Sign in with pasted link") {
            val address = email.text.toString().trim()
            val link = otp.text.toString()
            scope.launch {
                status.text = "Signing in..."
                try {
                    status.text = withContext(Dispatchers.IO) { SyncEngine.exclusive { Api.verify(this@MainActivity, address, link) } }
                    otp.text.clear()
                } catch (e: Exception) { status.text = "Sign-in failed. Request a fresh link and check your email." }
            }
        }
        button("Grant Health Connect permission") {
            if (HealthConnectClient.getSdkStatus(this) == HealthConnectClient.SDK_AVAILABLE)
                permission.launch(setOf(HealthPermission.getWritePermission(NutritionRecord::class)))
            else status.text = "Health Connect unavailable on this device"
        }
        button("Sign out") {
            WorkManager.getInstance(this).cancelUniqueWork("macrofit-health-sync")
            otp.text.clear()
            run("Signing out...") {
                SyncEngine.exclusive {
                    TokenStore.clear(this)
                    check(getSharedPreferences(SYNC_STATE, 0).edit().remove(LEGACY_APPROVAL).commit())
                    "Signed out. Existing Health Connect records retained."
                }
            }
        }
        button("Last successful sync") {
            val time = getSharedPreferences(PREFS, 0).getLong("last_sync", 0)
            status.text = if (time == 0L) "No successful sync recorded." else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(time))
        }
        button("Sync Now") { run("Syncing...") { SyncEngine.sync(this) } }
        button("Set up sync for older versions of MacroFit") {
            val owner = getSharedPreferences(SYNC_STATE, 0).getString("account", null)
            if (owner == null) {
                status.text = "Sign in before setting up migration."
            } else if (android.os.Build.VERSION.SDK_INT >= 34) {
                android.app.AlertDialog.Builder(this)
                    .setTitle("Replace old MacroFit nutrition copies?")
                    .setMessage("This removes nutrition copies written by the old MacroFit app on this phone, including entries no longer in the connected journal. It will not delete entries from other apps or the cloud journal. Continue only if the old copies are yours and this is the same MacroFit account.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Replace old copies") { _, _ ->
                        run("Updating old MacroFit records...") {
                            SyncEngine.sync(this, LegacyApproval(owner, LegacyAction.MIGRATE))
                        }
                    }.show()
            } else {
                android.app.AlertDialog.Builder(this)
                    .setTitle("Only start if you have not synced before")
                    .setMessage("This Android version cannot reliably find all older MacroFit records. Nothing will be removed. Only start if no earlier copy of MacroFit has synced to this Health Connect profile. Otherwise migrate on Android 14 or later before syncing.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("I have never synced") { _, _ ->
                        run("Starting first sync...") {
                            SyncEngine.sync(this, LegacyApproval(owner, LegacyAction.START_WITHOUT_MIGRATION))
                        }
                    }.show()
            }
        }
        button("Enable automatic sync") {
            val work = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(this).enqueueUniquePeriodicWork("macrofit-health-sync", ExistingPeriodicWorkPolicy.KEEP, work)
            status.text = "Automatic sync scheduled; Android controls timing."
        }
        button("Disable automatic sync") {
            WorkManager.getInstance(this).cancelUniqueWork("macrofit-health-sync")
            status.text = "Automatic sync disabled."
        }
        layout.addView(status)
        setContentView(ScrollView(this).apply { addView(layout) })
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
class PermissionsRationaleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        android.app.AlertDialog.Builder(this).setTitle("Health Connect nutrition permission")
            .setMessage("MacroFit Health Sync reads your authorised MacroFit cloud journal and writes nutrition records to Health Connect. Revoke access in Health Connect settings.")
            .setPositiveButton("OK") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
    }
}
object Api {
    private fun request(method: String, path: String, body: JSONObject? = null, token: String? = null): String {
        val c = (URL(API + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = 12000; readTimeout = 12000
            instanceFollowRedirects = false
            setRequestProperty("apikey", ANON)
            setRequestProperty("Content-Type", "application/json")
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
            if (body != null) { doOutput = true; outputStream.use { it.write(body.toString().toByteArray()) } }
        }
        return try {
            val code = c.responseCode
            check(code in 200..299) { "Supabase request failed (HTTP $code)" }
            c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
    fun sendCode(email: String): String {
        require(email.contains("@")) { "Enter a valid email" }
        request("POST", "/auth/v1/otp", JSONObject().put("email", email).put("create_user", false))
        return "Email sent. Long-press the Sign in button in the email, copy its link (do not open it), and paste the link above."
    }
    fun verify(context: android.content.Context, email: String, code: String): String {
        // Outlook/Hotmail Safe Links wrap the original Supabase URL in a url= parameter.
        // Decode locally; never send a one-time sign-in URL to an external decoder.
        var link = code.trim()
        repeat(3) {
            val wrapped = android.net.Uri.parse(link)
            if (wrapped.scheme == "https" && wrapped.host?.lowercase()?.endsWith(".safelinks.protection.outlook.com") == true) {
                link = wrapped.getQueryParameter("url") ?: error("Microsoft Safe Link is missing its original URL")
            }
        }
        val uri = android.net.Uri.parse(link)
        require(uri.scheme == "https" && uri.host == "srkmqaprzqgvwsnzofhi.supabase.co" && uri.path == "/auth/v1/verify") { "Paste the original Supabase sign-in link or its Microsoft Safe Links wrapper." }
        val type = uri.getQueryParameter("type") ?: "magiclink"
        require(type == "magiclink" || type == "email") { "Unexpected sign-in link type" }
        val hash = uri.getQueryParameter("token_hash")
        val result = if (hash != null) {
            JSONObject(request("POST", "/auth/v1/verify", JSONObject().put("token_hash", hash).put("type", type)))
        } else {
            // Magic-link emails commonly contain token= rather than token_hash=.
            // GET the original verify URL without following the redirect to the website.
            val token = uri.getQueryParameter("token")?.takeIf { it.isNotBlank() }
                ?: error("Sign-in link has no token")
            val verifyUrl = android.net.Uri.parse("$API/auth/v1/verify").buildUpon()
                .appendQueryParameter("token", token)
                .appendQueryParameter("type", type).build().toString()
            val conn = (URL(verifyUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 12000; readTimeout = 12000
                setRequestProperty("apikey", ANON)
            }
            try {
                val location = conn.getHeaderField("Location")
                require(conn.responseCode in 300..399 && !location.isNullOrBlank()) { "Supabase could not verify this link (it may be expired or already used)." }
                val redirect = android.net.Uri.parse(location)
                val fragment = redirect.encodedFragment ?: ""
                val fragmentUri = android.net.Uri.parse("https://local.invalid/?$fragment")
                val refresh = fragmentUri.getQueryParameter("refresh_token")
                require(!refresh.isNullOrBlank()) { "Verification did not return a session. Request a fresh sign-in email." }
                JSONObject().put("refresh_token", refresh)
            } finally { conn.disconnect() }
        }
        val refreshToken = result.getString("refresh_token")
        val session = JSONObject(request("POST", "/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", refreshToken)))
        require(session.getJSONObject("user").getString("email").equals(email.trim(), ignoreCase = true)) { "Account email does not match" }
        val account = session.getJSONObject("user").getString("id")
        val state = context.getSharedPreferences("macrofit_sync_state", 0)
        val owner = state.getString("account", null)
        require(owner == null || owner == account) { "This installation is linked to another account." }
        check(state.edit().putString("account", account).commit())
        TokenStore.save(context, session.getString("refresh_token"))
        return "Signed in."
    }
    fun journal(context: android.content.Context): JSONObject {
        val refresh = TokenStore.read(context) ?: error("Sign in first")
        val auth = JSONObject(request("POST", "/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", refresh)))
        val account = auth.getJSONObject("user").getString("id")
        require(account.matches(Regex("[0-9a-fA-F-]{36}"))) { "Invalid account identifier" }
        val state = context.getSharedPreferences("macrofit_sync_state", 0)
        val owner = state.getString("account", null)
        require(owner == null || owner == account) { "This installation is linked to another account." }
        check(state.edit().putString("account", account).commit())
        TokenStore.save(context, auth.getString("refresh_token"))
        val rows = JSONArray(request("GET", "/rest/v1/macrofit_journals?select=journal&user_id=eq.$account&limit=2", token = auth.getString("access_token")))
        require(rows.length() == 1) { "No cloud journal. Sync MacroFit website first." }
        return rows.getJSONObject(0).getJSONObject("journal")
    }
}
object SyncEngine {
    private val mutex = Mutex()
    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }
    internal suspend fun sync(
        context: android.content.Context, approval: LegacyApproval? = null, foreground: Boolean = true
    ): String = mutex.withLock { syncLocked(context, approval, foreground) }

    private suspend fun scanPositionalRecords(
        client: HealthConnectClient, packageName: String, knownV2Ids: Set<String>
    ): Set<String> {
        val oldIds = mutableSetOf<String>()
        val visited = mutableSetOf<String>()
        var token: String? = null
        do {
            val response = client.readRecords(ReadRecordsRequest(
                recordType = NutritionRecord::class,
                timeRangeFilter = TimeRangeFilter.before(Instant.ofEpochMilli(Long.MAX_VALUE)),
                dataOriginFilter = setOf(DataOrigin(packageName)),
                pageSize = 500,
                pageToken = token
            ))
            for (record in response.records) {
                val metadata = record.metadata
                val source = metadata.dataOrigin.packageName
                val clientId = metadata.clientRecordId
                if (source == packageName && clientId?.startsWith("macrofit-v2-") == true && clientId !in knownV2Ids) {
                    throw LegacyActionRequired("Old MacroFit records from an unverified installation were found. Sync paused without deleting them.")
                }
                LegacyNutritionMigration.cleanupRecordId(packageName, source, clientId, metadata.id)?.let(oldIds::add)
            }
            token = response.pageToken?.takeIf { it.isNotEmpty() }
            token?.let { check(visited.add(it)) { "Health Connect repeated a page token" } }
        } while (token != null)
        return oldIds
    }

    private suspend fun syncLocked(context: android.content.Context, approval: LegacyApproval?, foreground: Boolean): String {
        require(HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE) { "Health Connect unavailable" }
        val client = HealthConnectClient.getOrCreate(context)
        require(client.permissionController.getGrantedPermissions().contains(HealthPermission.getWritePermission(NutritionRecord::class))) { "Grant nutrition permission first" }
        val days = Api.journal(context).getJSONObject("days")
        val zone = ZoneId.systemDefault()
        var count = 0
        val records = mutableListOf<NutritionRecord>()
        val prefs = context.getSharedPreferences(SYNC_STATE, 0)
        val account = checkNotNull(prefs.getString("account", null))
        if (approval != null && !LegacyNutritionMigration.hasConsent(account, approval.account)) {
            throw LegacyActionRequired("The connected account changed. Review the setup again.")
        }
        val previous = JSONObject(prefs.getString("records", "{}") ?: "{}")
        val pending = JSONObject(prefs.getString("pending", "{}") ?: "{}")
        val fullScan = android.os.Build.VERSION.SDK_INT >= 34 &&
            prefs.getString(LEGACY_COMPLETE, null) != account
        val positionalIds = if (fullScan) {
            if (!foreground) throw LegacyActionRequired("Open MacroFit and finish the first sync before automatic sync.")
            val known = previous.keys().asSequence().toSet() + pending.keys().asSequence().toSet()
            val ids = scanPositionalRecords(client, context.packageName, known)
            if (ids.isNotEmpty()) {
                if (approval?.action == LegacyAction.MIGRATE) {
                    check(prefs.edit().putString(LEGACY_APPROVAL, account).commit())
                }
                if (!LegacyNutritionMigration.hasConsent(account, prefs.getString(LEGACY_APPROVAL, null))) {
                    throw LegacyActionRequired("Older MacroFit nutrition copies were found. Sync paused. Review the older-version setup first.")
                }
            }
            ids
        } else {
            if (android.os.Build.VERSION.SDK_INT < 34 && prefs.getString(PRE_14_FIRST_SYNC, null) != account) {
                if (approval?.action != LegacyAction.START_WITHOUT_MIGRATION) {
                    throw LegacyActionRequired("This Android version cannot check all old records. Review the older-version setup before syncing.")
                }
                check(prefs.edit().putString(PRE_14_FIRST_SYNC, account).commit())
            }
            emptySet()
        }
        val next = JSONObject()
        val occurrences = mutableMapOf<String, Int>()
        val version = maxOf(System.currentTimeMillis(), prefs.getLong("version", 0) + 1)
        check(prefs.edit().putLong("version", version).commit())
        for (date in days.keys()) {
            val day = days.optJSONObject(date) ?: continue
            val parsed = try { LocalDate.parse(date) } catch (_: Exception) { continue }
            for ((index, meal) in listOf("breakfast", "lunch", "dinner", "snack").withIndex()) {
                val items = day.optJSONArray(meal) ?: continue
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val calories = item.optDouble("calories", Double.NaN)
                    if (!calories.isFinite() || calories <= 0) continue
                    val start = parsed.atTime(8 + index * 4, 0).atZone(zone).toInstant().plusSeconds(i.toLong() * 60)
                    fun amount(key: String) = item.optDouble(key, 0.0).let { if (it.isFinite()) it.coerceAtLeast(0.0) else 0.0 }
                    fun grams(key: String) = Mass.grams(amount(key))
                    val fingerprint = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(item.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
                    val identity = "$date-$meal-$fingerprint"
                    val occurrence = occurrences.getOrDefault(identity, 0)
                    occurrences[identity] = occurrence + 1
                    val id = "macrofit-v2-$identity-$occurrence"
                    val signature = "$start:$fingerprint"
                    next.put(id, signature)
                    if (previous.optString(id) == signature && !prefs.contains("pending")) continue
                    val record = NutritionRecord(
                        startTime = start, endTime = start.plusSeconds(60),
                        startZoneOffset = zone.rules.getOffset(start), endZoneOffset = zone.rules.getOffset(start),
                        name = item.optString("name", "MacroFit food"),
                        mealType = when (meal) {
                            "breakfast" -> 1
                            "lunch" -> 2
                            "dinner" -> 3
                            else -> 4
                        },
                        energy = Energy.kilocalories(calories),
                        protein = grams("protein"), totalCarbohydrate = grams("carbs"), totalFat = grams("fat"),
                        sugar = grams("sugar"), saturatedFat = grams("satFat"),
                        sodium = Mass.grams(amount("sodium") / 1000.0),
                        metadata = Metadata.manualEntry(clientRecordId = id, clientRecordVersion = version)
                    )
                    records.add(record)
                    count++
                }
            }
        }
        // Persist pending IDs before writing, so a failed or interrupted sync can reconcile them.
        for (id in next.keys()) pending.put(id, true)
        check(prefs.edit().putString("pending", pending.toString()).commit())
        for (batch in records.chunked(100)) client.insertRecords(batch)
        val stale = (previous.keys().asSequence().toList() + pending.keys().asSequence().toList()).distinct().filter { !next.has(it) }
        for (batch in stale.chunked(100)) client.deleteRecords(NutritionRecord::class, emptyList(), batch)
        for (batch in positionalIds.chunked(100)) {
            client.deleteRecords(NutritionRecord::class, batch, emptyList())
        }
        val completed = prefs.edit().putString("records", next.toString()).remove("pending")
        if (fullScan) completed.putString(LEGACY_COMPLETE, account).remove(LEGACY_APPROVAL)
        check(completed.commit())
        context.getSharedPreferences(PREFS, 0).edit().putLong("last_sync", System.currentTimeMillis()).apply()
        return "Updated $count food records; removed ${stale.size} obsolete records. Verify in Samsung Health."
    }
}
class SyncWorker(context: android.content.Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try { SyncEngine.sync(applicationContext, foreground = false); Result.success() }
    catch (e: CancellationException) { throw e }
    catch (_: LegacyActionRequired) { Result.success() }
    catch (_: IllegalArgumentException) { Result.failure() }
    catch (_: IllegalStateException) { Result.failure() }
    catch (_: Exception) { if (runAttemptCount >= 3) Result.failure() else Result.retry() }
}
