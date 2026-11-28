package com.nhyle.hyperionmaritime.data.auth

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.nhyle.hyperionmaritime.BuildConfig
import com.nhyle.hyperionmaritime.data.billing.BillingManager
import com.nhyle.hyperionmaritime.data.model.Track
import com.nhyle.hyperionmaritime.data.mastery.MasteryChange
import com.nhyle.hyperionmaritime.data.mastery.QuestionMasteryStore
import com.nhyle.hyperionmaritime.data.sync.LearningProgressReadCache
import com.nhyle.hyperionmaritime.data.sync.LearningProgressBackgroundPolicy
import com.nhyle.hyperionmaritime.data.sync.LearningProgressSyncAdapter
import com.nhyle.hyperionmaritime.data.sync.BookmarkCloudPolicy
import com.nhyle.hyperionmaritime.data.sync.LearningProgressStorageComparator
import com.nhyle.hyperionmaritime.data.repository.VerifiedRemoteBankStore
import com.nhyle.hyperionmaritime.data.repository.VerifiedBankRefreshScheduler
import com.nhyle.hyperionmaritime.data.util.LicenseManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class SupabaseAccountState(
    val email: String? = null,
    val isLoading: Boolean = false,
    val message: String? = null,
    val activeWebsiteLicenses: Int = 0,
    val activePlaySubscriptionsLinked: Int = 0,
    val isDeveloperAdminAccess: Boolean = false,
    val isAccountDeleted: Boolean = false
)

private data class SupabaseSession(
    val accessToken: String,
    val refreshToken: String,
    val userId: String,
    val email: String,
    val expiresAtMillis: Long
)

/**
 * The Google Play entitlement table is an optional extension until its backend migration
 * is released. Treat only a PostgREST "table not found" 404 for that exact table as empty;
 * permission, session, and network errors must still fail closed.
 */
internal fun isGooglePlayAccountLinkConflict(error: Throwable): Boolean =
    error is IOException && error.message.orEmpty().contains("Supabase request failed (409):", ignoreCase = true)

private val learningProgressOwnerLock = Any()

/**
 * Durably claims this device's offline study data for one Hyperion account before
 * any cloud read/write begins. A synchronous commit prevents process death from
 * losing the ownership marker after private progress has already been uploaded.
 */
internal fun claimLearningProgressOwner(
    preferences: SharedPreferences,
    userId: String
): Boolean {
    if (userId.isBlank()) return false
    return synchronized(learningProgressOwnerLock) {
        val currentOwner = preferences.getString("owner_user_id", null)
        when {
            currentOwner == userId -> true
            !currentOwner.isNullOrBlank() -> false
            else -> preferences.edit().putString("owner_user_id", userId).commit()
        }
    }
}

internal fun isMissingGooglePlayEntitlementsTable(error: Throwable): Boolean {
    if (error !is IOException) return false
    val message = error.message.orEmpty()
    return message.contains("Supabase request failed (404):", ignoreCase = true) &&
        message.contains("google_play_entitlements", ignoreCase = true) &&
        (message.contains("table", ignoreCase = true) || message.contains("schema cache", ignoreCase = true))
}

/**
 * Optional native Google sign-in against Hyperion's existing Supabase Auth project.
 * Website entitlements are loaded with the user's JWT and remain protected by database RLS.
 */
object SupabaseAccountManager {
    private const val TAG = "HyperionGoogleSignIn"
    private const val SESSION_PREFS = "hyperion_supabase_session"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val SESSION_REFRESH_MARGIN_MS = 60_000L

    private val _state = MutableStateFlow(SupabaseAccountState())
    val state: StateFlow<SupabaseAccountState> = _state.asStateFlow()
    private val learningProgressSyncMutex = Mutex()
    private val learningProgressReadCache = LearningProgressReadCache()
    private const val LEARNING_PROGRESS_LAST_SUCCESS_KEY = "last_successful_sync_at"
    private const val LEARNING_PROGRESS_LAST_NATIVE_HASH_KEY = "last_verified_local_storage_hash"
    private const val LEARNING_PROGRESS_INELIGIBLE_OWNER_KEY = "cloud_progress_ineligible_owner"


