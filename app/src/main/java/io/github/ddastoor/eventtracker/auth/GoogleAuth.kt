package io.github.ddastoor.eventtracker.auth

import android.accounts.Account
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import io.github.ddastoor.eventtracker.data.AuthRequiredException
import io.github.ddastoor.eventtracker.data.GoogleApi
import io.github.ddastoor.eventtracker.data.TokenProvider
import kotlinx.coroutines.tasks.await
import java.io.IOException

/**
 * Google OAuth via Play services' AuthorizationClient.
 *
 * Only two scopes are requested:
 *  - `drive.file`: the app can create and use its own files (the spreadsheet and attachments) and
 *    nothing else in your Drive. This is a non-sensitive scope, so no Google app review is needed.
 *  - `userinfo.email`: to show which account is signed in.
 */
class GoogleAuth(context: Context) : TokenProvider {

    private val client: AuthorizationClient = Identity.getAuthorizationClient(context.applicationContext)

    /** The signed-in account's email, once known. Pins silent authorizations to that account. */
    @Volatile
    var accountEmail: String? = null

    @Volatile private var cachedToken: String? = null
    @Volatile private var cachedAtMillis: Long = 0

    @Volatile private var cachedTasksToken: String? = null
    @Volatile private var cachedTasksAtMillis: Long = 0

    fun request(): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(SCOPES)
        .apply { accountEmail?.let { setAccount(Account(it, "com.google")) } }
        .build()

    fun tasksRequest(): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(TASKS_SCOPES)
        .apply { accountEmail?.let { setAccount(Account(it, "com.google")) } }
        .build()

    /** Starts authorization. If [AuthorizationResult.hasResolution] the UI must show its intent. */
    suspend fun authorize(): AuthorizationResult = client.authorize(request()).await()

    /** Starts opt-in incremental authorization for Google Tasks. */
    suspend fun authorizeTasks(): AuthorizationResult = client.authorize(tasksRequest()).await()

    fun resultFromIntent(data: Intent?): AuthorizationResult = client.getAuthorizationResultFromIntent(data)

    /**
     * Google's consent screen lets people untick individual permissions. True unless the result
     * says Drive access was left out.
     */
    fun hasDriveAccess(result: AuthorizationResult): Boolean {
        val granted = result.grantedScopes
        return granted.isNullOrEmpty() || DRIVE_FILE_SCOPE in granted
    }

    /** True unless Google's consent result indicates Google Tasks access was left out. */
    fun hasTasksAccess(result: AuthorizationResult): Boolean {
        val granted = result.grantedScopes
        return granted.isNullOrEmpty() || TASKS_SCOPE in granted
    }

    fun accept(result: AuthorizationResult) {
        if (!hasDriveAccess(result)) return
        result.accessToken?.let {
            cachedToken = it
            cachedAtMillis = System.currentTimeMillis()
        }
    }

    fun acceptTasks(result: AuthorizationResult) {
        if (!hasTasksAccess(result)) return
        result.accessToken?.let {
            cachedTasksToken = it
            cachedTasksAtMillis = System.currentTimeMillis()
        }
    }

    fun emailFrom(result: AuthorizationResult): String? = result.toGoogleSignInAccount()?.email

    override suspend fun token(): String {
        cachedToken?.takeIf { System.currentTimeMillis() - cachedAtMillis < TOKEN_REUSE_MILLIS }?.let { return it }
        val result = try {
            authorize()
        } catch (e: ApiException) {
            if (e.statusCode == CommonStatusCodes.NETWORK_ERROR) throw IOException(describe(e))
            throw AuthRequiredException(describe(e))
        }
        if (!result.hasResolution() && !hasDriveAccess(result)) {
            throw AuthRequiredException(GoogleApi.DRIVE_PERMISSION_MISSING)
        }
        if (result.hasResolution() || result.accessToken == null) {
            throw AuthRequiredException("Google needs you to approve access again.")
        }
        accept(result)
        return result.accessToken!!
    }

