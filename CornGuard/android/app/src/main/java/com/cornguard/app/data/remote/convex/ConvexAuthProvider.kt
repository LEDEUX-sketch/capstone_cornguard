package com.cornguard.app.data.remote.convex

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.convex.android.AuthProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Sign-up, or sign-in to an account whose email isn't confirmed yet: the backend emailed a 6-digit
 * code instead of starting a session. Finish with [ConvexAuthProvider.prepareCode] + login.
 */
class EmailVerificationRequiredException(val email: String) : Exception("A code was sent to $email")

/** A Convex Auth session: short-lived JWT + long-lived, single-use refresh token. */
data class ConvexSession(val token: String, val refreshToken: String)

/**
 * [AuthProvider] for Convex Auth's Password provider. The library's `login(context)` takes no
 * credentials, so ConvexAuthRepository stages them with [prepare] immediately before calling it.
 *
 * Sessions persist across restarts via the refresh token (private SharedPreferences). Convex Auth
 * refresh tokens are single-use: presenting one again after it was exchanged (outside a short
 * grace window) is treated as token theft and ends the whole session. So every exchange runs under
 * one [mutex], always uses the latest stored token, and is persisted synchronously; and
 * `loginFromCache` — which the Convex client also calls on its own whenever the server asks for a
 * fresh token — reuses the current JWT while it's still valid instead of exchanging again.
 */