    suspend fun signInWithGoogle(activity: Activity) {
        _state.value = _state.value.copy(isLoading = true, message = null)
        try {
            val webClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID.trim()
            if (webClientId.isBlank()) {
                throw IllegalStateException(
                    "Google sign-in needs setup for this build. Configure HYPERION_GOOGLE_WEB_CLIENT_ID with the Web OAuth client ID configured for Google in Supabase, then rebuild."
                )
            }

            val rawNonce = randomNonce()

            // This screen exposes a persistent "Continue with Google" button, so use
            // Google's explicit button flow directly. The dismissible Credential Manager
            // bottom sheet is a separate optional UI and should not be auto-retried when
            // users dismiss it.
            val explicitSignInOption = GetSignInWithGoogleOption.Builder(webClientId)
                .setNonce(sha256Hex(rawNonce))
                .build()
            val explicitSignInRequest = GetCredentialRequest.Builder()
                .addCredentialOption(explicitSignInOption)
                .build()

            val credentialManager = CredentialManager.create(activity)
            val credentialResponse = credentialManager.getCredential(
                context = activity,
                request = explicitSignInRequest
            )
            val credential = credentialResponse.credential as? CustomCredential
                ?: throw IllegalStateException("Google sign-in did not return a Google ID token.")
            if (credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                throw IllegalStateException("Google sign-in returned an unsupported credential.")
            }

            val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
            val appContext = activity.applicationContext
            val session = withContext(Dispatchers.IO) {
                exchangeGoogleIdToken(idToken, rawNonce).also {
                    LicenseManager.setCurrentAccountUserId(appContext, it.userId)
                    storeSession(appContext, it)
                    recordAccountActivity(it)
                }
            }
            _state.value = SupabaseAccountState(
                email = session.email.ifBlank { null },
                isLoading = true,
                message = "Signed in. Checking your website licenses…"
            )
            syncAndUpdateState(activity.applicationContext, session)
        } catch (e: GetCredentialCancellationException) {
            // Credential Manager can surface this for both a user dismissal and certain
            // authorization/configuration failures. Keep tokens and credential payloads
            // out of logs; record only the exception type/message and stack for diagnosis.
            Log.w(TAG, "Google Credential Manager cancellation: ${e.javaClass.simpleName}: ${e.message.orEmpty()}", e)
            _state.value = _state.value.copy(
                isLoading = false,
                message = "Google sign-in was interrupted. Please try again. If this keeps happening, send support the Android Logcat error."
            )
        } catch (e: GetCredentialException) {
            Log.e(TAG, "Google Credential Manager error: ${e.javaClass.simpleName}: ${e.message.orEmpty()}", e)
            _state.value = _state.value.copy(
                isLoading = false,
                message = e.message?.takeIf { it.isNotBlank() } ?: "Google sign-in failed. Please try again."
            )
        } catch (e: Exception) {
            Log.e(TAG, "Google sign-in failed: ${e.javaClass.simpleName}: ${e.message.orEmpty()}", e)
            _state.value = _state.value.copy(
                isLoading = false,
                message = e.message?.takeIf { it.isNotBlank() } ?: "Unable to sign in right now. Please try again."
            )
        }
    }

    suspend fun restoreSessionAndSync(context: Context) {
        val appContext = context.applicationContext
        val saved = try {
            withContext(Dispatchers.IO) { readSession(appContext) }
        } catch (_: Exception) {
            null
        }
        if (saved == null) {
            // A missing/expired Supabase session is not a user-requested sign-out.
            // Keep the last authenticated owner binding so its signed offline
            // entitlements remain usable until their actual subscription expiry.
            val cachedUserId = LicenseManager.getCurrentAccountUserId(appContext)
            LicenseManager.refreshAccountEntitlementFlows(appContext)
            _state.value = SupabaseAccountState(
                message = if (!cachedUserId.isNullOrBlank()) {
                    "Your previously synchronized offline licenses remain available until their expiry. Sign in while online to refresh your account."
                } else null
            )
            return
        }

        LicenseManager.setCurrentAccountUserId(appContext, saved.userId)
        _state.value = SupabaseAccountState(
            email = saved.email.ifBlank { null },
            isLoading = false
        )
        try {
            val session = withContext(Dispatchers.IO) {
                getFreshSession(appContext, saved).also(::recordAccountActivity)
            }
            syncAndUpdateState(appContext, session)
        } catch (_: Exception) {
            _state.value = _state.value.copy(
                isLoading = false,
                message = "Could not refresh website licenses. Connect to the internet and tap Sync to retry."
            )
        }
    }