    /** Returns an access token authorized with the opt-in Google Tasks scope. */
    suspend fun getTasksAccessToken(forceRefresh: Boolean = false): String {
        if (forceRefresh) {
            cachedTasksToken?.let { old ->
                cachedTasksToken = null
                cachedTasksAtMillis = 0
                runCatching { client.clearToken(ClearTokenRequest.builder().setToken(old).build()).await() }
            }
        } else {
            cachedTasksToken
                ?.takeIf { System.currentTimeMillis() - cachedTasksAtMillis < TOKEN_REUSE_MILLIS }
                ?.let { return it }
        }
        val result = try {
            authorizeTasks()
        } catch (e: ApiException) {
            if (e.statusCode == CommonStatusCodes.NETWORK_ERROR) throw IOException(describe(e))
            throw AuthRequiredException(describe(e))
        }
        if (!result.hasResolution() && !hasTasksAccess(result)) {
            throw AuthRequiredException(TASKS_PERMISSION_MISSING)
        }
        if (result.hasResolution() || result.accessToken == null) {
            throw AuthRequiredException("Google Tasks access needs approval in Settings.")
        }
        acceptTasks(result)
        return result.accessToken!!
    }

    override suspend fun invalidate(token: String) {
        cachedToken = null
        runCatching { client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await() }
    }

    suspend fun signOut() {
        val email = accountEmail
        val driveToken = cachedToken
        val tasksToken = cachedTasksToken
        driveToken?.let { invalidate(it) }
        cachedToken = null
        cachedAtMillis = 0
        cachedTasksToken = null
        cachedTasksAtMillis = 0
        if (tasksToken != null && tasksToken != driveToken) {
            runCatching { client.clearToken(ClearTokenRequest.builder().setToken(tasksToken).build()).await() }
        }
        if (email != null) {
            runCatching {
                client.revokeAccess(
                    RevokeAccessRequest.builder()
                        .setAccount(Account(email, "com.google"))
                        .setScopes(SCOPES)
                        .build(),
                ).await()
            }
            runCatching {
                client.revokeAccess(
                    RevokeAccessRequest.builder()
                        .setAccount(Account(email, "com.google"))
                        .setScopes(TASKS_SCOPES)
                        .build(),
                ).await()
            }
        }
        accountEmail = null
    }

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val EMAIL_SCOPE = "https://www.googleapis.com/auth/userinfo.email"
        val SCOPES = listOf(Scope(DRIVE_FILE_SCOPE), Scope(EMAIL_SCOPE))
        const val TASKS_SCOPE = "https://www.googleapis.com/auth/tasks"
        val TASKS_SCOPES = SCOPES + Scope(TASKS_SCOPE)
        const val TASKS_PERMISSION_MISSING =
            "Event Tracker needs permission to sync with Google Tasks. Enable Google Tasks sync in " +
                "Settings and make sure the Google Tasks box is ticked."
        private const val TOKEN_REUSE_MILLIS = 40 * 60 * 1000L

        fun describe(e: Throwable): String {
            if (e !is ApiException) return e.message ?: e.toString()
            return when (e.statusCode) {
                CommonStatusCodes.DEVELOPER_ERROR ->
                    "Google rejected this app (error 10). In Google Cloud, create an OAuth client of type " +
                        "Android with this app's package name and SHA-1 (see Setup below)."
                CommonStatusCodes.NETWORK_ERROR -> "No connection to Google. Check your internet connection."
                CommonStatusCodes.CANCELED, 12501 -> "Sign-in was cancelled."
                CommonStatusCodes.API_NOT_CONNECTED, CommonStatusCodes.SERVICE_DISABLED ->
                    "Google Play services is not available on this device."
                else -> "Google sign-in failed (code ${e.statusCode}): ${e.message}"
            }
        }
    }
}
