package com.cornguard.app.data.repository.convex

import android.content.Context
import com.cornguard.app.data.model.AuthResult
import com.cornguard.app.data.model.AuthUser
import com.cornguard.app.data.remote.convex.ConvexAuthProvider
import com.cornguard.app.data.remote.convex.ConvexBackend
import com.cornguard.app.data.remote.convex.ConvexHttp
import com.cornguard.app.data.remote.convex.EmailVerificationRequiredException
import com.cornguard.app.data.remote.convex.UserDto
import com.cornguard.app.data.repository.AuthRepository
import dev.convex.android.AuthState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException

/**
 * Email/password auth via Convex Auth (see [ConvexAuthProvider]). The signed-in user's id and
 * email are cached in private SharedPreferences so [getCurrentUser] answers synchronously right
 * after a cold start, while [restoreSession] re-establishes the backend session in the background.
 */
class ConvexAuthRepository(
    context: Context,
    private val backend: ConvexBackend
) : AuthRepository {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val currentUser = MutableStateFlow(loadCachedUser())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        // A session that can no longer be restored (refresh token rejected) signs the user out.
        scope.launch {
            backend.client.authState.collect { state ->
                if (state is AuthState.Unauthenticated<*> && !backend.authProvider.hasSavedSession()) {
                    setUser(null)
                }
            }
        }
    }

    override suspend fun registerWithEmail(email: String, password: String): AuthResult {
        if (password.length < MIN_PASSWORD_LENGTH) {
            throw IllegalArgumentException("Password must be at least $MIN_PASSWORD_LENGTH characters.")
        }
        return AuthResult(authenticate(email, password, ConvexAuthProvider.Flow.SIGN_UP), isNewUser = true)
    }

    override suspend fun signInWithEmail(email: String, password: String): AuthResult =
        AuthResult(authenticate(email, password, ConvexAuthProvider.Flow.SIGN_IN), isNewUser = false)

    override suspend fun verifyEmailCode(email: String, code: String, isNewUser: Boolean): AuthResult =
        AuthResult(authenticate(email, code, ConvexAuthProvider.Flow.EMAIL_VERIFICATION), isNewUser)

    override suspend fun signOut() {
        backend.authProvider.signOutRemote()
        backend.client.logout(appContext)
        setUser(null)
    }

    override suspend fun sendPasswordReset(email: String) = withContext(Dispatchers.IO) {
        try {
            backend.authProvider.requestPasswordReset(email)
        } catch (e: ConvexHttp.CallException) {
            throw IllegalStateException(friendlyResetRequestMessage(e), e)
        } catch (e: IOException) {
            throw IllegalStateException(friendlyResetRequestMessage(e), e)
        }
    }

    override suspend fun resetPassword(email: String, code: String, newPassword: String): AuthResult {
        if (newPassword.length < MIN_PASSWORD_LENGTH) {
            throw IllegalArgumentException("Password must be at least $MIN_PASSWORD_LENGTH characters.")
        }
        return AuthResult(
            authenticate(email, code, ConvexAuthProvider.Flow.RESET_VERIFICATION, newPassword),
            isNewUser = false
        )
    }

    override fun getCurrentUser(): AuthUser? = currentUser.value

    override fun observeAuthState(): Flow<AuthUser?> = currentUser.asStateFlow()

    /** Called once at app start; keeps the cached user if the device is merely offline. */
    suspend fun restoreSession() {
        if (!backend.authProvider.hasSavedSession()) {
            setUser(null)
            return
        }
        // Off the main thread: the SDK's native calls can block (see ConvexBackend.queryOnce).
        withContext(Dispatchers.IO) { backend.client.loginFromCache() }
        if (!backend.authProvider.hasSavedSession()) setUser(null)
    }

    private suspend fun authenticate(
        email: String,
        password: String,
        flow: ConvexAuthProvider.Flow,
        newPassword: String? = null
    ): AuthUser = withContext(Dispatchers.IO) {
        when (flow) {
            ConvexAuthProvider.Flow.EMAIL_VERIFICATION -> backend.authProvider.prepareCode(email, password)
            ConvexAuthProvider.Flow.RESET_VERIFICATION ->
                backend.authProvider.prepareReset(email, password, newPassword.orEmpty())
            else -> backend.authProvider.prepare(email, password, flow)
        }
        backend.client.login(appContext).getOrElse { error ->
            generateSequence(error) { it.cause }.filterIsInstance<EmailVerificationRequiredException>().firstOrNull()
                ?.let { throw it }
            throw IllegalStateException(friendlyMessage(error, flow), error)
        }
        val viewer = withTimeout(VIEWER_TIMEOUT_MS) {
            backend.client.subscribe<UserDto?>("users:viewer")
                .map { it.getOrNull() }
                .filterNotNull()
                .first()
        }
        val user = AuthUser(uid = viewer.userId, email = viewer.email, phoneNumber = null)
        setUser(user)
        user
    }

    private fun friendlyMessage(error: Throwable, flow: ConvexAuthProvider.Flow): String = when {
        error is IOException || error.cause is IOException ->
            "Couldn't reach the server. Check your connection and try again."
        error !is ConvexHttp.CallException -> error.message ?: GENERIC_ERROR
        error.message.orEmpty().contains("code email") ->
            "We couldn't send the code email. Please try again in a few minutes."
        flow == ConvexAuthProvider.Flow.SIGN_IN -> "Incorrect email or password."
        flow == ConvexAuthProvider.Flow.EMAIL_VERIFICATION || flow == ConvexAuthProvider.Flow.RESET_VERIFICATION ->
            "That code is wrong or has expired. Check the latest email or send a new code."
        error.message.orEmpty().contains("Use your own email") ->
            "Use your own email address: we'll send a code to it."
        else -> "Couldn't create the account. This email may already be registered."
    }

    /** Forgot password, step 1: the backend throws for an unknown email (Convex Auth's InvalidAccountId). */
    private fun friendlyResetRequestMessage(error: Throwable): String = when {
        error is IOException || error.cause is IOException ->
            "Couldn't reach the server. Check your connection and try again."
        error !is ConvexHttp.CallException -> error.message ?: GENERIC_ERROR
        error.message.orEmpty().contains("code email") ->
            "We couldn't send the code email. Please try again in a few minutes."
        error.message.orEmpty().contains("InvalidAccountId") || error.serverMessage.contains("InvalidAccountId") ->
            "No account uses this email. Check the spelling, or create an account."
        // Anything else (e.g. reset not enabled on this backend) must not look like a wrong email.
        else -> "Couldn't send a reset code right now. Please try again later."
    }

    private fun setUser(user: AuthUser?) {
        currentUser.value = user
        prefs.edit().apply {
            if (user == null) clear() else putString(KEY_UID, user.uid).putString(KEY_EMAIL, user.email)
        }.apply()
    }

    private fun loadCachedUser(): AuthUser? {
        val uid = prefs.getString(KEY_UID, null) ?: return null
        return AuthUser(uid = uid, email = prefs.getString(KEY_EMAIL, null), phoneNumber = null)
    }

    private companion object {
        const val PREFS = "convex_auth_user"
        const val KEY_UID = "uid"
        const val KEY_EMAIL = "email"
        const val MIN_PASSWORD_LENGTH = 8
        const val VIEWER_TIMEOUT_MS = 15_000L
        const val GENERIC_ERROR = "Something went wrong. Please try again."
    }
}