    suspend fun refreshWebsiteLicenses(context: Context) {
        val appContext = context.applicationContext
        _state.value = _state.value.copy(isLoading = true, message = null)
        try {
            val saved = withContext(Dispatchers.IO) { readSession(appContext) }
                ?: throw IllegalStateException("Sign in with Google first to sync your website licenses.")
            val session = withContext(Dispatchers.IO) {
                getFreshSession(appContext, saved).also(::recordAccountActivity)
            }
            syncAndUpdateState(appContext, session)
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                isLoading = false,
                message = e.message?.takeIf { it.isNotBlank() } ?: "Website license sync failed. Please try again."
            )
        }
    }

    /**
     * After a successful Google Play purchase, link it to the current Hyperion account
     * when the user has already signed in. Account linking remains optional: when there
     * is no saved Hyperion session, the local Play purchase is left untouched and the
     * user can link it later by signing in or tapping Sync Website Licenses.
     */
    suspend fun syncAfterPlayPurchaseIfSignedIn(context: Context) {
        val appContext = context.applicationContext
        val saved = withContext(Dispatchers.IO) { readSession(appContext) } ?: return
        syncAndUpdateState(appContext, saved)
    }

    /**
     * Fail closed before opening Google Play's non-consumable payment dialog.
     * Availability is checked against the authenticated, server-controlled rollout.
     */
    suspend fun isLifetimeCheckoutAvailable(context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val appContext = context.applicationContext
            val saved = readSession(appContext) ?: return@withContext false
            val fresh = getFreshSession(appContext, saved)
            if (fresh.userId != LicenseManager.getCurrentAccountUserId(appContext))
                return@withContext false
            val response = requestText(
                method = "POST",
                url = BuildConfig.SUPABASE_URL.trimEnd('/') +
                    "/functions/v1/link-google-play-lifetime",
                accessToken = fresh.accessToken,
                jsonBody = JSONObject().put("action", "status")
            )
            JSONObject(response).optBoolean("enabled", false)
        } catch (_: Exception) {
            false
        }
    }

    fun signOut(context: Context) {
        learningProgressReadCache.clear()
        try {
            synchronized(this) { sessionPreferences(context.applicationContext).edit().clear().apply() }
        } catch (_: Exception) {
            // Still clear the separately stored account entitlement cache.
        }
        LicenseManager.clearAccountEntitlements(context.applicationContext)
        _state.value = SupabaseAccountState(
            message = "Signed out. Your study history remains saved on this device and is not transferred to another Hyperion account. Google Play purchases remain available."
        )
    }

    /**
     * Permanently deletes the authenticated Hyperion account through the same guarded
     * Edge Function used by the website. The server checks pending payments and removes
     * account-owned records before deleting the Auth user. Google Play billing is external
     * to Hyperion and is intentionally not cancelled or cleared from the device.
     */
    suspend fun deleteAccount(context: Context) {
        val appContext = context.applicationContext
        _state.value = _state.value.copy(isLoading = true, message = null, isAccountDeleted = false)
        try {
            val saved = withContext(Dispatchers.IO) { readSession(appContext) }
                ?: throw IllegalStateException("Your Hyperion session is missing. Sign in again before deleting your account.")
            val session = withContext(Dispatchers.IO) { getFreshSession(appContext, saved) }
            val responseBody = withContext(Dispatchers.IO) {
                requestText(
                    method = "POST",
                    url = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/delete-account",
                    accessToken = session.accessToken,
                    jsonBody = JSONObject().put("confirmation", "DELETE")
                )
            }
            val response = JSONObject(responseBody)
            if (!response.optBoolean("success", false)) {
                throw IOException(
                    response.optString("error").takeIf { it.isNotBlank() }
                        ?: "Account deletion could not be confirmed. Please try again or contact support."
                )
            }

            withContext(Dispatchers.IO) {
                synchronized(this@SupabaseAccountManager) { sessionPreferences(appContext).edit().clear().commit() }
                // Clear only Hyperion account grants. Preserve Google Play Billing's
                // locally verified subscription cache because Play subscriptions are
                // owned and managed separately by the user's Google Play account.
                LicenseManager.clearAccountEntitlements(appContext)
            }
            _state.value = SupabaseAccountState(
                message = "Your Hyperion account and linked server-side account data have been deleted. Study history stored locally on this device remains here and will not be transferred to another Hyperion account. Google Play subscriptions are not cancelled and may continue billing until you cancel them in Google Play.",
                isAccountDeleted = true
            )
        } catch (error: Exception) {
            _state.value = _state.value.copy(
                isLoading = false,
                message = error.message?.takeIf { it.isNotBlank() }
                    ?: "Unable to delete your account. Please try again or contact support.",
                isAccountDeleted = false
            )
        }
    }

    /**
     * Keep the existing account-retention activity timestamp accurate for signed-in
     * Android users as well as website users. The server throttles writes to one per
     * account every 15 minutes. This is best-effort and never blocks sign-in or study.
     */
    private fun recordAccountActivity(session: SupabaseSession) {
        try {
            requestText(
                method = "POST",
                url = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/record-user-activity",
                accessToken = session.accessToken,
                jsonBody = JSONObject()
            )
        } catch (_: Exception) {
            // Activity reporting is non-critical; keep account and study access available.
        }
    }

    /**
     * Synchronize Android's offline-first study records with the same protected snapshot
     * used by the website/PWA. A device is bound to its first successfully synced account:
     * switching accounts pauses study sync rather than uploading one person's local data
     * into another person's account.
     */
    /** Account-scoped owner of an already saved Google sign-in, without a new Auth request. */
    fun savedSignedInOwnerId(context: Context): String? =
        runCatching { readSession(context.applicationContext)?.userId }.getOrNull()

    /**
     * Authenticated, paid-track-only manual/worker refresh. A free or unsigned
     * account exits locally without contacting the question-bank service.
     * A failed update never deletes either the bundled APK bank or a previously
     * verified encrypted override.
     */
    /**
     * Shared, owner-bound access to authenticated optional question images.
     * Returns only an already signed-in account. Refreshes an expired JWT
     * without changing the user's subscription or triggering progress sync.
     * The question-media Edge Function still verifies the CURRENT paid grant.
     */
    internal suspend fun authenticatedQuestionMediaSession(context: Context): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            val session = readSession(context.applicationContext) ?: return@withContext null
            val fresh = runCatching { getFreshSession(context.applicationContext, session) }.getOrNull()
                ?: return@withContext null
            if (fresh.userId != LicenseManager.getCurrentAccountUserId(context)) return@withContext null
            fresh.userId to fresh.accessToken
        }

    private val questionMasterySyncMutex = Mutex()

    internal suspend fun syncQuestionMastery(context: Context, expectedOwner: String, pull: Boolean) =
        withContext(Dispatchers.IO) {
            questionMasterySyncMutex.withLock {
                val saved = readSession(context) ?: return@withLock
                if (saved.userId != expectedOwner) return@withLock
                val session = getFreshSession(context, saved, requireActiveOwner = true)
                fun stillActive(): Boolean = savedSignedInOwnerId(context) == session.userId &&
                    QuestionMasteryStore.state.value.owner == session.userId
                if (!stillActive()) return@withLock

                val root = BuildConfig.SUPABASE_URL.trimEnd('/') + "/rest/v1"
                val acknowledged = mutableListOf<MasteryChange>()
                var needsPull = pull
                for (batch in QuestionMasteryStore.pending(session.userId).chunked(500)) {
                    if (!stillActive()) return@withLock
                    val changes = JSONArray()
                    batch.forEach { changes.put(it.toJson()) }
                    val applied = requestText(
                        "POST", "$root/rpc/merge_question_mastery", session.accessToken,
                        JSONObject().put("p_changes", changes)
                    ).trim().toIntOrNull() ?: throw IOException("Invalid question mastery sync response")
                    if (applied == batch.size) acknowledged.addAll(batch) else needsPull = true
                }
                val remote = mutableListOf<MasteryChange>()
                if (needsPull) {
                    var offset = 0
                    do {
                        if (!stillActive()) return@withLock
                        val page = JSONArray(requestText(
                            "GET",
                            "$root/question_mastery?select=track_id,question_id,mastered,changed_at_ms" +
                                "&user_id=eq.${session.userId}&order=track_id.asc,question_id.asc&limit=500&offset=$offset",
                            session.accessToken
                        ))
                        for (index in 0 until page.length()) {
                            QuestionMasteryStore.parse(page.getJSONObject(index))?.let(remote::add)
                        }
                        offset += page.length()
                    } while (page.length() == 500)
                }
                if (stillActive()) QuestionMasteryStore.reconcile(context, session.userId, remote, acknowledged)
            }
        }

    suspend fun refreshLicensedQuestionBanks(context: Context): Map<Track, Int> =
        withContext(Dispatchers.IO) {
            if (!BuildConfig.SMART_BANK_UPDATES_ENABLED) return@withContext emptyMap()
            val activeTracks = Track.values().filter {
                LicenseManager.isTrackProUnlocked(context, it)
            }
            if (activeTracks.isEmpty()) return@withContext emptyMap()
            val saved = readSession(context.applicationContext)
                ?: return@withContext emptyMap()
            val session = getFreshSession(context.applicationContext, saved)
            val changes = linkedMapOf<Track, Int>()
            for (track in activeTracks) {
                changes[track] = VerifiedRemoteBankStore.refreshLicensedTrack(
                    context.applicationContext, track, session.userId, session.accessToken
                ) {
                    savedSignedInOwnerId(context) == session.userId &&
                        LicenseManager.isTrackProUnlocked(context, track)
                }
            }
            changes
        }

    suspend fun syncLearningProgressInBackground(context: Context, isAppBackgroundOneShot: Boolean = false) {
        val appContext = context.applicationContext
        val saved = withContext(Dispatchers.IO) { readSession(appContext) } ?: return
        withContext(Dispatchers.IO) {
            val prefs = appContext.getSharedPreferences("hyperion_learning_sync", Context.MODE_PRIVATE)
            if (LearningProgressBackgroundPolicy.isKnownIneligibleOwner(
                    prefs.getString(LEARNING_PROGRESS_INELIGIBLE_OWNER_KEY, null), saved.userId
                )) return@withContext
            val now = System.currentTimeMillis()
            val last = prefs.getLong(LEARNING_PROGRESS_LAST_SUCCESS_KEY, 0L)
            // Skip credential refresh/network only when this owner's *current*
            // local study state is still the exact fingerprint acknowledged by
            // the last successful cloud sync. New edits during the cooldown
            // must be uploaded on the next background attempt.
            if (prefs.getString("owner_user_id", null) == saved.userId &&
                last > 0L && now >= last &&
                now - last < LearningProgressBackgroundPolicy.RECENT_SUCCESS_COOLDOWN_MS) {
                val currentHash = runCatching {
                    LearningProgressSyncAdapter.localStorageFingerprint(appContext)
                }.getOrNull()
                if (currentHash != null && LearningProgressBackgroundPolicy.canSkipRecentSync(
                        currentHash,
                        prefs.getString(LEARNING_PROGRESS_LAST_NATIVE_HASH_KEY, null),
                        last,
                        now
                    )
                ) return@withContext
            }
            val fresh = getFreshSession(appContext, saved)
            syncLearningProgressNow(
                appContext, fresh, enforceBackgroundCooldown = true,
                skipUnchangedOneShot = isAppBackgroundOneShot
            )
        }
    }

    private suspend fun syncLearningProgressNow(
        context: Context,
        session: SupabaseSession,
        enforceBackgroundCooldown: Boolean = false,
        skipUnchangedOneShot: Boolean = false
    ): String = learningProgressSyncMutex.withLock {
        val prefs = context.getSharedPreferences("hyperion_learning_sync", Context.MODE_PRIVATE)
        if (LearningProgressBackgroundPolicy.isKnownIneligibleOwner(
                prefs.getString(LEARNING_PROGRESS_INELIGIBLE_OWNER_KEY, null), session.userId
            )) return@withLock "Study progress stays on this device. Cloud backup requires a paid reviewer license."
        val now = System.currentTimeMillis()
        val lastSuccess = prefs.getLong(LEARNING_PROGRESS_LAST_SUCCESS_KEY, 0L)

        // Capture the local fingerprint before any server request or cooldown
        // decision. Otherwise a newly answered question within five minutes
        // of the last sync could be silently deferred by WorkManager.
        // Recheck under the synchronization mutex to handle concurrent edits.
        val beforeHash = runCatching {
            LearningProgressSyncAdapter.localStorageFingerprint(context)
        }.getOrNull()
        if (enforceBackgroundCooldown &&
            prefs.getString("owner_user_id", null) == session.userId &&
            beforeHash != null &&
            LearningProgressBackgroundPolicy.canSkipRecentSync(
                beforeHash,
                prefs.getString(LEARNING_PROGRESS_LAST_NATIVE_HASH_KEY, null),
                lastSuccess,
                now
            )
        ) {
            return@withLock "Unchanged study progress was synchronized recently."
        }
        if (skipUnchangedOneShot && beforeHash != null &&
            prefs.getString("owner_user_id", null) == session.userId &&
            LearningProgressBackgroundPolicy.canSkipBackgroundSync(
                beforeHash,
                prefs.getString(LEARNING_PROGRESS_LAST_NATIVE_HASH_KEY, null),
                lastSuccess,
                now
            )
        ) {
            return@withLock "Unchanged local progress; next hourly or manual sync will check the cloud."
        }

        val result = syncLearningProgressUnlocked(context, session)
        if (LearningProgressBackgroundPolicy.isKnownIneligibleOwner(
                prefs.getString(LEARNING_PROGRESS_INELIGIBLE_OWNER_KEY, null), session.userId
            )) return@withLock result
        val afterHash = runCatching {
            LearningProgressSyncAdapter.localStorageFingerprint(context)
        }.getOrNull()
        // Persist the cooldown only after full cloud/Room sync succeeds.
        // Do not cache a fingerprint if local data changed mid-request.
        val editor = prefs.edit().putLong(LEARNING_PROGRESS_LAST_SUCCESS_KEY, System.currentTimeMillis())
        if (beforeHash != null && beforeHash == afterHash) {
            editor.putString(LEARNING_PROGRESS_LAST_NATIVE_HASH_KEY, beforeHash)
        } else {
            editor.remove(LEARNING_PROGRESS_LAST_NATIVE_HASH_KEY)
        }
        editor.commit()
        result
    }

    private fun readLearningProgress(session: SupabaseSession, allowCached: Boolean = true): JSONObject {
        if (!allowCached) learningProgressReadCache.clear()
        fun read(body: JSONObject) = JSONObject(requestText(
            method = "POST",
            url = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/learning-progress",
            accessToken = session.accessToken,
            jsonBody = body
        ))
        val response = read(learningProgressReadCache.request(session.userId)
            .put("cloud_policy", BookmarkCloudPolicy.VERSION))
        return try {
            learningProgressReadCache.resolve(session.userId, response)
        } catch (error: IOException) {
            // A cache lost during sign-out or a mismatched confirmation is not
            // an empty cloud snapshot. Retry once without a fingerprint.
            if (!response.optBoolean("not_modified")) throw error
            learningProgressReadCache.clear()
            learningProgressReadCache.resolve(session.userId, read(JSONObject()
                .put("action", "read").put("cloud_policy", BookmarkCloudPolicy.VERSION)))
        }
    }

    private suspend fun syncLearningProgressUnlocked(context: Context, session: SupabaseSession): String {
        val prefs = context.getSharedPreferences("hyperion_learning_sync", Context.MODE_PRIVATE)
        if (!claimLearningProgressOwner(prefs, session.userId)) {
            throw IOException(
                "Study progress sync is paused because this device's local study data is linked to another Hyperion account, or its ownership marker could not be saved. Sign in with the original account to keep the data private."
            )
        }

        val endpoint = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/learning-progress"
        var readResponse = readLearningProgress(session)
        var remoteSnapshot = readResponse.optJSONObject("data")
        var expectedUpdatedAt: Any? = readResponse.opt("updated_at")
            ?.takeUnless { it == JSONObject.NULL }
        var saved = false
        var cloudSnapshotApplied = false

        // Avoid a database UPDATE when the native merge produced no data changes.
        // The Edge Function sanitizes the snapshot on every read, so the already-read
        // remote snapshot is safe to apply locally when its storage is unchanged.
        // mergeNativeIntoSnapshot mutates the supplied JSONObject, including its nested
        // storage object. Capture the actual server value first and merge into a deep copy
        // so the no-op comparison cannot accidentally compare the object to itself.
        val remoteStorage = remoteSnapshot?.optJSONObject("storage")
        val initialMergedSnapshot = BookmarkCloudPolicy.project(LearningProgressSyncAdapter.mergeNativeIntoSnapshot(
            context, remoteSnapshot?.let { JSONObject(it.toString()) }
        ))
        val mergedStorage = initialMergedSnapshot.optJSONObject("storage")
        // Ignore JSON object key-order/formatting differences in Zustand's
        // serialized store values, but never ignore changed answers, deletions,
        // session order, bookmarks or other actual study data.
        if (remoteSnapshot != null &&
            LearningProgressStorageComparator.sameStorage(remoteStorage, mergedStorage)) {
            LearningProgressSyncAdapter.applyCloudSnapshot(context, BookmarkCloudPolicy.project(remoteSnapshot))
            return "Bookmarks are already synchronized across your signed-in devices."
        }

        // A version conflict means another signed-in device changed the snapshot
        // since our read. Re-read and merge again rather than replacing that work.
        for (attempt in 0 until 3) {
            val mergedSnapshot = if (attempt == 0) {
                initialMergedSnapshot
            } else {
                BookmarkCloudPolicy.project(LearningProgressSyncAdapter.mergeNativeIntoSnapshot(
                    context, remoteSnapshot?.let { JSONObject(it.toString()) }
                ))
            }
            // A write or conflict may change the cloud copy; never confirm against
            // a cached pre-write snapshot on the next sync.
            learningProgressReadCache.clear()
            val writeBody = JSONObject()
                .put("action", "write")
                .put("cloud_policy", BookmarkCloudPolicy.VERSION)
                .put("data", mergedSnapshot)
                .put("expected_updated_at", expectedUpdatedAt ?: JSONObject.NULL)
                .put("return_data", true)

            try {
                val writeResponse = JSONObject(requestText(
                    method = "POST",
                    url = endpoint,
                    accessToken = session.accessToken,
                    jsonBody = writeBody
                ))
                if (!writeResponse.optBoolean("ok", false)) {
                    throw IOException("The study progress service did not confirm the synchronization.")
                }
                val sanitizedSnapshot = writeResponse.optJSONObject("data")
                if (sanitizedSnapshot != null) {
                    LearningProgressSyncAdapter.applyCloudSnapshot(context, BookmarkCloudPolicy.project(sanitizedSnapshot))
                    cloudSnapshotApplied = true
                }
                saved = true
                break
            } catch (error: IOException) {
                if (error.message.orEmpty().contains(
                        "Supabase request failed (403): Cloud progress requires a licensed or historically licensed track.",
                        ignoreCase = true
                    )) {
                    prefs.edit().putString(LEARNING_PROGRESS_INELIGIBLE_OWNER_KEY, session.userId).commit()
                    return "Study progress stays on this device. Cloud backup requires a paid reviewer license."
                }
                val isVersionConflict = error.message.orEmpty().contains(
                    "Supabase request failed (409):",
                    ignoreCase = true
                )
                if (!isVersionConflict || attempt == 2) throw error

                readResponse = readLearningProgress(session, allowCached = false)
                remoteSnapshot = readResponse.optJSONObject("data")
                expectedUpdatedAt = readResponse.opt("updated_at")
                    ?.takeUnless { it == JSONObject.NULL }
            }
        }
        if (!saved) {
            throw IOException("Study progress changed repeatedly on another device. Your local study data is safe and will retry.")
        }

        // Updated servers return the already-sanitized snapshot with successful writes.
        // Keep the authenticated read-back fallback for older server deployments.
        if (!cloudSnapshotApplied) {
            val verifiedResponse = readLearningProgress(session, allowCached = false)
            LearningProgressSyncAdapter.applyCloudSnapshot(context, BookmarkCloudPolicy.project(verifiedResponse.optJSONObject("data")))
        }
        return "Bookmarks synchronized across your signed-in devices. Other study progress stays on this device."
    }

    private suspend fun syncAndUpdateState(context: Context, initialSession: SupabaseSession) {
        // A previous admin verification must not survive an unsuccessful or changed-account recheck.
        LicenseManager.setVerifiedDeveloperAdminAccess(context, initialSession.userId, false)
        _state.value = _state.value.copy(
            email = initialSession.email.ifBlank { null },
            isLoading = true,
            isDeveloperAdminAccess = false
        )
        try {
            val result = withContext(Dispatchers.IO) {
                val freshSession = getFreshSession(context, initialSession)
                val isDeveloperAdmin = verifyDeveloperAdminAccess(freshSession) == true
                LicenseManager.setVerifiedDeveloperAdminAccess(context, freshSession.userId, isDeveloperAdmin)
                val playLinkResult = syncGooglePlayPurchases(context, freshSession)
                val licenseCount = syncEntitlements(context, freshSession)
                // A verified new license re-enables uploads for an account that
                // previously had no cloud progress storage rights.
                if (licenseCount > 0 || isDeveloperAdmin) {
                    context.getSharedPreferences("hyperion_learning_sync", Context.MODE_PRIVATE)
                        .edit().remove(LEARNING_PROGRESS_INELIGIBLE_OWNER_KEY).apply()
                }
                // The app only queues paid-bank updates AFTER the user's current
                // website/Play license has been verified. A first sign-in may
                // not have loaded entitlements yet, and a later manual "Sync
                // License" must also be able to discover corrected banks.
                // This is opt-in behind SMART_BANK_UPDATES_ENABLED; scheduler
                // only queues once per owner/day, Wi-Fi only, and free users
                // create no bank requests. Failures cannot block licensing.
                if (BuildConfig.SMART_BANK_UPDATES_ENABLED) {
                    runCatching {
                        VerifiedBankRefreshScheduler.enqueueAfterLicensedSync(context)
                    }.onFailure { schedulingError ->
                        Log.w(TAG, "Optional licensed question-bank refresh could not be queued.", schedulingError)
                    }
                }
                val studyProgressMessage = try {
                    syncLearningProgressNow(context, freshSession)
                } catch (progressError: Exception) {
                    progressError.message?.takeIf { it.isNotBlank() }
                        ?: "Study progress sync is pending. Your Android study data remains saved locally."
                }
                AccountSyncResult(freshSession, licenseCount, playLinkResult, isDeveloperAdmin, studyProgressMessage)
            }
            val session = result.session
            val count = result.licenseCount
            val playLinks = result.playLinks
            val messageParts = mutableListOf<String>()
            messageParts += if (result.isDeveloperAdmin) {
                "Developer access verified by Hyperion. All five tracks are unlocked."
            } else if (count == 0) {
                "No active website or linked Google Play license was found for this account."
            } else {
                "Synced $count active license track${if (count == 1) "" else "s"}."
            }
            if (playLinks.activeCount > 0) {
                messageParts += "Verified ${playLinks.activeCount} Google Play subscription${if (playLinks.activeCount == 1) "" else "s"} for this account."
            }
            if (playLinks.accountMismatch) {
                messageParts += "A Google Play subscription is linked to a different Hyperion account. Sign in with the original account to sync it. Google Play access on this device is unchanged."
            }
            if (playLinks.hadFailures) {
                messageParts += "Some Google Play purchases could not be verified or linked. Existing app access is unchanged; check your connection and tap Sync to retry."
            }
            messageParts += result.studyProgressMessage
            _state.value = SupabaseAccountState(
                email = session.email.ifBlank { null },
                isLoading = false,
                activeWebsiteLicenses = count,
                activePlaySubscriptionsLinked = playLinks.activeCount,
                isDeveloperAdminAccess = result.isDeveloperAdmin,
                message = messageParts.joinToString(" ")
            )
        } catch (_: Exception) {
            _state.value = _state.value.copy(
                email = initialSession.email.ifBlank { null },
                isLoading = false,
                isDeveloperAdminAccess = LicenseManager.isDeveloperAdminAccessActive(context),
                message = "Signed in, but website licenses could not be refreshed. Connect to the internet and tap Sync to retry."
            )
        }
    }

    private data class PlayLinkSyncResult(
        val activeCount: Int,
        val hadFailures: Boolean,
        val accountMismatch: Boolean = false
    )
    private data class AccountSyncResult(
        val session: SupabaseSession,
        val licenseCount: Int,
        val playLinks: PlayLinkSyncResult,
        val isDeveloperAdmin: Boolean,
        val studyProgressMessage: String
    )

    /**
     * Reuses the website's check-admin action, which validates the Supabase JWT
     * and checks the server-only ADMIN_EMAILS allowlist. A 403 means ordinary
     * user; network/auth errors fail closed and never grant developer privileges.
     */
    private fun verifyDeveloperAdminAccess(session: SupabaseSession): Boolean? {
        return try {
            val response = requestText(
                method = "POST",
                url = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/admin-payment-review",
                accessToken = session.accessToken,
                jsonBody = JSONObject().put("action", "check-admin")
            )
            JSONObject(response).optBoolean("isAdmin", false)
        } catch (error: IOException) {
            if (error.message.orEmpty().contains("Supabase request failed (403):")) false else null
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun syncGooglePlayPurchases(context: Context, session: SupabaseSession): PlayLinkSyncResult {
        return try {
            val billing = BillingManager.getInstance(context.applicationContext)
            // BillingManager connects asynchronously during construction. Do not read
            // its cached snapshot before Play Billing is ready, or a valid owned
            // subscription could be missed during a first sign-in/cold start.
            val connected = withTimeoutOrNull(15_000L) {
                billing.entitlements.first { it.billingConnected }
            }
            if (connected == null) return PlayLinkSyncResult(activeCount = 0, hadFailures = true)

            // Independent Play products: a failed INAPP query must not erase
            // valid subscriptions, and vice versa.
            val subscriptionsQueried = billing.queryPurchasesAsync()
            val lifetimeQueried = billing.queryLifetimePurchasesAsync()
            if (!subscriptionsQueried && !lifetimeQueried) {
                return PlayLinkSyncResult(activeCount = 0, hadFailures = true)
            }
            val purchases = if (subscriptionsQueried)
                billing.getOwnedPurchasesForAccountLinking() else emptyList()
            var activeCount = 0
            var hadFailures = !subscriptionsQueried || !lifetimeQueried
            var accountMismatch = false
            for (purchase in purchases) {
                try {
                    val body = requestText(
                        method = "POST",
                        url = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/link-google-play-subscription",
                        accessToken = session.accessToken,
                        jsonBody = JSONObject().put("purchaseToken", purchase.purchaseToken)
                    )
                    val response = JSONObject(body)
                    if (response.optBoolean("active", false)) activeCount++
                } catch (error: Exception) {
                    if (isGooglePlayAccountLinkConflict(error)) accountMismatch = true
                    else hadFailures = true
                }
            }
            // Linking to Hyperion happens only after Google's ProductPurchaseV2
            // confirms ownership and product identity. No local Play receipt
            // grants account or offline access by itself.
            if (lifetimeQueried) {
                for (purchase in billing.getOwnedLifetimePurchasesForAccountLinking()) {
                    try {
                        val result = requestText(
                            method = "POST",
                            url = BuildConfig.SUPABASE_URL.trimEnd('/') +
                                "/functions/v1/link-google-play-lifetime",
                            accessToken = session.accessToken,
                            jsonBody = JSONObject()
                                .put("action", "link")
                                .put("productId", purchase.productId)
                                .put("purchaseToken", purchase.purchaseToken)
                        )
                        val verified = JSONObject(result)
                        if (!verified.optBoolean("linked", false) ||
                            !verified.optBoolean("active", false)) {
                            hadFailures = true
                            continue
                        }
                        if (!billing.acknowledgeVerifiedLifetimePurchase(purchase.purchaseToken))
                            hadFailures = true
                    } catch (error: Exception) {
                        if (isGooglePlayAccountLinkConflict(error) ||
                            error.message?.contains("different Hyperion account", ignoreCase = true) == true ||
                            error.message?.contains("another account or track", ignoreCase = true) == true
                        ) accountMismatch = true
                        else hadFailures = true
                    }
                }
            }
            PlayLinkSyncResult(activeCount, hadFailures, accountMismatch)
        } catch (_: Exception) {
            PlayLinkSyncResult(activeCount = 0, hadFailures = true)
        }
    }

    private fun exchangeGoogleIdToken(idToken: String, rawNonce: String): SupabaseSession {        val payload = JSONObject()
            .put("provider", "google")
            .put("id_token", idToken)
            .put("nonce", rawNonce)
        val body = requestText(
            method = "POST",
            url = BuildConfig.SUPABASE_URL.trimEnd('/') + "/auth/v1/token?grant_type=id_token",
            jsonBody = payload
        )
        return parseSession(JSONObject(body), fallback = null)
    }

    private fun getFreshSession(
        context: Context, session: SupabaseSession, requireActiveOwner: Boolean = false
    ): SupabaseSession {
        if (session.expiresAtMillis > System.currentTimeMillis() + SESSION_REFRESH_MARGIN_MS) {
            return session
        }
        val payload = JSONObject().put("refresh_token", session.refreshToken)
        val body = requestText(
            method = "POST",
            url = BuildConfig.SUPABASE_URL.trimEnd('/') + "/auth/v1/token?grant_type=refresh_token",
            jsonBody = payload
        )
        val updated = parseSession(JSONObject(body), fallback = session)
        if (!requireActiveOwner) return updated.also { storeSession(context, it) }
        synchronized(this) {
            val current = readSession(context)
            if (current?.userId != session.userId || updated.userId != session.userId) {
                throw IOException("The signed-in account changed.")
            }
            if (current.refreshToken != session.refreshToken) return current
            storeSession(context, updated)
            return updated
        }
    }

    private fun syncEntitlements(context: Context, session: SupabaseSession): Int {
        // This signed endpoint is the single entitlement source for both clients.
        // It merges website and linked Google Play grants server-side, avoiding
        // client-side differences in RLS visibility or optional table migrations.
        val responseBody = requestText(
            method = "POST",
            url = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/question-bank",
            accessToken = session.accessToken,
            jsonBody = JSONObject().put("action", "offline-license")
        )
        val response = JSONObject(responseBody)
        val token = response.optString("token")
        val lease = OfflineEntitlementLease.verify(
            token = token,
            expectedUserId = session.userId,
            nowEpochMs = System.currentTimeMillis()
        ) ?: throw IOException("The server returned an invalid or account-mismatched offline license.")

        // The signed issuance timestamp is authoritative and repairs the trusted
        // local clock baseline before the entitlement snapshot is saved.
        LicenseManager.anchorOfflineTrustedTimeToServer(context, lease.issuedAtEpochMs)
        if (!LicenseManager.saveAccountEntitlements(context, session.userId, lease.expiryByTrack, lease.isAdmin)) {
            throw IllegalStateException("Could not securely cache account licenses on this device.")
        }
        val trustedNow = LicenseManager.getOfflineTrustedTime(context).epochMillis
        return if (lease.isAdmin) Track.values().size else lease.expiryByTrack.values.count { it > trustedNow }
    }


    private fun parseSession(json: JSONObject, fallback: SupabaseSession?): SupabaseSession {
        val user = json.optJSONObject("user")
        val accessToken = json.optString("access_token")
        val refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() }
            ?: fallback?.refreshToken.orEmpty()
        val userId = user?.optString("id")?.takeIf { it.isNotBlank() }
            ?: fallback?.userId.orEmpty()
        val email = user?.optString("email")?.takeIf { it.isNotBlank() }
            ?: fallback?.email.orEmpty()
        val expiresIn = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
        if (accessToken.isBlank() || refreshToken.isBlank() || userId.isBlank()) {
            throw IOException("Supabase did not return a complete authenticated session.")
        }
        return SupabaseSession(
            accessToken = accessToken,
            refreshToken = refreshToken,
            userId = userId,
            email = email,
            expiresAtMillis = System.currentTimeMillis() + expiresIn * 1000L
        )
    }

    @Synchronized
    private fun storeSession(context: Context, session: SupabaseSession) {
        sessionPreferences(context).edit()
            .putString("access_token", session.accessToken)
            .putString("refresh_token", session.refreshToken)
            .putString("user_id", session.userId)
            .putString("email", session.email)
            .putLong("expires_at_ms", session.expiresAtMillis)
            .apply()
    }

    @Synchronized
    private fun readSession(context: Context): SupabaseSession? {
        val prefs = sessionPreferences(context)
        val accessToken = prefs.getString("access_token", null) ?: return null
        val refreshToken = prefs.getString("refresh_token", null) ?: return null
        val userId = prefs.getString("user_id", null) ?: return null
        return SupabaseSession(
            accessToken = accessToken,
            refreshToken = refreshToken,
            userId = userId,
            email = prefs.getString("email", "").orEmpty(),
            expiresAtMillis = prefs.getLong("expires_at_ms", 0L)
        )
    }

    private fun sessionPreferences(context: Context): SharedPreferences {
        val appContext = context.applicationContext
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            SESSION_PREFS,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun randomNonce(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun sha256Hex(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun requestText(
        method: String,
        url: String,
        accessToken: String? = null,
        jsonBody: JSONObject? = null
    ): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Accept-Encoding", "gzip")
            if (!accessToken.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $accessToken")
            }
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (jsonBody.optString("action") == "write" &&
                    url.endsWith("/functions/v1/learning-progress")) {
                    setRequestProperty("Content-Encoding", "gzip")
                }
            }
        }

        try {
            if (jsonBody != null) {
                val rawBody = jsonBody.toString().toByteArray(StandardCharsets.UTF_8)
                val requestBody = if (
                    jsonBody.optString("action") == "write" &&
                    url.endsWith("/functions/v1/learning-progress")
                ) {
                    ByteArrayOutputStream().use { output ->
                        GZIPOutputStream(output).use { gzip -> gzip.write(rawBody) }
                        output.toByteArray()
                    }
                } else rawBody
                connection.setFixedLengthStreamingMode(requestBody.size)
                connection.outputStream.use { stream ->
                    stream.write(requestBody)
                }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val decodedStream = if (
                stream != null && connection.getHeaderField("Content-Encoding")
                    ?.contains("gzip", ignoreCase = true) == true
            ) GZIPInputStream(stream) else stream
            val body = decodedStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val apiMessage = try {
                    val error = JSONObject(body)
                    error.optString("msg").takeIf { it.isNotBlank() }
                        ?: error.optString("message").takeIf { it.isNotBlank() }
                        ?: error.optString("error_description").takeIf { it.isNotBlank() }
                        ?: error.optString("error").takeIf { it.isNotBlank() }
                        ?: "Request rejected."
                } catch (_: Exception) {
                    "Request rejected."
                }
                throw IOException("Supabase request failed ($status): $apiMessage")
            }
            return body
        } finally {
            connection.disconnect()
        }
    }
}