class ConvexAuthProvider(
    context: Context,
    deploymentUrl: String
) : AuthProvider<ConvexSession> {

    enum class Flow(val value: String) {
        SIGN_IN("signIn"), SIGN_UP("signUp"), EMAIL_VERIFICATION("email-verification"),
        RESET_VERIFICATION("reset-verification")
    }

    /**
     * [secret] is the password, or the emailed code for [Flow.EMAIL_VERIFICATION] and
     * [Flow.RESET_VERIFICATION]; [newPassword] is set only for [Flow.RESET_VERIFICATION].
     */
    private data class Credentials(val email: String, val secret: String, val flow: Flow, val newPassword: String? = null)

    private val http = ConvexHttp(deploymentUrl)
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var refreshJob: Job? = null

    @Volatile private var pending: Credentials? = null
    @Volatile private var session: ConvexSession? = null
    @Volatile private var sessionObtainedAt = 0L

    fun prepare(email: String, password: String, flow: Flow) {
        // Lowercased like the backend's profile(), so the emailed code matches the same address.
        pending = Credentials(email.trim().lowercase(), password, flow)
    }

    /** Stages the emailed 6-digit code for the next login (finishes a sign-up or unverified sign-in). */
    fun prepareCode(email: String, code: String) {
        pending = Credentials(email.trim().lowercase(), code.trim(), Flow.EMAIL_VERIFICATION)
    }

    /** Stages a forgot-password code + the new password; the next login changes it and signs in. */
    fun prepareReset(email: String, code: String, newPassword: String) {
        pending = Credentials(email.trim().lowercase(), code.trim(), Flow.RESET_VERIFICATION, newPassword)
    }

    /**
     * Forgot password, step 1: asks the backend to email a 6-digit reset code. No session comes back
     * (`{ started: true }`), so this calls `auth:signIn` directly instead of going through login.
     * Throws [ConvexHttp.CallException] if no account uses this email or the email couldn't be sent.
     */
    suspend fun requestPasswordReset(email: String) {
        val params = JSONObject().put("email", email.trim().lowercase()).put("flow", "reset")
        http.action("auth:signIn", JSONObject().put("provider", "password").put("params", params))
    }

    /** True while a refresh token is stored, i.e. a session can still be restored. */
    fun hasSavedSession(): Boolean = prefs.contains(KEY_REFRESH)

    /** Ends the session server-side (invalidates the refresh token). Best-effort. */
    suspend fun signOutRemote() {
        val token = session?.token ?: return
        runCatching { http.action("auth:signOut", JSONObject(), bearerToken = token) }
    }

    override suspend fun login(context: Context, onIdToken: (String?) -> Unit): Result<ConvexSession> =
        mutex.withLock {
            val credentials = pending ?: return@withLock Result.failure(IllegalStateException("No credentials staged"))
            pending = null
            runCatching {
                val usesCode = credentials.flow == Flow.EMAIL_VERIFICATION || credentials.flow == Flow.RESET_VERIFICATION
                val params = JSONObject()
                    .put("email", credentials.email)
                    .put(if (usesCode) "code" else "password", credentials.secret)
                    .put("flow", credentials.flow.value)
                credentials.newPassword?.let { params.put("newPassword", it) }
                signIn(JSONObject().put("provider", "password").put("params", params), credentials.email)
            }.onSuccess {
                save(it)
                scheduleRefresh(onIdToken)
                Log.i(TAG, "Signed in (${credentials.flow.value})")
            }
        }

    override suspend fun loginFromCache(onIdToken: (String?) -> Unit): Result<ConvexSession> =
        mutex.withLock {
            session?.takeIf { isFresh() }?.let { current ->
                return@withLock Result.success(current)
            }
            val result = exchangeRefreshToken()
            result.onSuccess { scheduleRefresh(onIdToken) }
            result
        }

    override suspend fun logout(context: Context): Result<Void?> {
        refreshJob?.cancel()
        mutex.withLock { clear("signed out") }
        return Result.success(null)
    }

    override fun extractIdToken(authResult: ConvexSession): String = authResult.token

    /** Exchanges the latest refresh token for a new session. Caller must hold [mutex]. */
    private suspend fun exchangeRefreshToken(): Result<ConvexSession> {
        val refreshToken = session?.refreshToken ?: prefs.getString(KEY_REFRESH, null)
            ?: return Result.failure(IllegalStateException("No saved session"))
        return runCatching { signIn(JSONObject().put("refreshToken", refreshToken)) }
            .onSuccess {
                save(it)
                Log.i(TAG, "Session refreshed")
            }
            .onFailure { error ->
                // Only a rejected token ends the session; a network failure keeps it for next time.
                if (error is ConvexHttp.CallException) clear("refresh rejected: ${error.message}")
                else Log.w(TAG, "Session refresh failed (will retry): ${error.message}")
            }
    }

    private suspend fun signIn(args: JSONObject, email: String? = null): ConvexSession {
        val value = http.action("auth:signIn", args) as? JSONObject
        // A credentials sign-in that succeeds without a session ({ tokens: null }) means a code was
        // emailed instead (see backend/convex/auth.ts).
        if (email != null && value != null && value.optJSONObject("tokens") == null && !value.has("redirect")) {
            throw EmailVerificationRequiredException(email)
        }
        val tokens = value?.optJSONObject("tokens")
            ?: throw ConvexHttp.CallException("Sign-in did not return a session", value.toString())
        return ConvexSession(tokens.getString("token"), tokens.getString("refreshToken"))
    }

    private suspend fun save(newSession: ConvexSession) {
        session = newSession
        sessionObtainedAt = SystemClock.elapsedRealtime()
        // commit(), not apply(): a lost write would leave an already-used token on disk.
        withContext(Dispatchers.IO) { prefs.edit().putString(KEY_REFRESH, newSession.refreshToken).commit() }
    }

    private fun isFresh() = SystemClock.elapsedRealtime() - sessionObtainedAt < REFRESH_INTERVAL_MS

    private fun scheduleRefresh(onIdToken: (String?) -> Unit) {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            while (true) {
                val wait = REFRESH_INTERVAL_MS - (SystemClock.elapsedRealtime() - sessionObtainedAt)
                delay(wait.coerceAtLeast(RETRY_INTERVAL_MS))
                val outcome = mutex.withLock {
                    if (session == null) return@launch
                    if (isFresh()) null else exchangeRefreshToken() // someone else may have refreshed
                } ?: continue
                outcome.onSuccess { onIdToken(it.token) }
                outcome.onFailure { if (session == null) { onIdToken(null); return@launch } }
            }
        }
    }

    private fun clear(reason: String) {
        Log.i(TAG, "Session cleared: $reason")
        session = null
        sessionObtainedAt = 0L
        prefs.edit().clear().commit()
    }

    private companion object {
        const val TAG = "ConvexAuth"
        const val PREFS = "convex_auth"
        const val KEY_REFRESH = "refresh_token"
        const val REFRESH_INTERVAL_MS = 50L * 60 * 1000 // JWT lifetime is 60 min
        const val RETRY_INTERVAL_MS = 60L * 1000
    }
}
